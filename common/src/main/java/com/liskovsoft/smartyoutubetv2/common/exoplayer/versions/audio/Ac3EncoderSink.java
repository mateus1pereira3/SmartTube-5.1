package com.liskovsoft.smartyoutubetv2.common.exoplayer.versions.audio;

import android.content.Context;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioManager;
import android.media.AudioTrack;
import android.os.Build;
import android.util.Log;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.PlaybackParameters;
import com.google.android.exoplayer2.audio.AudioSink;
import com.google.android.exoplayer2.audio.AuxEffectInfo;
import com.google.android.exoplayer2.util.Util;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * AudioSink decorador (mod ST51): recebe PCM (estereo ou ja 5.1), reamostra para 48000 Hz,
 * monta um frame 5.1 e codifica-o em AC-3 (via {@link Ac3Encoder}). O bitstream AC-3 e
 * escrito numa {@link AudioTrack} aberta em MODO OFFLOAD -- exatamente como a Netflix e a
 * Prime Video fazem nesta box (comprovado em runtime: AC3 OFFLOAD, 2 canais, 48000, flags
 * DIRECT|COMPRESS_OFFLOAD). O ExoPlayer 2.10.6 abre uma faixa DIRECT normal, invalida para
 * a saida offload do Amlogic -> write -6 (DEAD_OBJECT). Com offload a faixa fica estavel.
 *
 * O 5.1 viaja dentro do bitstream AC-3 (acmod 3/2 + LFE); a faixa de transporte e estereo.
 * A prova de falha: se o offload nao existir ou falhar, delega num DefaultAudioSink (PCM).
 */
public final class Ac3EncoderSink implements AudioSink {
    private static final String TAG = "ST51";
    private static final int FRAME = Ac3Encoder.FRAME_SAMPLES; // 1536 amostras/frame AC3
    private static final int BITRATE = 448;
    private static final int OUT_RATE = 48000;
    private static final int AC3_BUF_BYTES = 256 * 1024;

    private static volatile boolean sAc3Disabled; // desliga para a sessao apos falha dura

    private final Context context;
    private final AudioSink sink; // usado so no fallback PCM

    private boolean active;
    private int inRate, inChannels, inEncoding;
    private float volume = 1f;

    private long enc;
    private final short[] acc = new short[FRAME * 6];
    private int accCount;
    private final short[] frame6 = new short[FRAME * 6];
    private final byte[] ac3 = new byte[3840];

    // reamostrador linear por canal (inRate -> 48000, so upsampling)
    private double rsStep, rsPos;
    private boolean havePrev;
    private final short[] prevIn = new short[6];
    private final short[] curIn = new short[6];

    // faixa AC3 offload
    private AudioTrack track;
    private boolean playing;
    private ByteBuffer pendingAc3;
    private long startPtsUs = C.TIME_UNSET;
    private long firstBufferPtsUs;
    private long writtenOutFrames;    // frames de saida (48000) ja escritos
    private boolean drained;
    private boolean badgeShown;
    private volatile boolean tornDown; // callback de offload avisou que a faixa caiu

    // keep-alive de silencio na pausa (evita o recetor ARC soltar ruido ao perder o carrier)
    private volatile boolean paused;
    private volatile long silenceFrames; // frames de silencio escritos durante a pausa
    private long headBase;               // baseline do head apos (re)ancoragem
    private byte[] silenceAc3;           // um frame AC3 de silencio pre-codificado
    private Thread keepAlive;
    private volatile boolean keepAliveOn;
    private final Object writeLock = new Object();

    public Ac3EncoderSink(Context context, AudioSink innerForPcmFallback) {
        this.context = context.getApplicationContext();
        this.sink = innerForPcmFallback;
    }

    @Override public void setListener(Listener listener) { sink.setListener(listener); }

    @Override public boolean supportsOutput(int channelCount, int encoding) {
        return sink.supportsOutput(channelCount, encoding);
    }

    private static AudioAttributes attrs() {
        return new AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_MEDIA)
                .setContentType(AudioAttributes.CONTENT_TYPE_MOVIE)
                .build();
    }

    private static AudioFormat ac3Format() {
        return new AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_AC3)
                .setSampleRate(OUT_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                .build();
    }

    private boolean offloadAvailable() {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return false;
        try {
            return AudioManager.isOffloadedPlaybackSupported(ac3Format(), attrs());
        } catch (Throwable t) {
            return true; // alguns Amlogic devolvem false mas aceitam na mesma; tentamos
        }
    }

    private void openTrack() {
        AudioTrack t = new AudioTrack.Builder()
                .setAudioAttributes(attrs())
                .setAudioFormat(ac3Format())
                .setTransferMode(AudioTrack.MODE_STREAM)
                .setBufferSizeInBytes(AC3_BUF_BYTES)
                .setOffloadedPlayback(true)
                .build();
        if (t.getState() != AudioTrack.STATE_INITIALIZED) {
            try { t.release(); } catch (Throwable ignore) {}
            throw new IllegalStateException("AC3 offload track nao inicializou");
        }
        t.setVolume(volume);
        tornDown = false;
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            try {
                t.registerStreamEventCallback(new java.util.concurrent.Executor() {
                    @Override public void execute(Runnable r) { r.run(); }
                }, new AudioTrack.StreamEventCallback() {
                    @Override public void onTearDown(AudioTrack at) { tornDown = true; }
                });
            } catch (Throwable ignore) {}
        }
        track = t;
        playing = false;
        writtenOutFrames = 0;
        startPtsUs = C.TIME_UNSET;
        pendingAc3 = null;
        headBase = 0; silenceFrames = 0; paused = false;
    }

    private void releaseTrack() {
        stopKeepAlive();
        if (track != null) {
            try { track.pause(); } catch (Throwable ignore) {}
            try { track.flush(); } catch (Throwable ignore) {}
            try { track.release(); } catch (Throwable ignore) {}
            track = null;
        }
        playing = false;
    }

    @Override
    public void configure(int inputEncoding, int inputChannelCount, int inputSampleRate,
                          int specifiedBufferSize, int[] outputChannels,
                          int trimStartFrames, int trimEndFrames) throws ConfigurationException {
        boolean pcm = Util.isEncodingLinearPcm(inputEncoding);
        boolean rateOk = inputSampleRate > 0 && inputSampleRate <= OUT_RATE;

        if (pcm && !sAc3Disabled && Ac3Encoder.isAvailable() && rateOk && inputChannelCount >= 1
                && offloadAvailable()) {
            try {
                inEncoding = inputEncoding;
                inChannels = inputChannelCount;
                inRate = inputSampleRate;
                rsStep = (double) inRate / OUT_RATE;
                if (enc != 0) { Ac3Encoder.nativeClose(enc); enc = 0; }
                enc = Ac3Encoder.nativeInit(6, OUT_RATE, BITRATE);
                // pre-codifica um frame AC3 de silencio (encoder a parte p/ nao poluir o enc principal)
                silenceAc3 = null;
                try {
                    long se = Ac3Encoder.nativeInit(6, OUT_RATE, BITRATE);
                    if (se != 0) {
                        short[] zero = new short[FRAME * 6];
                        byte[] tmp = new byte[ac3.length];
                        int n = 0;
                        for (int i = 0; i < 2; i++) n = Ac3Encoder.nativeEncode(se, zero, tmp);
                        if (n > 0) { silenceAc3 = new byte[n]; System.arraycopy(tmp, 0, silenceAc3, 0, n); }
                        Ac3Encoder.nativeClose(se);
                    }
                } catch (Throwable ignore) {}
                releaseTrack();
                openTrack();
                active = true;
                accCount = 0; havePrev = false; rsPos = 0; drained = false; badgeShown = false;
                Log.i(TAG, "Ac3EncoderSink OFFLOAD ACTIVO (in " + inputChannelCount + "ch "
                        + inRate + "Hz -> AC3 5.1 offload @48000)");
                return;
            } catch (Throwable e) {
                Log.e(TAG, "offload AC3 indisponivel; fallback PCM: " + e);
                releaseTrack();
                if (enc != 0) { Ac3Encoder.nativeClose(enc); enc = 0; }
            }
        }
        active = false;
        sink.configure(inputEncoding, inputChannelCount, inputSampleRate,
                specifiedBufferSize, outputChannels, trimStartFrames, trimEndFrames);
    }

    @Override public void play() {
        if (active) {
            if (paused) resumeFromPause();
            ensurePlaying();
        } else { sink.play(); }
    }

    private void ensurePlaying() {
        if (track != null && !playing) {
            try { track.play(); playing = true; } catch (Throwable ignore) {}
        }
    }

    @Override public void handleDiscontinuity() { if (!active) sink.handleDiscontinuity(); }

    private void fallbackToPcm() throws ConfigurationException {
        Log.e(TAG, "AC3 offload falhou; a desligar e cair para PCM");
        sAc3Disabled = true;
        releaseTrack();
        if (enc != 0) { Ac3Encoder.nativeClose(enc); enc = 0; }
        active = false; accCount = 0; havePrev = false; rsPos = 0; pendingAc3 = null;
        sink.configure(inEncoding, inChannels, inRate, 0, null, 0, 0);
        sink.play();
    }

    /** Escreve um ByteBuffer AC3 na faixa offload. Devolve true se escreveu tudo. */
    private boolean writeAc3(ByteBuffer buf, long ptsUs) throws WriteException, ConfigurationException {
        if (tornDown) { // faixa caiu (mudanca de rota) -> recriar
            releaseTrack();
            openTrack();
            ensurePlaying();
        }
        ensurePlaying();
        if (startPtsUs == C.TIME_UNSET && ptsUs != C.TIME_UNSET) startPtsUs = ptsUs;
        int toWrite = buf.remaining();
        int wrote;
        synchronized (writeLock) { wrote = track.write(buf, toWrite, AudioTrack.WRITE_NON_BLOCKING); }
        if (wrote < 0) {
            Log.e(TAG, "offload write err=" + wrote);
            fallbackToPcm();
            throw new WriteException(wrote);
        }
        if (!buf.hasRemaining()) {
            // frame inteiro escrito -> conta a sua duracao de saida
            if (!badgeShown) { badgeShown = true; try { St51Overlay.showDolby(); } catch (Throwable ignore) {} }
            return true;
        }
        return false; // offload cheio; repetir depois
    }

    @Override
    public boolean handleBuffer(ByteBuffer buffer, long presentationTimeUs)
            throws InitializationException, WriteException {
        if (!active) {
            return sink.handleBuffer(buffer, presentationTimeUs);
        }
        try {
            if (pendingAc3 != null) {
                if (!writeAc3(pendingAc3, firstBufferPtsUs)) return false;
                pendingAc3 = null;
            }

            buffer.order(ByteOrder.LITTLE_ENDIAN);
            boolean isFloat = inEncoding == C.ENCODING_PCM_FLOAT;
            int bps = isFloat ? 4 : 2;
            int frameBytes = inChannels * bps;

            while (buffer.remaining() >= frameBytes) {
                for (int c = 0; c < inChannels; c++) {
                    curIn[c] = isFloat ? clip(buffer.getFloat()) : buffer.getShort();
                }
                if (!havePrev) { System.arraycopy(curIn, 0, prevIn, 0, inChannels); havePrev = true; rsPos = 0; }
                while (rsPos < 1.0) {
                    int base = accCount * inChannels;
                    for (int c = 0; c < inChannels; c++) {
                        int p = prevIn[c], n = curIn[c];
                        acc[base + c] = (short) (p + (int) Math.round((n - p) * rsPos));
                    }
                    accCount++;
                    rsPos += rsStep;
                    if (accCount == FRAME) {
                        mapTo51();
                        int bytes = Ac3Encoder.nativeEncode(enc, frame6, ac3);
                        accCount = 0;
                        if (bytes > 0) {
                            ByteBuffer out = ByteBuffer.allocate(bytes);
                            out.put(ac3, 0, bytes); out.flip();
                            long pts = presentationTimeUs;
                            writtenOutFrames += FRAME;
                            if (!writeAc3(out, pts)) {
                                pendingAc3 = out; firstBufferPtsUs = pts;
                                return false;
                            }
                        }
                    }
                }
                rsPos -= 1.0;
                System.arraycopy(curIn, 0, prevIn, 0, inChannels);
            }
            return true;
        } catch (ConfigurationException ce) {
            throw new WriteException(0);
        }
    }

    private void mapTo51() {
        for (int i = 0; i < FRAME; i++) {
            int in = i * inChannels, o = i * 6;
            if (inChannels >= 6) {
                frame6[o] = acc[in]; frame6[o+1] = acc[in+1]; frame6[o+2] = acc[in+2];
                frame6[o+3] = acc[in+3]; frame6[o+4] = acc[in+4]; frame6[o+5] = acc[in+5];
            } else if (inChannels >= 2) {
                int l = acc[in], r = acc[in+1];
                frame6[o] = (short) l; frame6[o+1] = (short) r; frame6[o+2] = (short) ((l + r) >> 1);
                frame6[o+3] = 0; frame6[o+4] = (short) l; frame6[o+5] = (short) r;
            } else {
                short m = acc[in];
                frame6[o] = m; frame6[o+1] = m; frame6[o+2] = m; frame6[o+3] = 0; frame6[o+4] = m; frame6[o+5] = m;
            }
        }
    }

    private static short clip(float f) {
        int v = (int) (f * 32767.0f);
        if (v > 32767) v = 32767; else if (v < -32768) v = -32768;
        return (short) v;
    }

    @Override
    public long getCurrentPositionUs(boolean sourceEnded) {
        if (!active) return sink.getCurrentPositionUs(sourceEnded);
        if (track == null || startPtsUs == C.TIME_UNSET) return CURRENT_POSITION_NOT_SET;
        return startPtsUs + playedFrames() * 1_000_000L / OUT_RATE;
    }

    /** Frames reais de conteudo ja tocados (desconta baseline e silencio de pausa). */
    private long playedFrames() {
        if (track == null) return 0;
        long eff = (track.getPlaybackHeadPosition() & 0xFFFFFFFFL) - headBase - silenceFrames;
        return eff < 0 ? 0 : eff;
    }

    @Override
    public void playToEndOfStream() throws WriteException {
        if (!active) { sink.playToEndOfStream(); return; }
        try {
            if (pendingAc3 != null) {
                if (!writeAc3(pendingAc3, firstBufferPtsUs)) return;
                pendingAc3 = null;
            }
            if (!drained && accCount > 0) {
                for (int c = accCount * inChannels; c < FRAME * inChannels; c++) acc[c] = 0;
                accCount = FRAME; mapTo51(); accCount = 0;
                int bytes = Ac3Encoder.nativeEncode(enc, frame6, ac3);
                if (bytes > 0) {
                    ByteBuffer out = ByteBuffer.allocate(bytes);
                    out.put(ac3, 0, bytes); out.flip();
                    writtenOutFrames += FRAME;
                    if (!writeAc3(out, firstBufferPtsUs)) { pendingAc3 = out; return; }
                }
            }
            if (!drained && track != null) { try { track.stop(); } catch (Throwable ignore) {} }
            drained = true;
        } catch (ConfigurationException ce) {
            throw new WriteException(0);
        }
    }

    @Override public boolean isEnded() {
        if (!active) return sink.isEnded();
        if (!drained || pendingAc3 != null) return false;
        if (track == null) return true;
        return playedFrames() >= writtenOutFrames;
    }

    @Override public boolean hasPendingData() {
        if (!active) return sink.hasPendingData();
        if (pendingAc3 != null || accCount > 0) return true;
        if (track == null) return false;
        return playedFrames() < writtenOutFrames;
    }

    @Override public PlaybackParameters setPlaybackParameters(PlaybackParameters p) {
        return active ? PlaybackParameters.DEFAULT : sink.setPlaybackParameters(p);
    }
    @Override public PlaybackParameters getPlaybackParameters() {
        return active ? PlaybackParameters.DEFAULT : sink.getPlaybackParameters();
    }
    @Override public void setAudioAttributes(com.google.android.exoplayer2.audio.AudioAttributes a) { if (!active) sink.setAudioAttributes(a); }
    @Override public void setAudioSessionId(int id) { if (!active) sink.setAudioSessionId(id); }
    @Override public void setAuxEffectInfo(AuxEffectInfo info) { if (!active) sink.setAuxEffectInfo(info); }
    @Override public void enableTunnelingV21(int id) { if (!active) sink.enableTunnelingV21(id); }
    @Override public void disableTunneling() { if (!active) sink.disableTunneling(); }

    @Override public void setVolume(float v) {
        volume = v;
        if (active) { if (track != null) try { track.setVolume(v); } catch (Throwable ignore) {} }
        else sink.setVolume(v);
    }

    @Override public void pause() {
        if (!active) { sink.pause(); return; }
        if (track == null || paused) return;
        // Em pausa NAO paramos o carrier: descartamos o AC3 real ainda em buffer e mantemos o
        // fluxo vivo com silencio AC3 -> o recetor ARC nao perde o sync Dolby e nao solta ruido.
        synchronized (writeLock) {
            try { track.pause(); } catch (Throwable ignore) {}
            try { track.flush(); } catch (Throwable ignore) {}
        }
        paused = true;
        startKeepAlive();
    }

    private void resumeFromPause() {
        stopKeepAlive();
        synchronized (writeLock) {
            if (track != null) {
                try { track.pause(); } catch (Throwable ignore) {}
                try { track.flush(); } catch (Throwable ignore) {}
            }
        }
        // re-ancora o relogio: a proxima frame real fixa startPtsUs e a base do head
        headBase = (track != null) ? (track.getPlaybackHeadPosition() & 0xFFFFFFFFL) : 0;
        silenceFrames = 0;
        startPtsUs = C.TIME_UNSET;
        writtenOutFrames = 0;
        pendingAc3 = null;
        drained = false;
        paused = false;
        playing = false; // ensurePlaying() volta a dar play
    }

    private void startKeepAlive() {
        if (silenceAc3 == null || track == null || keepAliveOn) return;
        keepAliveOn = true;
        Thread th = new Thread(new Runnable() {
            @Override public void run() {
                ByteBuffer sb = ByteBuffer.allocateDirect(silenceAc3.length);
                synchronized (writeLock) { if (track != null) try { track.play(); } catch (Throwable ignore) {} }
                while (keepAliveOn) {
                    try {
                        sb.clear(); sb.put(silenceAc3); sb.flip();
                        synchronized (writeLock) {
                            if (!keepAliveOn || track == null) break;
                            int w = track.write(sb, sb.remaining(), AudioTrack.WRITE_NON_BLOCKING);
                            if (w > 0) silenceFrames += FRAME;
                        }
                        Thread.sleep(16);
                    } catch (InterruptedException ie) { break; }
                    catch (Throwable t) { break; }
                }
            }
        }, "st51-keepalive");
        th.setDaemon(true);
        keepAlive = th;
        th.start();
    }

    private void stopKeepAlive() {
        keepAliveOn = false;
        Thread t = keepAlive; keepAlive = null;
        if (t != null) { t.interrupt(); try { t.join(100); } catch (InterruptedException ie) {} }
    }

    @Override public void flush() {
        if (active) {
            stopKeepAlive();
            accCount = 0; havePrev = false; rsPos = 0; pendingAc3 = null;
            drained = false; writtenOutFrames = 0; startPtsUs = C.TIME_UNSET;
            silenceFrames = 0; headBase = 0; paused = false;
            if (track != null) {
                try { track.pause(); } catch (Throwable ignore) {}
                try { track.flush(); } catch (Throwable ignore) {}
                playing = false;
            }
        } else {
            sink.flush();
        }
    }

    @Override public void reset() {
        if (enc != 0) { Ac3Encoder.nativeClose(enc); enc = 0; }
        releaseTrack();
        active = false; accCount = 0; havePrev = false; rsPos = 0; pendingAc3 = null;
        drained = false; writtenOutFrames = 0; startPtsUs = C.TIME_UNSET;
        silenceFrames = 0; headBase = 0; paused = false;
        sink.reset();
    }
}
