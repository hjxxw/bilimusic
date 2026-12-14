package com.local.bilimusic;

import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;
import java.nio.ByteBuffer;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.TimeUnit;

/**
 * 音频转 MP3 主流程：
 *   B 站 m4s(AAC/MP4) --MediaCodec--> PCM 16bit --> LAME --> 标准 MP3
 *
 * 解码跑在独立线程，编码跑在调用线程，两者流水线重叠：
 * 硬件解码和纯 Java LAME 互不等待，整体快一大截。
 */
public final class AudioConverter {

    public interface Progress {
        /** @param permille 0..1000 */
        void onProgress(int permille, String stage);
    }

    public static class Result {
        public boolean ok = false;
        public String error = "";
        public File file;
        public Mp3Verify.Info mp3;
        public int srcSampleRate;
        public int srcChannels;
        public String decoderUsed = "";
        public long elapsedMs = 0;
    }

    private AudioConverter() {
    }

    // ---------------------------------------------------------------- 流水线

    /** 解码线程 -> 编码线程的定长管道，满了就等，不会吃光内存。 */
    static final class PcmPipe {
        static final byte[] EOS = new byte[0];
        final ArrayBlockingQueue<byte[]> q = new ArrayBlockingQueue<byte[]>(8);
        volatile boolean abort = false;
        volatile Throwable error = null;

        boolean push(byte[] chunk) {
            while (!abort) {
                try {
                    if (q.offer(chunk, 200, TimeUnit.MILLISECONDS)) {
                        return true;
                    }
                } catch (InterruptedException ie) {
                    Thread.currentThread().interrupt();
                    return false;
                }
            }
            return false;
        }

        byte[] take() throws InterruptedException {
            return q.poll(200, TimeUnit.MILLISECONDS);
        }
    }

    public static Result convert(File src, File dst, Mp3Encoder.Id3v2Tag tag, int bitrate,
                                 Progress cb) {
        Result res = new Result();
        long t0 = System.currentTimeMillis();
        File tmp = new File(dst.getAbsolutePath() + ".tmp");
        FileOutputStream fos = null;
        Mp3Encoder enc = new Mp3Encoder();
        try {
            if (!src.exists() || src.length() < 1024) {
                res.error = "源文件无效";
                return res;
            }
            MediaFormat fmt = null;
            MediaExtractor ex = null;
            try {
                ex = new MediaExtractor();
                ex.setDataSource(src.getAbsolutePath());
                int idx = -1;
                for (int i = 0; i < ex.getTrackCount(); i++) {
                    MediaFormat f = ex.getTrackFormat(i);
                    String mime = f.getString(MediaFormat.KEY_MIME);
                    if (mime != null && mime.startsWith("audio/")) {
                        idx = i;
                        fmt = f;
                        break;
                    }
                }
                if (idx < 0) {
                    throw new Exception("没有音频轨道");
                }
                ex.selectTrack(idx);
            } catch (Throwable t) {
                if (ex != null) {
                    try {
                        ex.release();
                    } catch (Throwable ignored) {
                    }
                }
                ex = null;
                fmt = null;
            }

            if (tmp.exists()) {
                tmp.delete();
            }
            fos = new FileOutputStream(tmp);

            long pcmBytes;
            if (fmt != null) {
                try {
                    ex.release();
                } catch (Throwable ignored) {
                }
                ex = null;
                pcmBytes = -1;
                if (Runtime.getRuntime().availableProcessors() > 1) {
                    try {
                        pcmBytes = decodeMulti(src, fmt, enc, fos, tag, bitrate, res, cb);
                    } catch (Throwable t) {
                        android.util.Log.w("Convert", "并行解码失败，回退单线程: " + t);
                        try {
                            fos.close();
                        } catch (Throwable ignored) {
                        }
                        if (tmp.exists()) {
                            tmp.delete();
                        }
                        fos = new FileOutputStream(tmp);
                        enc = new Mp3Encoder();
                        pcmBytes = -1;
                    }
                }
                if (pcmBytes <= 0) {
                    res.decoderUsed = "MediaCodec";
                    MediaExtractor ex2 = openAudioExtractor(src);
                    try {
                        pcmBytes = decodeWithCodec(ex2, fmt, enc, fos, tag, bitrate, res, cb);
                    } finally {
                        try {
                            ex2.release();
                        } catch (Throwable ignored) {
                        }
                    }
                }
            } else {
                // 回退：纯 Java 解析 fMP4 后仍走 MediaCodec 解码
                res.decoderUsed = "fMP4+MediaCodec";
                pcmBytes = decodeViaFmp4(src, enc, fos, tag, bitrate, res, cb);
            }

            if (pcmBytes <= 0) {
                throw new Exception("解码没有得到音频数据");
            }
            if (cb != null) {
                cb.onProgress(950, "写入 MP3 尾部");
            }
            enc.finish();
            fos.flush();
            fos.getFD().sync();
            fos.close();
            fos = null;

            // 校验：必须是真正的 MP3
            Mp3Verify.Info info = Mp3Verify.check(tmp);
            res.mp3 = info;
            if (!info.valid) {
                throw new Exception("生成的文件不是有效 MP3：" + info.error);
            }
            if (dst.exists() && !dst.delete()) {
                throw new Exception("无法覆盖旧文件");
            }
            if (!tmp.renameTo(dst)) {
                throw new Exception("无法写入目标文件");
            }
            if (!dst.exists() || dst.length() != info.fileBytes) {
                throw new Exception("落盘校验失败");
            }
            res.ok = true;
            res.file = dst;
            res.elapsedMs = System.currentTimeMillis() - t0;
            if (cb != null) {
                cb.onProgress(1000, "完成");
            }
            return res;
        } catch (Throwable t) {
            res.ok = false;
            res.error = t.getMessage() == null ? t.toString() : t.getMessage();
            res.elapsedMs = System.currentTimeMillis() - t0;
            enc.abort();
            try {
                if (fos != null) {
                    fos.close();
                }
            } catch (Exception ignored) {
            }
            if (tmp.exists()) {
                tmp.delete();
            }
            return res;
        }
    }

    /** 把管道里的 PCM 依次喂给 LAME，返回写入的总字节数。 */
    private static long drain(PcmPipe pipe, Mp3Encoder enc) throws Exception {
        long total = 0;
        boolean done = false;
        long tEnc = 0, tWait = 0;
        while (!done) {
            long a = android.os.SystemClock.elapsedRealtime();
            byte[] c = pipe.take();
            tWait += android.os.SystemClock.elapsedRealtime() - a;
            if (c == null) {
                if (pipe.error != null) {
                    break;
                }
                continue;
            }
            if (c == PcmPipe.EOS) {
                done = true;
                break;
            }
            long b = android.os.SystemClock.elapsedRealtime();
            enc.write(c, 0, c.length);
            tEnc += android.os.SystemClock.elapsedRealtime() - b;
            total += c.length;
        }
        android.util.Log.i("Convert", "编码线程: LAME 计算 " + tEnc + " ms，等解码数据 "
                + tWait + " ms，PCM " + total + " B");
        if (pipe.error != null) {
            pipe.abort = true;
            Throwable t = pipe.error;
            throw new Exception(t.getMessage() == null ? t.toString() : t.getMessage());
        }
        return total;
    }

    @SuppressWarnings("unused")
    private static void startWorker(final PcmPipe pipe, final Runnable body) {
        Thread th = new Thread(new Runnable() {
            public void run() {
                try {
                    body.run();
                } catch (Throwable t) {
                    pipe.error = t;
                } finally {
                    pipe.push(PcmPipe.EOS);
                }
            }
        }, "pcm-decoder");
        th.setDaemon(true);
        th.start();
    }

    // ---------------------------------------------------------------- 解码

    private static MediaExtractor openAudioExtractor(File src) throws Exception {
        MediaExtractor ex = new MediaExtractor();
        ex.setDataSource(src.getAbsolutePath());
        int idx = -1;
        for (int i = 0; i < ex.getTrackCount(); i++) {
            String mime = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
            if (mime != null && mime.startsWith("audio/")) {
                idx = i;
                break;
            }
        }
        if (idx < 0) {
            ex.release();
            throw new Exception("没有音频轨道");
        }
        ex.selectTrack(idx);
        return ex;
    }

    /**
     * 按时间段切分，多线程并行解码，同时主线程按顺序喂给 LAME 编码。
     * 单线程时 AAC 软解码约占 33 s，这里用多核把它压下来。
     */
    private static long decodeMulti(final File src, final MediaFormat fmt, Mp3Encoder enc,
                                    OutputStream out, Mp3Encoder.Id3v2Tag tag, int bitrate,
                                    Result res, final Progress cb) throws Exception {
        final String mime = fmt.getString(MediaFormat.KEY_MIME);
        final int srcSr = fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                ? fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
        final int srcCh = fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                ? fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
        final long durUs = fmt.containsKey(MediaFormat.KEY_DURATION)
                ? fmt.getLong(MediaFormat.KEY_DURATION) : 0;
        if (durUs <= 0) {
            throw new Exception("时长未知，无法并行解码");
        }
        long estPcm = durUs / 1000L * srcSr / 1000L * srcCh * 2;
        if (estPcm > 64L * 1024 * 1024) {
            throw new Exception("文件过长，改用单线程解码");
        }

        int cpus = Runtime.getRuntime().availableProcessors();
        // 实测（6 核模拟器，269 s 音频 / 51.7 MB PCM）：段数等于核数时最优，
        // 少了单段变长、多了线程互相抢占并触发降频。
        final int workers = Math.max(2, Math.min(8, cpus));
        // 块数取 2 倍核数：等分核数块时所有块几乎同时解完，4 s 的编码会整段
        // 堆在尾巴上（实测 12.2 s 解码 + 4.3 s 编码 = 15.6 s）。块数翻倍后
        // 先解完的块立刻进编码器，编码与后半个解码过程重叠。
        final int m = workers * 2;

        enc.open(out, srcSr, srcCh, bitrate, tag);
        res.srcSampleRate = enc.getSampleRate();
        res.srcChannels = enc.getChannels();
        res.decoderUsed = "MediaCodec x" + workers;

        final byte[][] segs = new byte[m][];
        final Throwable[] errs = new Throwable[m];
        final boolean[] ready = new boolean[m];
        final Object lock = new Object();
        final long[] segFrom = new long[m];
        final long[] segTo = new long[m];
        for (int i = 0; i < m; i++) {
            segFrom[i] = durUs / m * i;
            segTo[i] = (i == m - 1) ? Long.MAX_VALUE : durUs / m * (i + 1);
        }

        final java.util.concurrent.atomic.AtomicInteger nextChunk =
                new java.util.concurrent.atomic.AtomicInteger(0);
        long t0 = android.os.SystemClock.elapsedRealtime();
        for (int w = 0; w < workers; w++) {
            Thread th = new Thread(new Runnable() {
                public void run() {
                    while (true) {
                        int si = nextChunk.getAndIncrement();
                        if (si >= m) {
                            return;
                        }
                        long s0 = android.os.SystemClock.elapsedRealtime();
                        int len = 0;
                        try {
                            byte[] b = decodeSegment(src, mime, srcSr, srcCh,
                                    segFrom[si], segTo[si]);
                            segs[si] = b;
                            len = b == null ? 0 : b.length;
                        } catch (Throwable t) {
                            errs[si] = t;
                        } finally {
                            if (len > 0) {
                                android.util.Log.i("Convert", "块 " + si + " 解码 "
                                        + (android.os.SystemClock.elapsedRealtime() - s0)
                                        + " ms, " + len + " B");
                            }
                            synchronized (lock) {
                                ready[si] = true;
                                lock.notifyAll();
                            }
                        }
                    }
                }
            }, "pcm-dec-" + w);
            th.setDaemon(true);
            th.start();
        }

        final long totalSamples = Math.max(1L, durUs * srcSr / 1000000L);
        final long[] totalRef = new long[1];
        final long[] doneRef = new long[1];
        final long[] encMsRef = new long[1];
        final long[] encStartRef = new long[1];
        final Throwable[] encErr = new Throwable[1];

        // 编码放到独立线程：LAME 天然单线程，让它和剩下的块解码重叠，
        // 总转码时间就从「解码 + 编码」逼近「max(解码, 编码)」。
        Thread encThread = new Thread(new Runnable() {
            public void run() {
                int lastPct = -1;
                long firstEnc = -1;
                try {
                    for (int i = 0; i < m; i++) {
                        synchronized (lock) {
                            while (!ready[i]) {
                                try {
                                    lock.wait(200);
                                } catch (InterruptedException ignored) {
                                }
                            }
                        }
                        if (errs[i] != null) {
                            throw new Exception("并行解码失败: " + errs[i]);
                        }
                        byte[] buf = segs[i];
                        segs[i] = null;
                        if (buf == null || buf.length == 0) {
                            continue;
                        }
                        long te = android.os.SystemClock.elapsedRealtime();
                        if (firstEnc < 0) {
                            firstEnc = te;
                        }
                        enc.write(buf, 0, buf.length);
                        encMsRef[0] += android.os.SystemClock.elapsedRealtime() - te;
                        totalRef[0] += buf.length;
                        doneRef[0] += buf.length / (2L * srcCh);
                        if (cb != null) {
                            int pct = (int) (doneRef[0] * 900 / totalSamples);
                            if (pct != lastPct) {
                                lastPct = pct;
                                cb.onProgress(Math.max(0, Math.min(900, pct)), "转码中");
                            }
                        }
                    }
                } catch (Throwable t) {
                    encErr[0] = t;
                    synchronized (lock) {
                        lock.notifyAll();
                    }
                }
                encStartRef[0] = firstEnc;
            }
        }, "mp3-enc");
        encThread.setDaemon(true);
        encThread.start();

        // 等编码线程把块按序消费完（它会顺带等解码线程）
        while (true) {
            try {
                encThread.join();
                break;
            } catch (InterruptedException ignored) {
            }
        }
        if (encErr[0] != null) {
            throw new Exception("转码失败: " + encErr[0]);
        }
        long total = totalRef[0];
        long encMs = encMsRef[0];
        long encStart = encStartRef[0];
        android.util.Log.i("Convert", "并行解码: " + workers + " worker / " + m
                + " 块，总耗时 "
                + (android.os.SystemClock.elapsedRealtime() - t0) + " ms，PCM " + total + " B"
                + "，编码 " + encMs + " ms"
                + (encStart > 0 ? "（起于 " + (encStart - t0) + " ms）" : "")
                + "，编码器 " + (enc.isNative() ? "native-LAME" : "java-jump3r"));
        return total;
    }

    /** 解码 [fromUs, toUs) 区间的 PCM，16 位小端交织。按精确采样点裁剪，不留缝隙。 */
    private static byte[] decodeSegment(File src, String mime, int sr, int ch,
                                        long fromUs, long toUs) throws Exception {
        long tOpen = android.os.SystemClock.elapsedRealtime();
        MediaExtractor ex = openAudioExtractor(src);
        tOpen = android.os.SystemClock.elapsedRealtime() - tOpen;
        MediaCodec codec = null;
        long tSeek = 0, tStop = 0, tArr = 0;
        // 目标采样区间（以采样点计），用于精确裁剪，避免段间缝隙/重叠
        final long startSample = fromUs * sr / 1000000L;
        final long endSample = (toUs == Long.MAX_VALUE)
                ? Long.MAX_VALUE : toUs * sr / 1000000L;
        try {
            if (fromUs > 0) {
                // 多退 0.5 s 再 seek：AAC 解码器开头会丢 priming 采样，
                // 若正好从段起点开始解，那几个采样就补不回来，段间会出现缝隙。
                long back = fromUs - 500000L;
                long ts0 = android.os.SystemClock.elapsedRealtime();
                ex.seekTo(back < 0 ? 0 : back, MediaExtractor.SEEK_TO_PREVIOUS_SYNC);
                tSeek = android.os.SystemClock.elapsedRealtime() - ts0;
            }
            MediaFormat fmt = ex.getTrackFormat(0);
            for (int i = 0; i < ex.getTrackCount(); i++) {
                String m = ex.getTrackFormat(i).getString(MediaFormat.KEY_MIME);
                if (m != null && m.startsWith("audio/")) {
                    fmt = ex.getTrackFormat(i);
                    break;
                }
            }
            long tc0 = android.os.SystemClock.elapsedRealtime();
            codec = MediaCodec.createDecoderByType(mime);
            codec.configure(fmt, null, null, 0);
            codec.start();
            long tCfg = android.os.SystemClock.elapsedRealtime() - tc0;

            int cap = (int) Math.max(4096, Math.min(24L * 1024 * 1024,
                    (endSample == Long.MAX_VALUE ? 4L * 1024 * 1024
                            : (endSample - startSample) * 2L * ch) + 262144));
            java.io.ByteArrayOutputStream bos = new java.io.ByteArrayOutputStream(cap);            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            boolean inEos = false, outEos = false;
            int guard = 0;
            long tDeq = 0, tRead = 0, tCopy = 0, tFeed = 0;
            int frames = 0, spins = 0;
            byte[] scratch = new byte[64 * 1024];
            final int frameBytes = 2 * ch;
            while (!outEos) {
                boolean did = false;
                // 先把输入缓冲喂满
                long tFeed0 = android.os.SystemClock.elapsedRealtime();
                if (!inEos) {
                    int inIdx = codec.dequeueInputBuffer(0);
                    while (inIdx >= 0) {
                        ByteBuffer ib = codec.getInputBuffer(inIdx);
                        long tr = android.os.SystemClock.elapsedRealtime();
                        int sz = ex.readSampleData(ib, 0);
                        tRead += android.os.SystemClock.elapsedRealtime() - tr;
                        frames++;
                        if (sz < 0) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inEos = true;
                            break;
                        }
                        long pts = ex.getSampleTime();
                        // 只要本帧起点已到达该段起点之后，就停止喂数据
                        if (pts >= toUs) {
                            codec.queueInputBuffer(inIdx, 0, 0, 0,
                                    MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inEos = true;
                            break;
                        }
                        codec.queueInputBuffer(inIdx, 0, sz, pts, 0);
                        ex.advance();
                        did = true;
                        inIdx = codec.dequeueInputBuffer(0);
                    }
                }
                tFeed += android.os.SystemClock.elapsedRealtime() - tFeed0;
                // 取输出。注意：这里如果给 4 微秒，实际就是忙等自旋，
                // 4 个线程会把 4 个 vCPU 全占满，反而饿死解码器本身。
                // 给 8 ms 让线程真正睡下去，解码器才有 CPU 干活。
                int waitUs = did ? 2000 : 8000;
                for (;;) {
                    long tq = android.os.SystemClock.elapsedRealtime();
                    int outIdx = codec.dequeueOutputBuffer(info, waitUs);
                    tDeq += android.os.SystemClock.elapsedRealtime() - tq;
                    if (outIdx < 0) {
                        spins++;
                        break;
                    }
                    did = true;
                    waitUs = 0;
                    if (info.size > 0) {
                        int nSamp = info.size / frameBytes;
                        long first = info.presentationTimeUs * sr / 1000000L;
                        long a = Math.max(first, startSample);
                        long b = Math.min(first + nSamp, endSample);
                        if (b > a) {
                            int skip = (int) (a - first) * frameBytes;
                            int take = (int) (b - a) * frameBytes;
                            ByteBuffer ob = codec.getOutputBuffer(outIdx);
                            ob.position(info.offset + skip);
                            ob.limit(info.offset + skip + take);
                            // 复用一块暂存区：每个输出缓冲都 new byte[] 会在
                            // 解码循环里制造上万个短命数组，GC 压力直接吃掉吞吐。
                            if (scratch.length < take) {
                                scratch = new byte[Math.max(take, scratch.length * 2)];
                            }
                            long tc = android.os.SystemClock.elapsedRealtime();
                            ob.get(scratch, 0, take);
                            bos.write(scratch, 0, take);
                            tCopy += android.os.SystemClock.elapsedRealtime() - tc;
                        }
                    }
                    codec.releaseOutputBuffer(outIdx, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                        outEos = true;
                        break;
                    }
                }
                if (++guard > 4000000) {
                    throw new RuntimeException("解码超时");
                }
            }
            long ta0 = android.os.SystemClock.elapsedRealtime();
            byte[] out = bos.toByteArray();
            tArr = android.os.SystemClock.elapsedRealtime() - ta0;
            android.util.Log.i("Convert", "解码细节: " + bos.size() + " B, 帧 " + frames
                    + ", 空转 " + spins + ", 喂 " + tFeed + " ms, deq " + tDeq + " ms, copy "
                    + tCopy + " ms");
            return out;
        } finally {
            if (codec != null) {
                try {
                    codec.stop();
                } catch (Throwable ignored) {
                }
                try {
                    codec.release();
                } catch (Throwable ignored) {
                }
            }
            try {
                ex.release();
            } catch (Throwable ignored) {
            }
        }
    }

    private static long decodeWithCodec(MediaExtractor ex, MediaFormat fmt, Mp3Encoder enc,
                                        OutputStream out, Mp3Encoder.Id3v2Tag tag, int bitrate,
                                        Result res, Progress cb) throws Exception {
        String mime = fmt.getString(MediaFormat.KEY_MIME);
        int srcSr = fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE)
                ? fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
        int srcCh = fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT)
                ? fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
        long durUs = fmt.containsKey(MediaFormat.KEY_DURATION)
                ? fmt.getLong(MediaFormat.KEY_DURATION) : 0;

        MediaCodec codec = MediaCodec.createDecoderByType(mime);
        codec.configure(fmt, null, null, 0);
        codec.start();

        enc.open(out, srcSr, srcCh, bitrate, tag);
        res.srcSampleRate = enc.getSampleRate();
        res.srcChannels = enc.getChannels();

        final PcmPipe pipe = new PcmPipe();
        final MediaExtractor fex = ex;
        final MediaCodec fcodec = codec;
        final long fdur = durUs;
        final Progress fcb = cb;

        startWorker(pipe, new Runnable() {
            public void run() {
                long tDec0 = android.os.SystemClock.elapsedRealtime();
                long tDecPush = 0;
                long tDecBlock = 0;
                long tRead = 0, tQIn = 0, tDeq = 0, tCopy = 0, tRel = 0;
                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                boolean inEos = false, outEos = false;
                long lastPct = -1;
                int guard = 0;
                while (!outEos && !pipe.abort) {
                    boolean did = false;
                    // 1) 尽可能多地把输入喂满，非阻塞
                    if (!inEos) {
                        int inIdx = fcodec.dequeueInputBuffer(0);
                        while (inIdx >= 0) {
                            ByteBuffer ib = fcodec.getInputBuffer(inIdx);
                            long a1 = android.os.SystemClock.elapsedRealtime();
                            int sz = fex.readSampleData(ib, 0);
                            tRead += android.os.SystemClock.elapsedRealtime() - a1;
                            if (sz < 0) {
                                fcodec.queueInputBuffer(inIdx, 0, 0, 0,
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                inEos = true;
                                break;
                            }
                            long pts = fex.getSampleTime();
                            long a2 = android.os.SystemClock.elapsedRealtime();
                            fcodec.queueInputBuffer(inIdx, 0, sz, pts, 0);
                            tQIn += android.os.SystemClock.elapsedRealtime() - a2;
                            fex.advance();
                            did = true;
                            inIdx = fcodec.dequeueInputBuffer(0);
                        }
                    }
                    // 2) 把已解码的输出全部取走；无进展时才阻塞等一次，避免空转
                    for (;;) {
                        long tb = android.os.SystemClock.elapsedRealtime();
                        int outIdx = fcodec.dequeueOutputBuffer(info, did ? 0 : 4);
                        long td = android.os.SystemClock.elapsedRealtime() - tb;
                        tDeq += td;
                        if (!did) {
                            tDecBlock += td;
                        }
                        if (outIdx < 0) {
                            break;
                        }
                        did = true;
                        if (info.size > 0) {
                            ByteBuffer ob = fcodec.getOutputBuffer(outIdx);
                            ob.position(info.offset);
                            ob.limit(info.offset + info.size);
                            byte[] chunk = new byte[info.size];
                            long a3 = android.os.SystemClock.elapsedRealtime();
                            ob.get(chunk, 0, info.size);
                            tCopy += android.os.SystemClock.elapsedRealtime() - a3;
                            long pw = android.os.SystemClock.elapsedRealtime();
                            if (!pipe.push(chunk)) {
                                fcodec.releaseOutputBuffer(outIdx, false);
                                return;
                            }
                            tDecPush += android.os.SystemClock.elapsedRealtime() - pw;
                            if (fcb != null && fdur > 0) {
                                int pct = (int) (info.presentationTimeUs * 900 / fdur);
                                if (pct != lastPct) {
                                    lastPct = pct;
                                    fcb.onProgress(Math.max(0, Math.min(900, pct)), "转码中");
                                }
                            }
                        }
                        long a4 = android.os.SystemClock.elapsedRealtime();
                        fcodec.releaseOutputBuffer(outIdx, false);
                        tRel += android.os.SystemClock.elapsedRealtime() - a4;
                        if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outEos = true;
                            break;
                        }
                    }
                    if (++guard > 8000000) {
                        throw new RuntimeException("解码超时");
                    }
                }
                android.util.Log.i("Convert", "解码线程: 总计 "
                        + (android.os.SystemClock.elapsedRealtime() - tDec0)
                        + " ms | read=" + tRead + " queueIn=" + tQIn + " dequeue=" + tDeq
                        + " copy=" + tCopy + " release=" + tRel
                        + " 推送阻塞=" + tDecPush + " 空等=" + tDecBlock);
            }
        });

        long totalPcm;
        try {
            totalPcm = drain(pipe, enc);
        } catch (Exception e) {
            pipe.abort = true;
            throw e;
        }
        codec.stop();
        codec.release();
        return totalPcm;
    }

    private static long decodeViaFmp4(File src, Mp3Encoder enc, OutputStream out,
                                      Mp3Encoder.Id3v2Tag tag, int bitrate,
                                      Result res, Progress cb) throws Exception {
        Fmp4Demuxer.Result d = Fmp4Demuxer.demux(src);
        if (!d.ok) {
            throw new Exception("解析 m4s 失败：" + d.error);
        }

        MediaFormat fmt = MediaFormat.createAudioFormat("audio/mp4a-latm",
                d.sampleRate, d.channels);
        if (d.csd != null && d.csd.length > 0) {
            fmt.setByteBuffer("csd-0", ByteBuffer.wrap(d.csd));
        }
        fmt.setInteger(MediaFormat.KEY_MAX_INPUT_SIZE, d.maxSampleSize + 1024);
        final long durUs = d.totalDuration * 1000000L / Math.max(1, d.sampleRate);

        MediaCodec codec = MediaCodec.createDecoderByType("audio/mp4a-latm");
        codec.configure(fmt, null, null, 0);
        codec.start();
        enc.open(out, d.sampleRate, d.channels, bitrate, tag);
        res.srcSampleRate = enc.getSampleRate();
        res.srcChannels = enc.getChannels();

        final PcmPipe pipe = new PcmPipe();
        final MediaCodec fcodec = codec;
        final Fmp4Demuxer.Result fd = d;
        final Progress fcb = cb;

        startWorker(pipe, new Runnable() {
            public void run() {
                MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
                boolean inEos = false, outEos = false;
                long ptsUs = 0;
                long lastPct = -1;
                int n = fd.samples.size();
                int idx = 0;
                int guard = 0;
                while (!outEos && !pipe.abort) {
                    if (!inEos) {
                        int inIdx = fcodec.dequeueInputBuffer(10000);
                        if (inIdx >= 0) {
                            ByteBuffer ib = fcodec.getInputBuffer(inIdx);
                            ib.clear();
                            if (idx < n) {
                                Fmp4Demuxer.Sample s = fd.samples.get(idx);
                                ib.put(s.data);
                                fcodec.queueInputBuffer(inIdx, 0, s.data.length, ptsUs, 0);
                                ptsUs += s.duration * 1000000L / Math.max(1, fd.sampleRate);
                                idx++;
                            } else {
                                fcodec.queueInputBuffer(inIdx, 0, 0, ptsUs,
                                        MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                                inEos = true;
                            }
                        }
                    }
                    int outIdx = fcodec.dequeueOutputBuffer(info, 10000);
                    if (outIdx >= 0) {
                        if (info.size > 0) {
                            ByteBuffer ob = fcodec.getOutputBuffer(outIdx);
                            ob.position(info.offset);
                            ob.limit(info.offset + info.size);
                            byte[] chunk = new byte[info.size];
                            ob.get(chunk, 0, info.size);
                            if (!pipe.push(chunk)) {
                                fcodec.releaseOutputBuffer(outIdx, false);
                                return;
                            }
                            if (fcb != null && durUs > 0) {
                                int pct = (int) (info.presentationTimeUs * 900 / durUs);
                                if (pct != lastPct) {
                                    lastPct = pct;
                                    fcb.onProgress(Math.max(0, Math.min(900, pct)), "转码中");
                                }
                            }
                        }
                        fcodec.releaseOutputBuffer(outIdx, false);
                        if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) {
                            outEos = true;
                        }
                    }
                    if (++guard > 4000000) {
                        throw new RuntimeException("解码超时");
                    }
                }
            }
        });

        long totalPcm;
        try {
            totalPcm = drain(pipe, enc);
        } catch (Exception e) {
            pipe.abort = true;
            throw e;
        }
        codec.stop();
        codec.release();
        return totalPcm;
    }
}
