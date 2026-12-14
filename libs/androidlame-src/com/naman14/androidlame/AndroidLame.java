package com.naman14.androidlame;

/**
 * Java-visible surface of the bundled native LAME encoder (libandroidlame.so).
 *
 * <p>Every native method below maps 1:1 to a JNI export that is already present
 * in the four shipped .so files:</p>
 * <pre>
 * Java_com_naman14_androidlame_AndroidLame_initialize
 * Java_com_naman14_androidlame_AndroidLame_initializeDefault
 * Java_com_naman14_androidlame_AndroidLame_lameEncode
 * Java_com_naman14_androidlame_AndroidLame_encodeBufferInterleaved
 * Java_com_naman14_androidlame_AndroidLame_lameFlush
 * Java_com_naman14_androidlame_AndroidLame_lameClose
 * </pre>
 *
 * <p>The native side keeps one global {@code lame_global_flags*} per process, so
 * this class is a singleton-by-convention wrapper: construct at most one
 * instance at a time and call {@link #close()} before creating another.</p>
 */
public class AndroidLame {

    static {
        System.loadLibrary("androidlame");
    }

    /** Uses the native library defaults (44.1 kHz in/out, 2 ch, 128 kbps). */
    public AndroidLame() {
        initializeDefault();
    }

    /** Applies every field of {@code b} to the native encoder. */
    public AndroidLame(LameBuilder b) {
        initialize(b);
    }

    /** Interleaved PCM (16-bit shorts) -> MP3. Returns bytes written into {@code mp3buf}. */
    public int encodeBufferInterLeaved(short[] buffer, int samplesPerChannel, byte[] mp3buf) {
        return encodeBufferInterleaved(buffer, samplesPerChannel, mp3buf);
    }

    /** Non-interleaved (per-channel planar) PCM -> MP3. */
    public int encode(short[] left, short[] right, int samplesPerChannel, byte[] mp3buf) {
        return lameEncode(left, right, samplesPerChannel, mp3buf);
    }

    /** Flushes the remaining MP3 frames. Returns bytes written into {@code mp3buf}. */
    public int flush(byte[] mp3buf) {
        return lameFlush(mp3buf);
    }

    /** Releases the native {@code lame_global_flags*}. Safe to call once. */
    public void close() {
        lameClose();
    }

    // ---------------------------------------------------------------- native

    private static native void initializeDefault();

    private static native void initialize(int inSamplerate, int outChannel,
                                         int outSamplerate, int outBitrate, float scaleInput,
                                         int mode, int vbrMode, int quality, int vbrQuality,
                                         int abrMeanBitrate, int lowpassFreq, int highpassFreq,
                                         String id3tagTitle, String id3tagArtist,
                                         String id3tagAlbum, String id3tagYear,
                                         String id3tagComment);

    private static native int lameEncode(short[] bufferL, short[] bufferR,
                                        int samplesPerChannel, byte[] mp3buf);

    private static native int encodeBufferInterleaved(short[] buffer, int samplesPerChannel,
                                                     byte[] mp3buf);

    private static native int lameFlush(byte[] mp3buf);

    private static native void lameClose();

    // ------------------------------------------------------------ internal

    private void initialize(LameBuilder b) {
        initialize(
                b.inSampleRate,
                b.outChannel,
                b.outSampleRate,
                b.outBitrate,
                b.scaleInput,
                intForMode(b.mode),
                intForVbrMode(b.vbrMode),
                b.quality,
                b.vbrQuality,
                b.abrMeanBitrate,
                b.lowpassFreq,
                b.highpassFreq,
                b.id3tagTitle,
                b.id3tagArtist,
                b.id3tagAlbum,
                b.id3tagYear,
                b.id3tagComment);
    }

    /** Mode -> the integer the native switch statement expects. */
    private static int intForMode(LameBuilder.Mode mode) {
        if (mode == null) return -1;
        switch (mode) {
            case STEREO:   return 0;
            case JSTEREO:  return 1;
            case MONO:     return 3;
            case DEFAULT:  return 4;
            default:       return -1;
        }
    }

    /** VbrMode -> the integer the native switch statement expects. */
    private static int intForVbrMode(LameBuilder.VbrMode vbrMode) {
        if (vbrMode == null) return -1;
        switch (vbrMode) {
            case VBR_OFF:    return 0;
            case VBR_RH:     return 2;
            case VBR_ABR:    return 3;
            case VBR_MTRH:   return 4;
            case VBR_DEFAUT: return 6;
            default:         return -1;
        }
    }
}
