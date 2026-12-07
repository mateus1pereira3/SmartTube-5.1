package com.liskovsoft.smartyoutubetv2.common.exoplayer.versions.audio;

import com.google.android.exoplayer2.C;
import com.google.android.exoplayer2.audio.AudioProcessor;
import com.google.android.exoplayer2.audio.BaseAudioProcessor;
import android.util.Log;

import java.nio.ByteBuffer;

/**
 * Transforma audio estereo (2.0) de 16-bit em 5.1 (6 canais).
 *
 * Esquema de canais de saida (ordem ExoPlayer/Android 5.1):
 *   0 FL  = L
 *   1 FR  = R
 *   2 FC  = (L+R)/2          (voz ao centro)
 *   3 LFE = 0                (sub fica a cargo do sistema de som)
 *   4 BL  = L                (frente replicada atras)
 *   5 BR  = R
 *
 * So fica activo para entrada estereo 16-bit. Qualquer outro formato
 * (ja multicanal, float, etc.) passa ao lado sem ser tocado.
 */
public class SurroundUpmixAudioProcessor extends BaseAudioProcessor {
    private static final String TAG = SurroundUpmixAudioProcessor.class.getSimpleName();
    private static final int OUT_CHANNELS = 6;

    private boolean mEnabled = true;
    private boolean mActive;
    private boolean mFloat;

    public void setEnabled(boolean enabled) {
        mEnabled = enabled;
    }

    @Override
    public boolean configure(int sampleRateHz, int channelCount, @C.PcmEncoding int encoding)
            throws UnhandledFormatException {
        Log.i(TAG, "configure() in: ch=" + channelCount + " enc=" + encoding + " sr=" + sampleRateHz + " (PCM16=" + C.ENCODING_PCM_16BIT + " FLOAT=" + C.ENCODING_PCM_FLOAT + ")");

        boolean want = mEnabled && channelCount == 2
                && (encoding == C.ENCODING_PCM_16BIT || encoding == C.ENCODING_PCM_FLOAT);
        mFloat = encoding == C.ENCODING_PCM_FLOAT;

        if (!want) {
            mActive = false;
            return false; // inactivo -> o sink ignora este processador
        }

        mActive = true;
        Log.i(TAG, "Upmix 2.0 -> 5.1 ACTIVO (" + sampleRateHz + " Hz, float=" + mFloat + ")");
        return setInputFormat(sampleRateHz, channelCount, encoding);
    }

    @Override
    public boolean isActive() {
        return mActive;
    }

    @Override
    public int getOutputChannelCount() {
        return mActive ? OUT_CHANNELS : super.getOutputChannelCount();
    }

    @Override
    public void queueInput(ByteBuffer inputBuffer) {
        if (!mActive) {
            return;
        }

        int pos = inputBuffer.position();
        int limit = inputBuffer.limit();

        if (mFloat) {
            int sampleBytes = 4;
            int frameBytes = 2 * sampleBytes;
            int frames = (limit - pos) / frameBytes;
            ByteBuffer out = replaceOutputBuffer(frames * OUT_CHANNELS * sampleBytes);
            for (int i = 0; i < frames; i++) {
                float l = inputBuffer.getFloat(pos + i * frameBytes);
                float r = inputBuffer.getFloat(pos + i * frameBytes + sampleBytes);
                float c = (l + r) * 0.5f;
                out.putFloat(l);   // FL
                out.putFloat(r);   // FR
                out.putFloat(c);   // FC
                out.putFloat(0f);  // LFE
                out.putFloat(l);   // BL
                out.putFloat(r);   // BR
            }
            out.flip();
        } else {
            int frameBytes = 4; // 2 canais * 2 bytes
            int frames = (limit - pos) / frameBytes;
            ByteBuffer out = replaceOutputBuffer(frames * OUT_CHANNELS * 2);
            for (int i = 0; i < frames; i++) {
                short l = inputBuffer.getShort(pos + i * frameBytes);
                short r = inputBuffer.getShort(pos + i * frameBytes + 2);
                short c = (short) ((l + r) >> 1);
                out.putShort(l);   // FL
                out.putShort(r);   // FR
                out.putShort(c);   // FC
                out.putShort((short) 0); // LFE
                out.putShort(l);   // BL
                out.putShort(r);   // BR
            }
            out.flip();
        }

        inputBuffer.position(limit);
    }
}
