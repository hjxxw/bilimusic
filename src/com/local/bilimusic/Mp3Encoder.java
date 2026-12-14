package com.local.bilimusic;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.OutputStream;

import de.sciss.jump3r.mp3.BitStream;
import de.sciss.jump3r.mp3.BRHist;
import de.sciss.jump3r.mp3.GainAnalysis;
import de.sciss.jump3r.mp3.ID3Tag;
import de.sciss.jump3r.mp3.Lame;
import de.sciss.jump3r.mp3.LameGlobalFlags;
import de.sciss.jump3r.mp3.MPEGMode;
import de.sciss.jump3r.mp3.Parse;
import de.sciss.jump3r.mp3.Presets;
import de.sciss.jump3r.mp3.Quantize;
import de.sciss.jump3r.mp3.QuantizePVT;
import de.sciss.jump3r.mp3.Reservoir;
import de.sciss.jump3r.mp3.Takehiro;
import de.sciss.jump3r.mp3.VBRTag;
import de.sciss.jump3r.mp3.Version;
import de.sciss.jump3r.mpg.Common;
import de.sciss.jump3r.mpg.Interface;
import de.sciss.jump3r.mpg.MPGLib;

/**
 * 标准 MPEG-1 Layer III 编码器。
 *
 * <p>优先走原生 LAME（libandroidlame.so，NDK 编译的 C 实现），速度是纯 Java
 * 版的十几倍，这是把整首歌压缩进 15 秒的关键；只有当原生库加载失败时，
 * 才回退到纯 Java 的 jump3r。
 */
public class Mp3Encoder {

    private static final int FRAME = 1152; // MPEG-1 Layer III 每帧采样数

    /** 0=还没试 1=原生可用 2=原生不可用（已回退） */
    private static int sNative = 0;

    // ---- 纯 Java 回退路径
    private Lame lame;
    private LameGlobalFlags gfp;
    private int[] lbuf = new int[FRAME];
    private int[] rbuf = new int[FRAME];
    private int pending = 0;

    // ---- 原生路径
    private com.naman14.androidlame.AndroidLame nat;
    private short[] nbuf;
    private int npending = 0;

    private OutputStream out;
    /** 未加缓冲的底层流，保留引用便于需要时直接操作。 */
    private OutputStream raw;

    private int channels;
    private int sampleRate;
    private int bitrate;

    private byte[] mp3buf = new byte[1 << 17];
    private long writtenBytes = 0;
    private long samplesIn = 0;
    private boolean closed = false;

    /** 原生 LAME 可能自己又写一个 ID3v2，这里在流头部把它跳掉，避免双重标签。 */
    private final Id3Skip skip = new Id3Skip();

    /** 编码结果统计，用于下载完成后的校验。 */
    public long getBytesWritten() {
        return writtenBytes;
    }

    public long getSamplesEncoded() {
        return samplesIn;
    }

    public int getSampleRate() {
        return sampleRate;
    }

    public int getChannels() {
        return channels;
    }

    public int getBitrate() {
        return bitrate;
    }

    /** 是否成功跑在原生 LAME 上（用于日志与自检）。 */
    public boolean isNative() {
        return nat != null;
    }

    /**
     * @param tag 可空。若非空，会先写入 ID3v2.3 标签。
     */
    public void open(OutputStream os, int inSampleRate, int inChannels, int kbps,
                     Id3v2Tag tag) throws Exception {
        // 编码是每帧几百字节的小写入，直接怼在文件流上会频繁进内核。
        this.raw = os;
        this.out = new java.io.BufferedOutputStream(os, 1 << 16);
        this.channels = inChannels >= 2 ? 2 : 1;
        this.sampleRate = normalizeRate(inSampleRate);
        this.bitrate = kbps;

        if (tag != null) {
            byte[] t = tag.build();
            if (t != null && t.length > 0) {
                out.write(t);
                writtenBytes += t.length;
                skip.disarm(); // 我们自己已经写过头部，不再过滤
            }
        }

        if (openNative()) {
            return;
        }
        openJava();
    }

    // ---------------------------------------------------------------- 原生 LAME

    private boolean openNative() {
        if (sNative == 2) {
            return false;
        }
        try {
            com.naman14.androidlame.LameBuilder b = new com.naman14.androidlame.LameBuilder();
            b.setInSampleRate(this.sampleRate);
            b.setOutSampleRate(this.sampleRate);
            b.setOutChannels(this.channels);
            b.setOutBitrate(this.bitrate);
            // 原生实现下 quality 4 已经远超实时，音质接近最高档
            b.setQuality(4);
            b.setMode(this.channels == 1 ? com.naman14.androidlame.LameBuilder.Mode.MONO
                    : com.naman14.androidlame.LameBuilder.Mode.JSTEREO);
            b.setVbrMode(com.naman14.androidlame.LameBuilder.VbrMode.VBR_OFF);
            b.setScaleInput(1.0f);
            nat = new com.naman14.androidlame.AndroidLame(b);
            nbuf = new short[FRAME * this.channels];
            npending = 0;
            sNative = 1;
            return true;
        } catch (Throwable t) {
            android.util.Log.w("Mp3Enc", "原生 LAME 不可用，回退纯 Java: " + t);
            sNative = 2;
            nat = null;
            nbuf = null;
            return false;
        }
    }

    private void natEncode(int framesPerChannel) throws IOException {
        int n = nat.encodeBufferInterLeaved(nbuf, framesPerChannel, mp3buf);
        if (n < 0) {
            throw new IOException("LAME 编码失败 rc=" + n);
        }
        if (n > 0) {
            emit(mp3buf, 0, n);
        }
        samplesIn += framesPerChannel;
    }

    // ---------------------------------------------------------------- 纯 Java 回退

    private void openJava() throws Exception {
        GainAnalysis ga = new GainAnalysis();
        BitStream bs = new BitStream();
        Presets p = new Presets();
        QuantizePVT qupvt = new QuantizePVT();
        Quantize qu = new Quantize();
        VBRTag vbr = new VBRTag();
        Version ver = new Version();
        ID3Tag id3 = new ID3Tag();
        Reservoir rv = new Reservoir();
        Takehiro tak = new Takehiro();
        Parse parse = new Parse();
        BRHist hist = new BRHist();
        MPGLib mpg = new MPGLib();
        Interface intf = new Interface();
        Common common = new Common();

        lame = new Lame();
        lame.setModules(ga, bs, p, qupvt, qu, vbr, ver, id3, mpg);
        bs.setModules(ga, mpg, ver, vbr);
        id3.setModules(bs, ver);
        p.setModules(lame);
        qu.setModules(bs, rv, qupvt, tak);
        qupvt.setModules(tak, rv, lame.enc.psy);
        rv.setModules(bs);
        tak.setModules(qupvt);
        vbr.setModules(lame, bs, ver);
        parse.setModules(ver, id3, p);
        mpg.setModules(intf, common);
        intf.setModules(vbr, common);

        gfp = lame.lame_init();
        gfp.num_channels = this.channels;
        gfp.in_samplerate = this.sampleRate;
        gfp.out_samplerate = this.sampleRate;
        gfp.mode = this.channels == 1 ? MPEGMode.MONO : MPEGMode.JOINT_STEREO;
        gfp.brate = this.bitrate;
        // LAME 的 quality 是"搜索精度"：0 最慢最好、9 最快。
        // 纯 Java 版只能取最快档，否则手机上慢到不可接受。
        gfp.quality = 9;
        gfp.bWriteVbrTag = false;
        gfp.findReplayGain = false;
        gfp.write_id3tag_automatic = false;

        id3.id3tag_init(gfp);

        int rc = lame.lame_init_params(gfp);
        if (rc < 0) {
            throw new IOException("LAME 初始化失败 rc=" + rc);
        }
        // 用 LAME 实际生效的参数回报
        this.sampleRate = gfp.out_samplerate;
        this.channels = gfp.num_channels;
        this.bitrate = gfp.brate;
        lame.lame_init_bitstream(gfp);
    }

    private static int normalizeRate(int r) {
        if (r == 32000 || r == 44100 || r == 48000) {
            return r;
        }
        return r >= 44100 ? 48000 : 44100;
    }

    /** 喂入解码得到的 16bit 小端 PCM。 */
    public void write(byte[] pcm, int off, int len) throws IOException {
        if (closed) {
            throw new IOException("encoder closed");
        }
        int bps = 2 * channels;
        int end = off + (len - (len % bps));
        if (nat != null) {
            int i = off;
            while (i < end) {
                int base = npending * channels;
                if (channels == 2) {
                    nbuf[base] = (short) ((pcm[i] & 0xFF) | (pcm[i + 1] << 8));
                    nbuf[base + 1] = (short) ((pcm[i + 2] & 0xFF) | (pcm[i + 3] << 8));
                } else {
                    nbuf[base] = (short) ((pcm[i] & 0xFF) | (pcm[i + 1] << 8));
                }
                i += bps;
                npending++;
                if (npending == FRAME) {
                    natEncode(npending);
                    npending = 0;
                }
            }
            return;
        }
        int i = off;
        while (i < end) {
            if (channels == 2) {
                lbuf[pending] = ((pcm[i] & 0xFF) | (pcm[i + 1] << 8));
                rbuf[pending] = ((pcm[i + 2] & 0xFF) | (pcm[i + 3] << 8));
            } else {
                lbuf[pending] = ((pcm[i] & 0xFF) | (pcm[i + 1] << 8));
            }
            i += bps;
            pending++;
            if (pending == FRAME) {
                flushFrame();
            }
        }
    }

    private void flushFrame() throws IOException {
        int n = lame.lame_encode_buffer_int(gfp, lbuf, channels == 2 ? rbuf : lbuf,
                pending, mp3buf, 0, mp3buf.length);
        pending = 0;
        if (n < 0) {
            throw new IOException("LAME 编码失败 rc=" + n);
        }
        if (n > 0) {
            emit(mp3buf, 0, n);
            samplesIn += FRAME;
        }
    }

    /** 统一出口：过滤掉原生库可能自己写的 ID3v2 头，再落盘。 */
    private void emit(byte[] b, int off, int len) throws IOException {
        if (skip.active) {
            int n = skip.feed(b, off, len, out);
            writtenBytes += n;
            return;
        }
        out.write(b, off, len);
        writtenBytes += len;
    }

    /** 结束编码，写出尾部，返回写出的字节数。 */
    public long finish() throws IOException {
        if (closed) {
            return writtenBytes;
        }
        closed = true;
        if (nat != null) {
            if (npending > 0) {
                natEncode(npending);
                npending = 0;
            }
            int n = nat.flush(mp3buf);
            if (n > 0) {
                emit(mp3buf, 0, n);
            }
            try {
                nat.close();
            } catch (Throwable ignored) {
            }
            nat = null;
            skip.flushTo(out);
            out.flush();
            return writtenBytes;
        }
        if (pending > 0) {
            flushFrame();
        }
        int n = lame.lame_encode_flush_nogap(gfp, mp3buf, mp3buf.length);
        if (n > 0) {
            emit(mp3buf, 0, n);
        }
        try {
            lame.lame_close(gfp);
        } catch (Throwable ignored) {
        }
        out.flush();
        return writtenBytes;
    }

    public void abort() {
        closed = true;
        if (nat != null) {
            try {
                nat.close();
            } catch (Throwable ignored) {
            }
            nat = null;
        }
        try {
            if (gfp != null) {
                lame.lame_close(gfp);
            }
        } catch (Throwable ignored) {
        }
    }

    /**
     * 流式跳过数据开头的 ID3v2 标签。原生 libandroidlame 在传了 id3 字段时会
     * 自己写一份 ID3v2.3，那样文件里就会出现两个连续标签；这里只放行标签之后
     * 的帧数据，保证最终文件只有一个我们精心构造的（带封面的）标签。
     */
    private static final class Id3Skip {
        boolean active = true;
        private final byte[] head = new byte[10];
        private int hn = 0;
        private long toSkip = 0;

        void disarm() {
            active = false;
        }

        /** @return 真正写出到 out 的字节数 */
        int feed(byte[] b, int off, int len, OutputStream out) throws IOException {
            // 先攒够 10 字节判断是不是 "ID3"
            while (hn < 10 && len > 0) {
                head[hn++] = b[off++];
                len--;
            }
            if (hn < 10) {
                return 0;
            }
            if (toSkip == 0) {
                boolean isId3 = head[0] == 'I' && head[1] == 'D' && head[2] == '3';
                if (isId3) {
                    int size = ((head[6] & 0x7F) << 21) | ((head[7] & 0x7F) << 14)
                            | ((head[8] & 0x7F) << 7) | (head[9] & 0x7F);
                    boolean footer = (head[5] & 0x10) != 0;
                    toSkip = 10L + size + (footer ? 10 : 0);
                } else {
                    toSkip = -1; // 不是 ID3，原样放行这 10 字节
                }
            }
            if (toSkip == -1) {
                active = false;
                out.write(head, 0, 10);
                if (len > 0) {
                    out.write(b, off, len);
                }
                return 10 + len;
            }
            // toSkip > 0：丢弃前 toSkip-10 字节（那 10 字节头也已丢弃）
            long drop = toSkip - 10;
            int d = (int) Math.min(drop, len);
            toSkip -= d;
            off += d;
            len -= d;
            int w = 0;
            if (toSkip == 0) {
                active = false; // head 已丢，后续正常
                if (len > 0) {
                    out.write(b, off, len);
                    w = len;
                }
            }
            return w;
        }

        void flushTo(OutputStream out) throws IOException {
            if (active && hn > 0 && toSkip == -1) {
                out.write(head, 0, hn);
            }
        }
    }

    // ---------------------------------------------------------------- ID3v2.3

    /** 极简 ID3v2.3 标签构造器（UTF-16 文本 + 可选封面）。 */
    public static class Id3v2Tag {
        public String title = "";
        public String artist = "";
        public String album = "";
        public String comment = "";
        public byte[] cover;
        public String coverMime = "image/jpeg";

        public byte[] build() {
            try {
                ByteArrayOutputStream body = new ByteArrayOutputStream(1024);
                addText(body, "TIT2", title);
                addText(body, "TPE1", artist);
                addText(body, "TALB", album);
                addText(body, "TCON", "Pop");
                if (cover != null && cover.length > 0) {
                    addApic(body, coverMime, cover);
                }
                if (comment != null && comment.length() > 0) {
                    body.write(textFrame("COMM", "eng", comment));
                }
                byte[] b = body.toByteArray();
                int size = b.length;
                byte[] head = new byte[10];
                head[0] = 'I';
                head[1] = 'D';
                head[2] = '3';
                head[3] = 3;    // v2.3
                head[4] = 0;    // rev
                head[5] = 0;    // flags
                head[6] = (byte) ((size >> 21) & 0x7F);
                head[7] = (byte) ((size >> 14) & 0x7F);
                head[8] = (byte) ((size >> 7) & 0x7F);
                head[9] = (byte) (size & 0x7F);
                ByteArrayOutputStream all = new ByteArrayOutputStream(size + 10);
                all.write(head);
                all.write(b);
                return all.toByteArray();
            } catch (Exception e) {
                return new byte[0];
            }
        }

        private void addText(ByteArrayOutputStream o, String id, String value)
                throws IOException {
            if (value == null || value.trim().length() == 0) {
                return;
            }
            o.write(textFrame(id, null, value));
        }

        /** UTF-16LE with BOM，编码字节 0x01。 */
        private byte[] textFrame(String id, String lang, String value) throws IOException {
            byte[] txt = value.getBytes("UTF-16LE");
            boolean comm = lang != null;
            int extra = comm ? 4 : 1; // encoding + (lang 3)
            int size = extra + txt.length + 2;
            ByteArrayOutputStream f = new ByteArrayOutputStream(size + 10);
            f.write(id.getBytes("US-ASCII"));
            f.write((size >> 24) & 0xFF);
            f.write((size >> 16) & 0xFF);
            f.write((size >> 8) & 0xFF);
            f.write(size & 0xFF);
            f.write(0);
            f.write(0);
            f.write(0x01); // UTF-16 with BOM
            if (comm) {
                f.write(lang.getBytes("US-ASCII"), 0, 3);
            }
            f.write(0xFF);
            f.write(0xFE); // LE BOM
            f.write(txt);
            return f.toByteArray();
        }

        private void addApic(ByteArrayOutputStream o, String mime, byte[] img)
                throws IOException {
            byte[] m = mime.getBytes("US-ASCII");
            byte[] desc = new byte[]{0x00, 0x00}; // UTF-16 empty desc
            int size = 1 + m.length + 1 + 1 + desc.length + img.length;
            o.write("APIC".getBytes("US-ASCII"));
            o.write((size >> 24) & 0xFF);
            o.write((size >> 16) & 0xFF);
            o.write((size >> 8) & 0xFF);
            o.write(size & 0xFF);
            o.write(0);
            o.write(0);
            o.write(0x01); // UTF-16
            o.write(m);
            o.write(0);
            o.write(0x03); // front cover
            o.write(desc);
            o.write(img);
        }
    }
}
