package com.local.bilimusic;

import java.io.File;
import java.io.RandomAccessFile;

/**
 * MP3 帧校验器：逐帧解析 MPEG 头，确认是真正的 MP3 而不是改名的 AAC/M4A。
 * 下载完成前必须通过这里，否则判定为失败——这就是修掉"提示下载完成却找不到文件"的核心。
 */
public final class Mp3Verify {

    public static class Info {
        public boolean valid = false;
        public int frames = 0;
        public int sampleRate = 0;
        public int channels = 0;
        public int bitrateKbps = 0;
        public String version = "";
        public String layer = "";
        public long durationMs = 0;
        public long fileBytes = 0;
        public String error = "";

        public String summary() {
            return version + " " + layer + " " + sampleRate + "Hz " + channels + "ch "
                    + bitrateKbps + "kbps " + frames + "帧 " + (durationMs / 1000) + "s "
                    + (fileBytes / 1024) + "KB";
        }
    }

    private static final int[][] BITRATES_V1_L3 = {
            {0, 32, 40, 48, 56, 64, 80, 96, 112, 128, 160, 192, 224, 256, 320, 0}
    };
    private static final int[] SR_V1 = {44100, 48000, 32000, 0};

    private Mp3Verify() {
    }

    public static Info check(File f) {
        Info info = new Info();
        if (f == null || !f.exists()) {
            info.error = "文件不存在";
            return info;
        }
        info.fileBytes = f.length();
        if (info.fileBytes < 4096) {
            info.error = "文件过小";
            return info;
        }
        RandomAccessFile r = null;
        try {
            r = new RandomAccessFile(f, "r");
            long start = 0;
            // 跳过 ID3v2
            byte[] h10 = new byte[10];
            r.seek(0);
            if (r.read(h10) == 10 && h10[0] == 'I' && h10[1] == 'D' && h10[2] == '3') {
                int size = ((h10[6] & 0x7F) << 21) | ((h10[7] & 0x7F) << 14)
                        | ((h10[8] & 0x7F) << 7) | (h10[9] & 0x7F);
                start = 10L + size;
            }
            // 找第一个同步字
            long pos = start;
            long limit = Math.min(f.length(), start + 65536);
            int b0 = -1, b1 = -1;
            long found = -1;
            r.seek(pos);
            while (r.getFilePointer() < limit) {
                int c = r.read();
                if (c < 0) {
                    break;
                }
                if (b0 == 0xFF && (c & 0xE0) == 0xE0) {
                    found = r.getFilePointer() - 2;
                    break;
                }
                b0 = c;
            }
            if (found < 0) {
                info.error = "找不到 MPEG 同步字（不是 MP3）";
                return info;
            }

            long totalSamples = 0;
            int frames = 0;
            long p = found;
            byte[] hdr = new byte[4];
            int firstSr = 0, firstCh = 0, firstBr = 0;
            String ver = "", lay = "";

            while (true) {
                r.seek(p);
                if (r.read(hdr) != 4) {
                    break;
                }
                int h = ((hdr[0] & 0xFF) << 24) | ((hdr[1] & 0xFF) << 16)
                        | ((hdr[2] & 0xFF) << 8) | (hdr[3] & 0xFF);
                if ((h >>> 21) != 0x7FF) {
                    break; // 同步丢失，结束
                }
                int verBits = (h >>> 19) & 0x3;   // 3=MPEG1, 2=MPEG2, 0=MPEG2.5
                int layerBits = (h >>> 17) & 0x3; // 1=LayerIII
                int brIdx = (h >>> 12) & 0xF;
                int srIdx = (h >>> 10) & 0x3;
                int pad = (h >>> 9) & 0x1;
                int chMode = (h >>> 6) & 0x3;

                if (layerBits != 1 || verBits == 1 || brIdx == 0 || brIdx == 15
                        || srIdx == 3) {
                    break;
                }
                int sr = SR_V1[srIdx];
                if (verBits == 2) {
                    sr = sr / 2;
                } else if (verBits == 0) {
                    sr = sr / 4;
                }
                int br = BITRATES_V1_L3[0][brIdx];
                int samples;
                int frameLen;
                if (verBits == 3) {
                    samples = 1152;
                    frameLen = (144 * br * 1000) / sr + pad;
                } else {
                    samples = 576;
                    frameLen = (72 * br * 1000) / sr + pad;
                }
                if (frameLen < 24 || p + frameLen > f.length()) {
                    break;
                }
                if (frames == 0) {
                    firstSr = sr;
                    firstCh = chMode == 3 ? 1 : 2;
                    firstBr = br;
                    ver = verBits == 3 ? "MPEG-1" : (verBits == 2 ? "MPEG-2" : "MPEG-2.5");
                    lay = "Layer III";
                }
                frames++;
                totalSamples += samples;
                p += frameLen;
            }

            info.frames = frames;
            info.sampleRate = firstSr;
            info.channels = firstCh;
            info.bitrateKbps = firstBr;
            info.version = ver;
            info.layer = lay;
            if (firstSr > 0) {
                info.durationMs = totalSamples * 1000L / firstSr;
            }
            // 至少要有一部分有效帧，且帧覆盖率合理
            if (frames < 20) {
                info.error = "有效帧太少(" + frames + ")";
                return info;
            }
            long covered = p - found;
            if (covered < f.length() * 0.5) {
                info.error = "帧覆盖率过低 " + (covered * 100 / f.length()) + "%";
                return info;
            }
            info.valid = true;
            return info;
        } catch (Exception e) {
            info.error = "校验异常 " + e;
            return info;
        } finally {
            try {
                if (r != null) {
                    r.close();
                }
            } catch (Exception ignored) {
            }
        }
    }
}
