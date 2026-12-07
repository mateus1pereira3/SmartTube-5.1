package com.liskovsoft.smartyoutubetv2.common.exoplayer.versions.audio;

import android.util.Log;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.PlaybackParameters;
import com.google.android.exoplayer2.audio.AudioAttributes;
import com.google.android.exoplayer2.audio.AudioSink;
import com.google.android.exoplayer2.audio.AuxEffectInfo;
import com.google.android.exoplayer2.util.Util;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * AudioSink decorador: recebe PCM estereo, faz upmix 2.0 -> 5.1 e codifica em AC-3
 * (via {@link Ac3Encoder}), entregando o bitstream a um AudioSink interno
 * (DefaultAudioSink) configurado para saida AC-3. Assim o 5.1 passa por HDMI/ARC
 * em bitstream Dolby Digital, que o recetor descodifica.
 */
public final class Ac3EncoderSink implements AudioSink {
    private static final String TAG = "ST51";
    private static final int FRAME = Ac3Encoder.FRAME_SAMPLES; // 1536
    private static final int BITRATE = 448;

    private final AudioSink sink;

    private boolean active;         // a transcodificar?
    private int inRate;
    private int inChannels;
    private int inEncoding;

    private long enc;               // handle nativo
    private final short[] acc = new short[FRAME * 2]; // estereo acumulado
    private int accCount;           // frames estereo no acumulador
    private long accStartTimeUs;
    private final short[] frame6 = new short[FRAME * 6];
    private final byte[] ac3 = new byte[3840];

    private ByteBuffer pending;     // frame AC3 nao aceite ainda
    private long pendingTimeUs;
    private boolean drained;

    public Ac3EncoderSink(AudioSink inner) {
        this.sink = inner;
    }

    @Override public void setListener(Listener listener) { sink.setListener(listener); }

    @Override public boolean supportsOutput(int channelCount, int encoding) {
        return sink.supportsOutput(channelCount, encoding);
    }

    @Override public long getCurrentPositionUs(boolean sourceEnded) {
        return sink.getCurrentPositionUs(sourceEnded);
    }

    @Override
    public void configure(int inputEncoding, int inputChannelCount, int inputSampleRate,
                          int specifiedBufferSize, int[] outputChannels,
                          int trimStartFrames, int trimEndFrames) throws ConfigurationException {
        boolean pcm = Util.isEncodingLinearPcm(inputEncoding);
        boolean canEncode = pcm && Ac3Encoder.isAvailable()
                && (inputSampleRate == 48000 || inputSampleRate == 44100 || inputSampleRate == 32000);

        if (canEncode) {
            inEncoding = inputEncoding;
            inChannels = inputChannelCount;
            inRate = inputSampleRate;
            if (enc != 0) { Ac3Encoder.nativeClose(enc); enc = 0; }
            enc = Ac3Encoder.nativeInit(6, inRate, BITRATE);
            if (enc != 0) {
                active = true;
                accCount = 0; pending = null; drained = false;
                Log.i(TAG, "Ac3EncoderSink ACTIVO (in " + inputChannelCount + "ch " + inRate + "Hz enc=" + inputEncoding + " -> AC3 5.1)");
                sink.configure(C.ENCODING_AC3, 6, inRate, 0, null, 0, 0);
                return;
            }
            Log.e(TAG, "encoder AC3 init falhou; a sair em PCM normal");
        }
        active = false;
        sink.configure(inputEncoding, inputChannelCount, inputSampleRate,
                specifiedBufferSize, outputChannels, trimStartFrames, trimEndFrames);
    }

    @Override public void play() { sink.play(); }
    @Override public void handleDiscontinuity() { sink.handleDiscontinuity(); }

    @Override
    public boolean handleBuffer(ByteBuffer buffer, long presentationTimeUs)
            throws InitializationException, WriteException {
        if (!active) {
            return sink.handleBuffer(buffer, presentationTimeUs);
        }
        if (pending != null) {
            if (!sink.handleBuffer(pending, pendingTimeUs)) return false;
            pending = null;
        }

        buffer.order(ByteOrder.LITTLE_ENDIAN);
        boolean isFloat = inEncoding == C.ENCODING_PCM_FLOAT;
        int bytesPerSample = isFloat ? 4 : 2;
        int frameBytes = inChannels * bytesPerSample;

        while (buffer.remaining() >= frameBytes) {
            if (accCount == 0) {
                // tempo da primeira amostra que vai entrar no acumulador
                int consumed = (buffer.position()) / frameBytes; // frames ja lidos deste buffer
                accStartTimeUs = presentationTimeUs + (consumed * 1_000_000L / inRate);
            }
            short l, r;
            if (isFloat) {
                float fl = buffer.getFloat();
                float fr = inChannels >= 2 ? buffer.getFloat() : fl;
                for (int c = 2; c < inChannels; c++) buffer.getFloat(); // descarta extra
                l = clip(fl); r = clip(fr);
            } else {
                l = buffer.getShort();
                r = inChannels >= 2 ? buffer.getShort() : l;
                for (int c = 2; c < inChannels; c++) buffer.getShort();
            }
            acc[accCount * 2] = l;
            acc[accCount * 2 + 1] = r;
            accCount++;

            if (accCount == FRAME) {
                upmix();
                int n = Ac3Encoder.nativeEncode(enc, frame6, ac3);
                long t = accStartTimeUs;
                accCount = 0;
                if (n > 0) {
                    ByteBuffer out = ByteBuffer.allocate(n);
                    out.put(ac3, 0, n);
                    out.flip();
                    if (!sink.handleBuffer(out, t)) {
                        pending = out; pendingTimeUs = t;
                        return false; // buffer parcialmente consumido; repete depois
                    }
                }
            }
        }
        return true;
    }

    private void upmix() {
        for (int i = 0; i < FRAME; i++) {
            int l = acc[i * 2];
            int r = acc[i * 2 + 1];
            int base = i * 6;
            frame6[base]     = (short) l;           // FL
            frame6[base + 1] = (short) r;           // FR
            frame6[base + 2] = (short) ((l + r) >> 1); // FC
            frame6[base + 3] = 0;                    // LFE
            frame6[base + 4] = (short) l;           // BL
            frame6[base + 5] = (short) r;           // BR
        }
    }

    private static short clip(float f) {
        int v = (int) (f * 32767.0f);
        if (v > 32767) v = 32767; else if (v < -32768) v = -32768;
        return (short) v;
    }

    @Override
    public void playToEndOfStream() throws WriteException {
        if (!active) { sink.playToEndOfStream(); return; }
        try {
            if (pending != null) {
                if (!sink.handleBuffer(pending, pendingTimeUs)) return;
                pending = null;
            }
            if (!drained && accCount > 0) {
                for (int i = accCount; i < FRAME; i++) { acc[i * 2] = 0; acc[i * 2 + 1] = 0; }
                int saved = accCount; accCount = FRAME;
                upmix();
                accCount = 0;
                int n = Ac3Encoder.nativeEncode(enc, frame6, ac3);
                if (n > 0) {
                    ByteBuffer out = ByteBuffer.allocate(n);
                    out.put(ac3, 0, n); out.flip();
                    if (!sink.handleBuffer(out, accStartTimeUs)) { pending = out; pendingTimeUs = accStartTimeUs; return; }
                }
            }
            drained = true;
        } catch (InitializationException e) {
            throw new WriteException(0);
        }
        sink.playToEndOfStream();
    }

    @Override public boolean isEnded() {
        return active ? (pending == null && accCount == 0 && drained && sink.isEnded()) : sink.isEnded();
    }

    @Override public boolean hasPendingData() {
        return active ? (pending != null || accCount > 0 || sink.hasPendingData()) : sink.hasPendingData();
    }

    @Override public PlaybackParameters setPlaybackParameters(PlaybackParameters p) { return sink.setPlaybackParameters(p); }
    @Override public PlaybackParameters getPlaybackParameters() { return sink.getPlaybackParameters(); }
    @Override public void setAudioAttributes(AudioAttributes a) { sink.setAudioAttributes(a); }
    @Override public void setAudioSessionId(int id) { sink.setAudioSessionId(id); }
    @Override public void setAuxEffectInfo(AuxEffectInfo info) { sink.setAuxEffectInfo(info); }
    @Override public void enableTunnelingV21(int id) { sink.enableTunnelingV21(id); }
    @Override public void disableTunneling() { sink.disableTunneling(); }
    @Override public void setVolume(float v) { sink.setVolume(v); }
    @Override public void pause() { sink.pause(); }

    @Override public void flush() {
        accCount = 0; pending = null; drained = false;
        sink.flush();
    }

    @Override public void reset() {
        if (enc != 0) { Ac3Encoder.nativeClose(enc); enc = 0; }
        active = false; accCount = 0; pending = null; drained = false;
        sink.reset();
    }
}
