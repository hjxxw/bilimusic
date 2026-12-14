package com.local.bilimusic;

import android.content.Context;
import android.util.Log;

import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.io.RandomAccessFile;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 在线播放缓存：先缓存再播放。
 *
 * 为什么不能直接喂 URL 给 MediaPlayer：B 站音频是 m4s（分片 fMP4），
 * MediaPlayer 需要先 Range 拉一遍探测，播放中还要不停 Seek，
 * 所以首播要等好几秒，拖动还会卡。先把整个音频文件镜像到本地，
 * 之后播放、拖动都是本地 IO，秒开。
 *
 * 上限与清理：
 *   总大小不超过 Prefs.cacheMaxMb（默认 300 MB）；
 *   超了就按"最久没被访问"顺序删，删到低于 85% 水位为止。
 *   正在下载中的临时文件不参与清理。
 */
public final class AudioCache {

    private static final String TAG = "AudioCache";
    private static final String DIR = "audiocache";
    private static final String SUF_PART = ".part";
    private static final String SUF_OK = ".bin";

    private AudioCache() {
    }

    public static File dir(Context c) {
        File d = new File(c.getApplicationContext().getCacheDir(), DIR);
        if (!d.exists()) {
            d.mkdirs();
        }
        return d;
    }

    /** 缓存键：bvid + 音频 id 的后半段，避免不同清晰度互相覆盖。 */
    private static String keyOf(String bvid, String url) {
        String tail = "";
        if (url != null) {
            int q = url.indexOf('?');
            String path = q < 0 ? url : url.substring(0, q);
            int slash = path.lastIndexOf('/');
            tail = slash < 0 ? path : path.substring(slash + 1);
        }
        String k = (bvid == null ? "x" : bvid) + "_" + tail;
        // 文件名只留安全字符
        k = k.replaceAll("[^A-Za-z0-9_.-]", "_");
        if (k.length() > 96) {
            k = k.substring(k.length() - 96);
        }
        return k;
    }

    public static File fileFor(Context c, String bvid, String url) {
        return new File(dir(c), keyOf(bvid, url) + SUF_OK);
    }

    /** 已经缓存好了就返回文件，否则 null。 */
    public static File hit(Context c, String bvid, String url) {
        File f = fileFor(c, bvid, url);
        if (f.exists() && f.length() > 0) {
            long expect = expected.get(keyOf(bvid, url)) == null ? -1
                    : expected.get(keyOf(bvid, url));
            if (expect <= 0 || f.length() == expect) {
                f.setLastModified(System.currentTimeMillis());
                // 命中时也顺手检查一下容量：否则缓存一旦超限、又总是命中，
                // trim 永远不触发，目录会一直涨下去。
                trim(c);
                return f;
            }
            // 大小对不上，说明是个残留的半截文件
            f.delete();
        }
        return null;
    }

    /** 记录期望字节数（HTTP Content-Length），用于判断缓存是否完整。 */
    private static final Map<String, Long> expected = new HashMap<String, Long>();

    /** 正在播放的那个文件，trim 不许删它。 */
    private static String pinned = "";

    /** 播放开始时把当前缓存文件钉住，防止清理把它删了导致中途断音。 */
    public static synchronized void pin(File f) {
        pinned = f == null ? "" : f.getAbsolutePath();
    }

    public static synchronized void unpin() {
        pinned = "";
    }

    /**
     * 把远端音频镜像到本地缓存。已存在则直接返回。
     *
     * @param onBytes 进度回调（已下载字节，总字节，-1 表示未知），可为 null
     * @return 本地文件；失败返回 null
     */
    public static File fetch(Context c, String bvid, String url, String referer,
                             String origin, Progress onBytes) {
        File out = fileFor(c, bvid, url);
        if (out.exists() && out.length() > 0) {
            out.setLastModified(System.currentTimeMillis());
            return out;
        }
        File part = new File(out.getAbsolutePath() + SUF_PART);
        HttpURLConnection conn = null;
        FileOutputStream fo = null;
        try {
            conn = (HttpURLConnection) new URL(url).openConnection();
            conn.setConnectTimeout(12000);
            conn.setReadTimeout(20000);
            conn.setRequestProperty("User-Agent", Net.UA);
            if (referer != null) {
                conn.setRequestProperty("Referer", referer);
            }
            if (origin != null) {
                conn.setRequestProperty("Origin", origin);
            }
            conn.setRequestProperty("Accept", "*/*");
            conn.setRequestProperty("Range", "bytes=0-");
            int code = conn.getResponseCode();
            if (code != 200 && code != 206) {
                throw new Exception("HTTP " + code);
            }
            long total = -1;
            String cr = conn.getHeaderField("Content-Range");
            if (cr != null) {
                int slash = cr.lastIndexOf('/');
                if (slash > 0) {
                    try {
                        total = Long.parseLong(cr.substring(slash + 1).trim());
                    } catch (Exception ignored) {
                    }
                }
            }
            if (total <= 0) {
                total = conn.getContentLength();
            }
            if (part.exists() && !part.delete()) {
                // 删不掉就覆盖写
            }
            fo = new FileOutputStream(part);
            InputStream in = conn.getInputStream();
            byte[] buf = new byte[1 << 16];
            long done = 0;
            int n;
            int lastPct = -1;
            while ((n = in.read(buf)) > 0) {
                fo.write(buf, 0, n);
                done += n;
                if (onBytes != null) {
                    int pct = total > 0 ? (int) (done * 100 / total) : -1;
                    if (pct != lastPct) {
                        lastPct = pct;
                        onBytes.onProgress(done, total);
                    }
                }
            }
            in.close();
            fo.flush();
            fo.getFD().sync();
            fo.close();
            fo = null;
            if (total > 0 && done != total) {
                throw new Exception("字节数不符 " + done + "/" + total);
            }
            if (out.exists()) {
                out.delete();
            }
            if (!part.renameTo(out)) {
                throw new Exception("重命名失败");
            }
            if (total > 0) {
                expected.put(keyOf(bvid, url), total);
            }
            out.setLastModified(System.currentTimeMillis());
            Log.i(TAG, "缓存完成 " + out.getName() + " " + out.length() + " B");
            trim(c);
            return out;
        } catch (Throwable t) {
            Log.w(TAG, "缓存失败 " + t);
            try {
                if (fo != null) {
                    fo.close();
                }
            } catch (Exception ignored) {
            }
            part.delete();
            return null;
        } finally {
            if (conn != null) {
                conn.disconnect();
            }
        }
    }

    public interface Progress {
        void onProgress(long done, long total);
    }

    /** 只探长度不下载，用于进度条分母。 */
    public static long sizeOf(String url, String referer, String origin) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(8000);
            c.setRequestMethod("HEAD");
            c.setRequestProperty("User-Agent", Net.UA);
            if (referer != null) {
                c.setRequestProperty("Referer", referer);
            }
            if (origin != null) {
                c.setRequestProperty("Origin", origin);
            }
            long n = c.getContentLength();
            return n > 0 ? n : -1;
        } catch (Throwable t) {
            return -1;
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    // ------------------------------------------------------------ 清理

    public static long totalBytes(Context c) {
        File[] all = dir(c).listFiles();
        if (all == null) {
            return 0;
        }
        long t = 0;
        for (File f : all) {
            if (f != null && f.isFile() && f.getName().endsWith(SUF_OK)) {
                t += f.length();
            }
        }
        return t;
    }

    /**
     * 超过上限就按最久未访问删到 85%。
     * 每次缓存成功后调一次，代价只有一次目录遍历，可以接受。
     */
    public static synchronized void trim(Context c) {
        long max = (long) Prefs.cacheMaxMb(c) * 1024L * 1024L;
        File[] all = dir(c).listFiles();
        if (all == null) {
            return;
        }
        List<File> files = new ArrayList<File>();
        long total = 0;
        String keep = pinned;
        for (File f : all) {
            if (f == null || !f.isFile()) {
                continue;
            }
            // 半截的 .part 是正在下载的，不能删
            if (f.getName().endsWith(SUF_PART)) {
                continue;
            }
            // 正在播的那一个不能删：删了 MediaPlayer 读到一半就断
            if (keep.length() > 0 && keep.equals(f.getAbsolutePath())) {
                continue;
            }
            files.add(f);
            total += f.length();
        }
        if (total <= max) {
            return;
        }
        Collections.sort(files, new Comparator<File>() {
            public int compare(File a, File b) {
                return Long.compare(a.lastModified(), b.lastModified());
            }
        });
        long target = max * 85 / 100;
        int removed = 0;
        for (File f : files) {
            if (total <= target) {
                break;
            }
            long n = f.length();
            if (f.delete()) {
                total -= n;
                removed++;
            }
        }
        Log.i(TAG, "清理缓存 " + removed + " 个文件，剩余 " + (total / 1024 / 1024) + " MB");
    }

    /** 设置里"清空缓存"。 */
    public static long clear(Context c) {
        File[] all = dir(c).listFiles();
        long n = 0;
        if (all != null) {
            for (File f : all) {
                if (f != null && f.isFile()) {
                    long s = f.length();
                    if (f.delete()) {
                        n += s;
                    }
                }
            }
        }
        return n;
    }
}
