package com.local.bilimusic;

import java.io.Closeable;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;

/** 带断点续传、多地址回退、内容校验的下载器。 */
public final class Downloader {

    public interface Progress {
        /** @param pct 0..100，未知时 <0 */
        void onProgress(long done, long total);
    }

    private Downloader() {
    }

    /**
     * 下载到 dst（先写 dst.part）。成功返回字节数。
     * 会依次尝试 primary 与 backups。
     */
    public static long fetch(String primary, List<String> backups, File dst,
                             Progress cb) throws Exception {
        List<String> urls = new ArrayList<String>();
        if (primary != null && primary.length() > 0) {
            urls.add(primary);
        }
        if (backups != null) {
            for (String b : backups) {
                if (b != null && b.length() > 0 && !urls.contains(b)) {
                    urls.add(b);
                }
            }
        }
        if (urls.isEmpty()) {
            throw new Exception("没有可用的下载地址");
        }
        // B 站会给同一个音频多个 CDN 镜像，不同节点速度能差 50 倍。
        // 先并发测一下各自的首字节延迟，挑最快的那个当主源，
        // 避免踩到慢节点后白等十几秒。
        if (urls.size() > 1) {
            String fastest = fastestOf(urls);
            if (fastest != null) {
                urls.remove(fastest);
                urls.add(0, fastest);
            }
        }
        Exception last = null;
        for (int i = 0; i < urls.size(); i++) {
            String u = urls.get(i);
            // 先试并行分段，能显著缩短 CDN 单连接限速带来的等待
            try {
                long got = fetchParallel(u, dst, cb);
                if (got > 0) {
                    return got;
                }
            } catch (Throwable t) {
                android.util.Log.w("Download", "并行下载异常，回退单连接: " + t);
                File p = new File(dst.getAbsolutePath() + ".part");
                if (p.exists()) {
                    p.delete();
                }
            }
            try {
                return fetchOne(u, dst, cb);
            } catch (Exception e) {
                last = e;
                File part = new File(dst.getAbsolutePath() + ".part");
                if (part.exists()) {
                    part.delete();
                }
            }
        }
        throw last == null ? new Exception("下载失败") : last;
    }

    /**
     * 并发探测各镜像的响应延迟（只取 1 字节），返回最快的那个；全部失败返回 null。
     */
    private static String fastestOf(final List<String> urls) {
        final long[] ms = new long[urls.size()];
        final boolean[] ok = new boolean[urls.size()];
        java.util.Arrays.fill(ms, Long.MAX_VALUE);
        Thread[] ts = new Thread[urls.size()];
        for (int i = 0; i < urls.size(); i++) {
            final int idx = i;
            ts[i] = new Thread(new Runnable() {
                public void run() {
                    long t = android.os.SystemClock.elapsedRealtime();
                    HttpURLConnection c = null;
                    try {
                        c = (HttpURLConnection) new URL(urls.get(idx)).openConnection();
                        c.setConnectTimeout(6000);
                        c.setReadTimeout(6000);
                        c.setInstanceFollowRedirects(true);
                        c.setRequestProperty("Accept-Encoding", "identity");
                        c.setRequestProperty("Range", "bytes=0-0");
                        for (Map.Entry<String, String> e : BiliApi.mediaHeaders().entrySet()) {
                            c.setRequestProperty(e.getKey(), e.getValue());
                        }
                        int code = c.getResponseCode();
                        if (code == 200 || code == 206) {
                            InputStream in = c.getInputStream();
                            in.read();
                            in.close();
                            ok[idx] = true;
                            ms[idx] = android.os.SystemClock.elapsedRealtime() - t;
                        }
                    } catch (Throwable ignored) {
                    } finally {
                        if (c != null) {
                            try {
                                c.disconnect();
                            } catch (Exception ignored) {
                            }
                        }
                    }
                }
            }, "probe-" + i);
            ts[i].setDaemon(true);
            ts[i].start();
        }
        for (int i = 0; i < ts.length; i++) {
            try {
                ts[i].join(8000);
            } catch (InterruptedException ignored) {
            }
        }
        int best = -1;
        long bestMs = Long.MAX_VALUE;
        for (int i = 0; i < urls.size(); i++) {
            if (ok[i] && ms[i] < bestMs) {
                bestMs = ms[i];
                best = i;
            }
        }
        if (best < 0) {
            return null;
        }
        android.util.Log.i("Download", "镜像探测: 选第 " + best + " 个，"
                + bestMs + " ms（共 " + urls.size() + " 个源）");
        return urls.get(best);
    }

    /**
     * 并行分段下载：B 站 CDN 支持 Range，单连接常常只有 400KB/s 左右，
     * 拆成 N 段并发能线性提速。失败（不支持 Range / 长度不一致）返回 -1，
     * 由调用方回退到单连接。
     */
    private static long fetchParallel(String url, File dst, Progress cb) throws Exception {
        File part = new File(dst.getAbsolutePath() + ".part");
        if (part.exists() && !part.delete()) {
            return -1;
        }
        long total = probeLength(url);
        if (total <= 0) {
            return -1;
        }
        int cpus = Runtime.getRuntime().availableProcessors();
        int n = Math.max(4, Math.min(16, cpus * 2));
        // 太小就别拆了，握手开销反而更大
        if (total < 768 * 1024) {
            n = 2;
        }
        final long[] from = new long[n];
        final long[] to = new long[n];
        long unit = total / n;
        for (int i = 0; i < n; i++) {
            from[i] = unit * i;
            to[i] = (i == n - 1) ? total - 1 : unit * (i + 1) - 1;
        }
        RandomAccessFile raf = new RandomAccessFile(part, "rw");
        try {
            raf.setLength(total);
        } finally {
            raf.close();
        }

        final String furl = url;
        final Throwable[] errs = new Throwable[n];
        final boolean[] done = new boolean[n];
        final Object lock = new Object();
        final long[] got = new long[n];
        long t0 = android.os.SystemClock.elapsedRealtime();
        for (int i = 0; i < n; i++) {
            final int si = i;
            Thread th = new Thread(new Runnable() {
                public void run() {
                    // 单段失败重试：CDN 偶尔会掐断某个分段，重试比整体回退便宜得多
                    for (int attempt = 0; attempt < 3; attempt++) {
                        try {
                            got[si] = rangeTo(furl, part, from[si], to[si],
                                    si == 0 ? cb : null, got);
                            errs[si] = null;
                            break;
                        } catch (Throwable t) {
                            errs[si] = t;
                        }
                    }
                    synchronized (lock) {
                        done[si] = true;
                        lock.notifyAll();
                    }
                }
            }, "dl-" + i);
            th.setDaemon(true);
            th.start();
        }
        for (int i = 0; i < n; i++) {
            synchronized (lock) {
                while (!done[i]) {
                    lock.wait(200);
                }
            }
            if (errs[i] != null) {
                part.delete();
                android.util.Log.w("Download", "并行下载失败，回退单连接: " + errs[i]);
                return -1;
            }
        }
        long sum = 0;
        for (int i = 0; i < n; i++) {
            sum += got[i];
        }
        if (part.length() != total || sum != total) {
            part.delete();
            return -1;
        }
        android.util.Log.i("Download", "并行下载 " + n + " 段 "
                + total + " B 用时 " + (android.os.SystemClock.elapsedRealtime() - t0) + " ms");
        if (dst.exists() && !dst.delete()) {
            part.delete();
            return -1;
        }
        if (!part.renameTo(dst)) {
            return -1;
        }
        if (!dst.exists() || dst.length() != total) {
            return -1;
        }
        return total;
    }

    /** 用 Range 拉 [from,to] 写进 part 的对应位置，返回写入字节数。 */
    private static long rangeTo(String url, File part, long from, long to,
                                Progress cb, long[] shared) throws Exception {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(15000);
            c.setReadTimeout(30000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("Accept-Encoding", "identity");
            c.setRequestProperty("Range", "bytes=" + from + "-" + to);
            for (Map.Entry<String, String> e : BiliApi.mediaHeaders().entrySet()) {
                c.setRequestProperty(e.getKey(), e.getValue());
            }
            int code = c.getResponseCode();
            if (code != 206 && code != 200) {
                throw new Exception("HTTP " + code);
            }
            if (code == 200 && from > 0) {
                // 服务器忽略了 Range，返回的是整个文件，不能按偏移写
                throw new Exception("服务器不支持 Range");
            }
            InputStream in = c.getInputStream();
            RandomAccessFile raf = new RandomAccessFile(part, "rw");
            long written = 0;
            long want = to - from + 1;
            try {
                raf.seek(from);
                byte[] buf = new byte[65536];
                int n;
                while (written < want && (n = in.read(buf)) > 0) {
                    int use = (int) Math.min(n, want - written);
                    raf.write(buf, 0, use);
                    written += use;
                    if (cb != null) {
                        long done = 0;
                        for (int i = 1; i < shared.length; i++) {
                            done += shared[i];
                        }
                        cb.onProgress(done + written, -1);
                    }
                }
            } finally {
                try {
                    raf.close();
                } catch (Exception ignored) {
                }
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
            return written;
        } finally {
            c.disconnect();
        }
    }

    /** 探测远端长度，失败返回 -1。 */
    private static long probeLength(String url) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(12000);
            c.setReadTimeout(12000);
            c.setInstanceFollowRedirects(true);
            c.setRequestProperty("Accept-Encoding", "identity");
            c.setRequestProperty("Range", "bytes=0-0");
            for (Map.Entry<String, String> e : BiliApi.mediaHeaders().entrySet()) {
                c.setRequestProperty(e.getKey(), e.getValue());
            }
            int code = c.getResponseCode();
            if (code != 206 && code != 200) {
                return -1;
            }
            String cr = c.getHeaderField("Content-Range");
            if (cr != null) {
                int slash = cr.lastIndexOf('/');
                if (slash > 0) {
                    try {
                        long v = Long.parseLong(cr.substring(slash + 1).trim());
                        if (v > 0) {
                            return v;
                        }
                    } catch (Exception ignored) {
                    }
                }
            }
            long len = c.getContentLengthLong();
            return code == 200 && len > 0 ? len : -1;
        } catch (Throwable t) {
            return -1;
        } finally {
            if (c != null) {
                try {
                    c.disconnect();
                } catch (Exception ignored) {
                }
            }
        }
    }

    private static long fetchOne(String url, File dst, Progress cb) throws Exception {
        File part = new File(dst.getAbsolutePath() + ".part");        if (part.exists()) {
            part.delete();
        }
        long have = 0;
        long total = -1;
        int attempts = 0;
        Exception lastErr = null;

        while (attempts < 4) {
            attempts++;
            HttpURLConnection c = null;
            try {
                c = (HttpURLConnection) new URL(url).openConnection();
                c.setConnectTimeout(15000);
                c.setReadTimeout(30000);
                c.setInstanceFollowRedirects(true);
                c.setRequestProperty("Accept-Encoding", "identity");
                for (Map.Entry<String, String> e : BiliApi.mediaHeaders().entrySet()) {
                    c.setRequestProperty(e.getKey(), e.getValue());
                }
                if (have > 0) {
                    c.setRequestProperty("Range", "bytes=" + have + "-");
                }                int code = c.getResponseCode();
                if (code == 416) {
                    // 已经下完
                    if (total > 0 && have == total) {
                        break;
                    }
                    have = 0;
                    part.delete();
                    continue;
                }
                if (code != 200 && code != 206) {
                    throw new Exception("HTTP " + code);
                }
                if (code == 200) {
                    // 服务器不支持续传，从头来
                    have = 0;
                    if (part.exists() && !part.delete()) {
                        throw new Exception("无法清理临时文件");
                    }
                }
                long len = c.getContentLengthLong();
                String cr = c.getHeaderField("Content-Range");
                if (cr != null) {
                    int slash = cr.lastIndexOf('/');
                    if (slash > 0) {
                        try {
                            total = Long.parseLong(cr.substring(slash + 1).trim());
                        } catch (Exception ignored) {
                        }
                    }
                } else if (len > 0) {
                    total = have + len;
                }
                String ct = c.getContentType() == null ? "" : c.getContentType().toLowerCase();
                if (ct.contains("text/html") || ct.contains("application/json")) {
                    throw new Exception("服务器返回的不是音频数据");
                }

                InputStream in = c.getInputStream();
                FileOutputStream fo = new FileOutputStream(part, have > 0);
                try {
                    byte[] buf = new byte[65536];
                    int n;
                    long lastReport = 0;
                    while ((n = in.read(buf)) > 0) {
                        fo.write(buf, 0, n);
                        have += n;
                        if (cb != null && (have - lastReport > 262144 || have == total)) {
                            lastReport = have;
                            cb.onProgress(have, total);
                        }
                    }
                    fo.flush();
                    fo.getFD().sync();
                } finally {
                    try {
                        fo.close();
                    } catch (Exception ignored) {
                    }
                    try {
                        in.close();
                    } catch (Exception ignored) {
                    }
                }
                c.disconnect();
                c = null;

                if (total > 0 && have < total) {
                    lastErr = new Exception("下载不完整 " + have + "/" + total);
                    continue; // 续传
                }
                if (have < 1024) {
                    throw new Exception("文件过小 " + have + " 字节");
                }
                if (part.length() != have) {
                    throw new Exception("写入字节数不一致");
                }
                if (dst.exists() && !dst.delete()) {
                    throw new Exception("无法覆盖目标文件");
                }
                if (!part.renameTo(dst)) {
                    throw new Exception("无法重命名临时文件");
                }
                if (!dst.exists() || dst.length() != have) {
                    throw new Exception("落盘校验失败");
                }
                return have;
            } catch (Exception e) {
                lastErr = e;
                try {
                    if (c != null) {
                        c.disconnect();
                    }
                } catch (Exception ignored) {
                }
                if (have > 0 && part.exists()) {
                    // 保留已下部分，下一轮续传
                    continue;
                }
            }
        }
        throw lastErr == null ? new Exception("下载失败") : lastErr;
    }

    /** 取一张图片，失败返回 null。 */
    public static byte[] fetchImage(String url, int maxBytes) {
        if (url == null || url.length() == 0) {
            return null;
        }
        try {
            HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(10000);
            c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent", Net.UA);
            c.setRequestProperty("Referer", "https://www.bilibili.com/");
            if (c.getResponseCode() != 200) {
                return null;
            }
            InputStream in = c.getInputStream();
            byte[] b = Net.readAll(in);
            in.close();
            c.disconnect();
            if (b.length > maxBytes) {
                return null;
            }
            return b.length > 0 ? b : null;
        } catch (Throwable t) {
            return null;
        }
    }

    public static void writeFile(File f, byte[] data) throws Exception {
        RandomAccessFile r = new RandomAccessFile(f, "rw");
        try {
            r.setLength(0);
            r.write(data);
        } finally {
            r.close();
        }
    }
}
