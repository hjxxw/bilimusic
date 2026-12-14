package com.naman14.androidlame;

/**
 * Fluent configuration object for {@link AndroidLame}.
 *
 * <p>Field initialisers reproduce the defaults baked into the native library so
 * that a builder which is only partially configured still produces a valid
 * encoder.</p>
 */
public class LameBuilder {

    public enum Mode {
        STEREO, JSTEREO, MONO, DEFAULT
    }

    public enum VbrMode {
        VBR_OFF, VBR_RH, VBR_MTRH, VBR_ABR, VBR_DEFAUT
    }

    public String id3tagTitle = null;
    public String id3tagAlbum = null;
    public String id3tagArtist = null;
    public String id3tagComment = null;
    public String id3tagYear = null;

    /** 44100 Hz */
    public int inSampleRate = 44100;
    /** 0 means "same as inSampleRate" */
    public int outSampleRate = 0;
    public int outChannel = 2;
    /** kbps */
    public int outBitrate = 128;
    public float scaleInput = 1.0f;
    /** 0 = best/slowest .. 9 = worst/fastest */
    public int quality = 5;
    public Mode mode = Mode.DEFAULT;
    public VbrMode vbrMode = VbrMode.VBR_OFF;
    public int vbrQuality = 5;
    /** kbps, used only when {@link #vbrMode} is {@code VBR_ABR} */
    public int abrMeanBitrate = 128;
    /** Hz, 0 = let LAME decide */
    public int lowpassFreq = 0;
    /** Hz, 0 = let LAME decide */
    public int highpassFreq = 0;

    public AndroidLame build() {
        return new AndroidLame(this);
    }

    public LameBuilder setInSampleRate(int inSampleRate) {
        this.inSampleRate = inSampleRate;
        return this;
    }

    public LameBuilder setOutSampleRate(int outSampleRate) {
        this.outSampleRate = outSampleRate;
        return this;
    }

    public LameBuilder setOutChannels(int outChannels) {
        this.outChannel = outChannels;
        return this;
    }

    public LameBuilder setOutBitrate(int outBitrate) {
        this.outBitrate = outBitrate;
        return this;
    }

    public LameBuilder setScaleInput(float scaleInput) {
        this.scaleInput = scaleInput;
        return this;
    }

    public LameBuilder setQuality(int quality) {
        this.quality = quality;
        return this;
    }

    public LameBuilder setMode(Mode mode) {
        this.mode = mode;
        return this;
    }

    public LameBuilder setVbrMode(VbrMode vbrMode) {
        this.vbrMode = vbrMode;
        return this;
    }

    public LameBuilder setVbrQuality(int vbrQuality) {
        this.vbrQuality = vbrQuality;
        return this;
    }

    public LameBuilder setAbrMeanBitrate(int abrMeanBitrate) {
        this.abrMeanBitrate = abrMeanBitrate;
        return this;
    }

    public LameBuilder setLowpassFreqency(int lowpassFreq) {
        this.lowpassFreq = lowpassFreq;
        return this;
    }

    public LameBuilder setHighpassFreqency(int highpassFreq) {
        this.highpassFreq = highpassFreq;
        return this;
    }

    public LameBuilder setId3tagTitle(String id3tagTitle) {
        this.id3tagTitle = id3tagTitle;
        return this;
    }

    public LameBuilder setId3tagArtist(String id3tagArtist) {
        this.id3tagArtist = id3tagArtist;
        return this;
    }

    public LameBuilder setId3tagAlbum(String id3tagAlbum) {
        this.id3tagAlbum = id3tagAlbum;
        return this;
    }

    public LameBuilder setId3tagYear(String id3tagYear) {
        this.id3tagYear = id3tagYear;
        return this;
    }

    public LameBuilder setId3tagComment(String id3tagComment) {
        this.id3tagComment = id3tagComment;
        return this;
    }
}
