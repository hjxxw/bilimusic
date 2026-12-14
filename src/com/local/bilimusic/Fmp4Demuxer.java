package com.local.bilimusic;

import java.io.File;
import java.io.RandomAccessFile;
import java.util.ArrayList;
import java.util.List;

/**
 * 纯 Java 的 fMP4(m4s) 解复用器，作为 MediaExtractor 不可用时的兜底。
 * 只做 B 站音频需要的最小集合：
 *   moov/trak/mdia/minf/stbl/stsd/esds  -> AudioSpecificConfig(csd-0)
 *   moof/traf/tfhd|tfdt|trun            -> 每个 sample 的偏移/长度/时长
 */
public final class Fmp4Demuxer {

    public static class Sample {
        public byte[] data;
        public int duration;
    }

    public static class Result {
        public boolean ok = false;
        public String error = "";
        public int sampleRate = 48000;
        public int channels = 2;
        public byte[] csd;
        public int maxSampleSize = 0;
        public long totalDuration = 0;
        public List<Sample> samples = new ArrayList<Sample>();
    }

    private static final int BOX_FTYP = fourcc("ftyp");
    private static final int BOX_MOOV = fourcc("moov");
    private static final int BOX_MOOF = fourcc("moof");
    private static final int BOX_MDAT = fourcc("mdat");
    private static final int BOX_TRAK = fourcc("trak");
    private static final int BOX_MDIA = fourcc("mdia");
    private static final int BOX_MINF = fourcc("minf");
    private static final int BOX_STBL = fourcc("stbl");
    private static final int BOX_STSD = fourcc("stsd");
    private static final int BOX_ESDS = fourcc("esds");
    private static final int BOX_TRAF = fourcc("traf");
    private static final int BOX_TFHD = fourcc("tfhd");
    private static final int BOX_TFDT = fourcc("tfdt");
    private static final int BOX_TRUN = fourcc("trun");
    private static final int BOX_MDHD = fourcc("mdhd");
    private static final int BOX_MP4A = fourcc("mp4a");
    private static final int BOX_SOUN = fourcc("soun");
    private static final int BOX_HDLR = fourcc("hdlr");

    private static int fourcc(String s) {
        return ((s.charAt(0) & 0xFF) << 24) | ((s.charAt(1) & 0xFF) << 16)
                | ((s.charAt(2) & 0xFF) << 8) | (s.charAt(3) & 0xFF);
    }

    private final byte[] buf;
    private final long base;

    private Fmp4Demuxer(byte[] buf, long base) {
        this.buf = buf;
        this.base = base;
    }

    public static Result demux(File f) throws Exception {
        Result r = new Result();
        long len = f.length();
        if (len < 1024) {
            r.error = "文件太小";
            return r;
        }
        RandomAccessFile raf = new RandomAccessFile(f, "r");
        byte[] all;
        try {
            all = new byte[(int) len];
            raf.readFully(all);
        } finally {
            raf.close();
        }
        Fmp4Demuxer d = new Fmp4Demuxer(all, 0);
        try {
            d.run(r);
        } catch (Exception e) {
            r.ok = false;
            r.error = e.getMessage() == null ? e.toString() : e.getMessage();
        }
        return r;
    }

    private void run(Result r) throws Exception {
        // 1) 扫顶层 box，拿 moov
        long p = 0;
        long moovOff = -1, moovEnd = -1;
        List<long[]> moofs = new ArrayList<long[]>();
        while (p + 8 <= buf.length) {
            long[] box = boxAt(p);
            if (box == null) {
                break;
            }
            int type = (int) box[2];
            long size = box[1];
            if (type == BOX_MOOV) {
                moovOff = p + box[0];
                moovEnd = p + size;
            } else if (type == BOX_MOOF) {
                moofs.add(new long[]{p, size});
            }
            p += size;
        }
        if (moovOff < 0) {
            throw new Exception("找不到 moov");
        }
        parseMoov((int) moovOff, (int) moovEnd, r);
        if (r.csd == null || r.csd.length == 0) {
            throw new Exception("找不到 AudioSpecificConfig");
        }

        // 2) 逐个 moof 解析样本
        for (long[] m : moofs) {
            parseMoof((int) m[0], (int) m[1], r);
        }
        if (r.samples.isEmpty()) {
            throw new Exception("没有解析到音频样本");
        }
        r.ok = true;
    }

    /** 返回 {headerSize, totalSize, type}；非法返回 null。 */
    private long[] boxAt(long off) {
        if (off + 8 > buf.length) {
            return null;
        }
        int i = (int) off;
        long size = readU32(i);
        int type = readU32(i + 4);
        int hdr = 8;
        if (size == 1) {
            if (i + 16 > buf.length) {
                return null;
            }
            size = readU64(i + 8);
            hdr = 16;
        } else if (size == 0) {
            size = buf.length - off;
        }
        if (size < hdr || off + size > buf.length) {
            return null;
        }
        return new long[]{hdr, size, type & 0xFFFFFFFFL};
    }

    private void parseMoov(int start, int end, Result r) throws Exception {
        int p = start;
        while (p + 8 <= end) {
            long[] b = boxAt(p);
            if (b == null) {
                break;
            }
            int type = (int) b[2];
            int size = (int) b[1];
            if (type == BOX_TRAK) {
                if (parseTrak(p + (int) b[0], p + size, r)) {
                    return; // 找到音频轨就够
                }
            }
            p += size;
        }
    }

    private boolean parseTrak(int start, int end, Result r) throws Exception {
        int p = start;
        while (p + 8 <= end) {
            long[] b = boxAt(p);
            if (b == null) {
                break;
            }
            if ((int) b[2] == BOX_MDIA) {
                if (parseMdia(p + (int) b[0], p + (int) b[1], r)) {
                    return true;
                }
            }
            p += (int) b[1];
        }
        return false;
    }

    private boolean parseMdia(int start, int end, Result r) throws Exception {
        int p = start;
        int hdlrType = 0;
        int minfStart = -1, minfEnd = -1;
        while (p + 8 <= end) {
            long[] b = boxAt(p);
            if (b == null) {
                break;
            }
            int type = (int) b[2];
            if (type == BOX_HDLR) {
                int hp = p + (int) b[0] + 8; // version/flags + pre_defined
                if (hp + 4 <= buf.length) {
                    hdlrType = readU32(hp);
                }
            } else if (type == BOX_MINF) {
                minfStart = p + (int) b[0];
                minfEnd = p + (int) b[1];
            }
            p += (int) b[1];
        }
        if (hdlrType != BOX_SOUN || minfStart < 0) {
            return false;
        }
        int q = minfStart;
        while (q + 8 <= minfEnd) {
            long[] b = boxAt(q);
            if (b == null) {
                break;
            }
            if ((int) b[2] == BOX_STBL) {
                return parseStbl(q + (int) b[0], q + (int) b[1], r);
            }
            q += (int) b[1];
        }
        return false;
    }

    private boolean parseStbl(int start, int end, Result r) throws Exception {
        int p = start;
        while (p + 8 <= end) {
            long[] b = boxAt(p);
            if (b == null) {
                break;
            }
            if ((int) b[2] == BOX_STSD) {
                return parseStsd(p + (int) b[0], p + (int) b[1], r);
            }
            p += (int) b[1];
        }
        return false;
    }

    private boolean parseStsd(int start, int end, Result r) throws Exception {
        // stsd: version/flags(4) + entry_count(4)
        int p = start + 8;
        while (p + 8 <= end) {
            long[] b = boxAt(p);
            if (b == null) {
                break;
            }
            if ((int) b[2] == BOX_MP4A) {
                int entryStart = p + (int) b[0];
                // AudioSampleEntry: 6 reserved + 2 data_ref + 8 reserved + 2ch + 2bits
                //                   + 2 pre_defined + 2 reserved + 4 rate(16.16) = 28
                int chOff = entryStart + 8 + 8;
                if (chOff + 2 <= buf.length) {
                    r.channels = readU16(chOff);
                }
                int srOff = entryStart + 8 + 8 + 2 + 2 + 2 + 2;
                if (srOff + 4 <= buf.length) {
                    long sr = readU32(srOff) >>> 16;
                    if (sr > 0) {
                        r.sampleRate = (int) sr;
                    }
                }
                // 子 box 从 entryStart+28 开始
                int cp = entryStart + 28;
                int cend = p + (int) b[1];
                while (cp + 8 <= cend) {
                    long[] c = boxAt(cp);
                    if (c == null) {
                        break;
                    }
                    if ((int) c[2] == BOX_ESDS) {
                        r.csd = parseEsds(cp + (int) c[0], cp + (int) c[1]);
                    }
                    cp += (int) c[1];
                }
                return r.csd != null;
            }
            p += (int) b[1];
        }
        return false;
    }

    /** 从 esds 里挖出 DecoderSpecificInfo（AAC AudioSpecificConfig）。 */
    private byte[] parseEsds(int start, int end) {
        int p = start + 4; // version/flags
        // ES_Descriptor
        int[] r = readDescLength(p, end);
        if (r == null) {
            return null;
        }
        p = r[1];
        p += 2; // ES_ID
        int flags = buf[p] & 0xFF;
        p += 1;
        if ((flags & 0x80) != 0) {
            p += 2; // dependsOn
        }
        if ((flags & 0x40) != 0) {
            p += 1 + (buf[p] & 0xFF);
        }
        if ((flags & 0x20) != 0) {
            p += 2;
        }
        // DecoderConfigDescriptor
        if (p >= end) {
            return null;
        }
        r = readDescLength(p + 1, end);
        if (r == null) {
            return null;
        }
        p = r[1] + 13; // objectType(1) streamType(1) bufferSize(3) maxBr(4) avgBr(4)
        if (p >= end) {
            return null;
        }
        // DecoderSpecificInfo (tag 0x05)
        if ((buf[p] & 0xFF) != 0x05) {
            // 兜底：全文件找 0x05
            return null;
        }
        r = readDescLength(p + 1, end);
        if (r == null) {
            return null;
        }
        int len = r[0];
        int off = r[1];
        if (len <= 0 || off + len > buf.length) {
            return null;
        }
        byte[] csd = new byte[len];
        System.arraycopy(buf, off, csd, 0, len);
        return csd;
    }

    /** 返回 {length, dataOffset}。 */
    private int[] readDescLength(int p, int end) {
        int len = 0;
        int n = 0;
        while (p < end && n < 4) {
            int b = buf[p] & 0xFF;
            len = (len << 7) | (b & 0x7F);
            p++;
            n++;
            if ((b & 0x80) == 0) {
                return new int[]{len, p};
            }
        }
        return null;
    }

    private void parseMoof(int start, int size, Result r) throws Exception {
        int end = start + size;
        int p = start;
        while (p + 8 <= end) {
            long[] b = boxAt(p);
            if (b == null) {
                break;
            }
            if ((int) b[2] == BOX_TRAF) {
                parseTraf(p + (int) b[0], p + (int) b[1], r);
            }
            p += (int) b[1];
        }
    }

    private void parseTraf(int start, int end, Result r) throws Exception {
        int p = start;
        int defDur = 0, defSize = 0;
        long baseOff = 0;
        long dataOffsetBase = 0;
        boolean defaultBaseIsMoof = false;
        List<int[]> truns = new ArrayList<int[]>();
        while (p + 8 <= end) {
            long[] b = boxAt(p);
            if (b == null) {
                break;
            }
            int type = (int) b[2];
            int body = p + (int) b[0];
            if (type == BOX_TFHD) {
                int flags = ((buf[body] & 0xFF) << 16) | ((buf[body + 1] & 0xFF) << 8)
                        | (buf[body + 2] & 0xFF);
                int q = body + 4 + 4; // version/flags + track_ID
                if ((flags & 0x000001) != 0) {
                    baseOff = readU64(q);
                    q += 8;
                }
                if ((flags & 0x000002) != 0) {
                    q += 4; // sample_description_index
                }
                if ((flags & 0x000008) != 0) {
                    defDur = (int) readU32(q);
                    q += 4;
                }
                if ((flags & 0x000010) != 0) {
                    defSize = (int) readU32(q);
                    q += 4;
                }
                if ((flags & 0x000020) != 0) {
                    q += 4;
                }
                defaultBaseIsMoof = (flags & 0x020000) != 0;
            } else if (type == BOX_TRUN) {
                truns.add(new int[]{p, (int) b[1]});
            }
            p += (int) b[1];
        }

        long mdatDataStart = -1;
        for (int[] t : truns) {
            int p2 = t[0];
            int bsize = t[1];
            int body = p2 + 8;
            int version = buf[body] & 0xFF;
            int flags = ((buf[body + 1] & 0xFF) << 16) | ((buf[body + 2] & 0xFF) << 8)
                    | (buf[body + 3] & 0xFF);
            int q = body + 4;
            long count = readU32(q);
            q += 4;
            long dataOffset = 0;
            if ((flags & 0x000001) != 0) {
                dataOffset = (int) readU32(q);
                q += 4;
            }
            int firstFlags = 0;
            if ((flags & 0x000004) != 0) {
                firstFlags = (int) readU32(q);
                q += 4;
            }
            boolean hasDur = (flags & 0x000100) != 0;
            boolean hasSize = (flags & 0x000200) != 0;
            boolean hasFlags = (flags & 0x000400) != 0;
            boolean hasCto = (flags & 0x000800) != 0;

            // 该 traf 的 mdat 数据起点
            long cur;
            if ((flags & 0x000001) != 0) {
                long base = defaultBaseIsMoof ? moofStartOf(p2) : 0;
                cur = base + dataOffset;
            } else {
                cur = findNextMdat(p2) + 8;
            }
            if (mdatDataStart < 0) {
                mdatDataStart = cur;
            }

            int dur = defDur, sz = defSize;
            for (long i = 0; i < count; i++) {
                if (i == 0 && (flags & 0x000004) != 0) {
                    if ((firstFlags & 0x000100) != 0 && hasDur) {
                        dur = (int) readU32(q);
                        q += 4;
                    }
                    if ((firstFlags & 0x000200) != 0 && hasSize) {
                        sz = (int) readU32(q);
                        q += 4;
                    }
                    if ((firstFlags & 0x000400) != 0 && hasFlags) {
                        q += 4;
                    }
                    if ((firstFlags & 0x000800) != 0 && hasCto) {
                        q += 4;
                    }
                }
                if (hasDur) {
                    dur = (int) readU32(q);
                    q += 4;
                }
                if (hasSize) {
                    sz = (int) readU32(q);
                    q += 4;
                }
                if (hasFlags) {
                    q += 4;
                }
                if (hasCto) {
                    q += 4;
                }
                if (sz <= 0 || cur + sz > buf.length) {
                    return;
                }
                Sample s = new Sample();
                s.data = new byte[sz];
                System.arraycopy(buf, (int) cur, s.data, 0, sz);
                s.duration = dur > 0 ? dur : 1024;
                r.samples.add(s);
                r.totalDuration += s.duration;
                if (sz > r.maxSampleSize) {
                    r.maxSampleSize = sz;
                }
                cur += sz;
                if (q > p2 + bsize) {
                    return;
                }
            }
        }
    }

    /** 找到包含该偏移的 moof 起始位置。 */
    private long moofStartOf(int off) {
        long p = 0;
        long last = 0;
        while (p + 8 <= buf.length) {
            long[] b = boxAt(p);
            if (b == null) {
                break;
            }
            if (p <= off && off < p + b[1]) {
                return p;
            }
            if ((int) b[2] == BOX_MOOF && p <= off) {
                last = p;
            }
            p += b[1];
        }
        return last;
    }

    /** 找 off 之后最近的 mdat 数据起点。 */
    private long findNextMdat(int off) {
        long p = 0;
        while (p + 8 <= buf.length) {
            long[] b = boxAt(p);
            if (b == null) {
                break;
            }
            if ((int) b[2] == BOX_MDAT && p >= off) {
                return p;
            }
            p += b[1];
        }
        return buf.length;
    }

    private int readU32(int p) {
        return ((buf[p] & 0xFF) << 24) | ((buf[p + 1] & 0xFF) << 16)
                | ((buf[p + 2] & 0xFF) << 8) | (buf[p + 3] & 0xFF);
    }

    private int readU16(int p) {
        return ((buf[p] & 0xFF) << 8) | (buf[p + 1] & 0xFF);
    }

    private long readU64(int p) {
        return ((long) readU32(p) << 32) | (readU32(p + 4) & 0xFFFFFFFFL);
    }
}
