package com.liskovsoft.smartyoutubetv2.common.exoplayer.versions.audio;

import android.util.Log;

/** Encoder AC-3 nativo (aften) para emitir 5.1 em bitstream. */
public final class Ac3Encoder {
    private static boolean sLoaded;
    public static final int FRAME_SAMPLES = 1536; // por canal

    static {
        try { System.loadLibrary("ac3enc"); sLoaded = true; }
        catch (Throwable t) { Log.e("ST51", "nao carregou libac3enc", t); sLoaded = false; }
    }

    public static boolean isAvailable() { return sLoaded; }

    public static native long nativeInit(int channels, int samplerate, int bitrate);
    public static native int nativeEncode(long handle, short[] pcm, byte[] out);
    public static native void nativeClose(long handle);
}
