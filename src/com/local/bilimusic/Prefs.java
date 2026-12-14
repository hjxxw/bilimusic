package com.local.bilimusic;

import android.content.Context;

import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;

/**
 * 用户偏好：下载目录、在线缓存上限、播放模式。
 *
 * 这里刻意不用 SharedPreferences：本机（Android 14 模拟器 + 部分国产 ROM）
 * 上 shared_prefs 目录一直是空的，commit() 返回 true 却从不落盘，
 * 于是"单曲循环"重启就丢。改成和 favorites.json 一样的私有 JSON 文件，
 * 写法和其它 store 一致，也方便直接 adb 查看核对。
 */
public final class Prefs {

    private static final String FILE = "prefs.json";

    private static final String K_FOLDER = "folder";
    private static final String K_CACHE_MB = "cache_mb";
    private static final String K_MODE = "play_mode";

    public static final String DEFAULT_FOLDER = "Music/拾音";
    public static final int DEFAULT_CACHE_MB = 300;

    /** 内存缓存，避免每帧都读盘。 */
    private static JSONObject cache;
    private static Context appCtx;

    private Prefs() {
    }

    private static File file(Context c) {
        return new File(c.getApplicationContext().getFilesDir(), FILE);
    }

    private static synchronized JSONObject db(Context c) {
        if (cache != null && appCtx != null
                && appCtx.getPackageName().equals(c.getApplicationContext().getPackageName())) {
            return cache;
        }
        JSONObject o = new JSONObject();
        File f = file(c);
        if (f.exists()) {
            FileInputStream in = null;
            try {
                in = new FileInputStream(f);
                byte[] b = Net.readAll(in);
                String s = new String(b, Net.UTF8).trim();
                if (s.length() > 0) {
                    o = new JSONObject(s);
                }
            } catch (Exception ignored) {
            } finally {
                try {
                    if (in != null) {
                        in.close();
                    }
                } catch (Exception ignored) {
                }
            }
        }
        cache = o;
        appCtx = c.getApplicationContext();
        return cache;
    }

    private static synchronized void flush(Context c) {
        JSONObject o = db(c);
        FileOutputStream out = null;
        File tmp = new File(c.getApplicationContext().getFilesDir(), FILE + ".tmp");
        try {
            out = new FileOutputStream(tmp);
            out.write(o.toString().getBytes(Net.UTF8));
            out.flush();
            out.close();
            out = null;
            File dst = file(c);
            if (dst.exists()) {
                dst.delete();
            }
            tmp.renameTo(dst);
        } catch (Exception e) {
            android.util.Log.w("Prefs", "flush failed: " + e);
        } finally {
            try {
                if (out != null) {
                    out.close();
                }
            } catch (Exception ignored) {
            }
        }
    }

    /** 下载目录，相对 /sdcard，已去掉首尾斜杠。 */
    public static String folder(Context c) {
        String s = db(c).optString(K_FOLDER, DEFAULT_FOLDER);
        return normalize(s);
    }

    public static void setFolder(Context c, String rel) {
        try {
            db(c).put(K_FOLDER, normalize(rel));
        } catch (Exception ignored) {
        }
        flush(c);
    }

    /** 目录名最后一段，用作 ID3 专辑名。 */
    public static String folderLeaf(Context c) {
        String f = folder(c);
        int i = f.lastIndexOf('/');
        String leaf = i >= 0 ? f.substring(i + 1) : f;
        return leaf.length() == 0 ? "拾音" : leaf;
    }

    /**
     * 把用户输入整理成安全的相对路径：
     * 去掉盘符、开头的 / 与 sdcard/、连续的斜杠、以及 .. 之类的逃逸。
     */
    public static String normalize(String rel) {
        if (rel == null) {
            return DEFAULT_FOLDER;
        }
        String s = rel.trim().replace('\\', '/');
        if (s.length() == 0) {
            return DEFAULT_FOLDER;
        }
        // 用户可能直接粘贴绝对路径
        s = s.replaceAll("^[A-Za-z]:", "");
        s = s.replaceAll("^/+", "");
        s = s.replaceAll("^storage/emulated/\\d+/", "");
        s = s.replaceAll("^sdcard/", "");
        s = s.replaceAll("/+", "/");
        // 逐段过滤非法与逃逸片段
        StringBuilder sb = new StringBuilder();
        for (String seg : s.split("/")) {
            String t = seg.trim();
            if (t.length() == 0 || ".".equals(t) || "..".equals(t)) {
                continue;
            }
            t = t.replaceAll("[\\\\:*?\"<>|\\r\\n\\t]", "_");
            if (t.length() == 0) {
                continue;
            }
            if (sb.length() > 0) {
                sb.append('/');
            }
            sb.append(t);
        }
        String out = sb.toString();
        if (out.length() == 0) {
            return DEFAULT_FOLDER;
        }
        // 只写一层太危险（会撒在 /sdcard 根上），补成 Music/<名字>
        if (out.indexOf('/') < 0) {
            out = "Music/" + out;
        }
        return out;
    }

    // ---- 播放模式：0 列表循环 / 1 随机播放 / 2 单曲循环 ----
    public static final int MODE_LIST = 0;
    public static final int MODE_SHUFFLE = 1;
    public static final int MODE_SINGLE = 2;

    public static int playMode(Context c) {
        int v = db(c).optInt(K_MODE, MODE_LIST);
        return v < 0 || v > 2 ? MODE_LIST : v;
    }

    public static void setPlayMode(Context c, int mode) {
        int v = (mode + 3) % 3;
        try {
            db(c).put(K_MODE, v);
        } catch (Exception ignored) {
        }
        flush(c);
        android.util.Log.i("Prefs", "setPlayMode " + v + " read=" + playMode(c));
    }

    /** 模式名，界面直接用。 */
    public static String modeLabel(int mode) {
        if (mode == MODE_SHUFFLE) {
            return "随机播放";
        }
        if (mode == MODE_SINGLE) {
            return "单曲循环";
        }
        return "列表循环";
    }

    public static int cacheMaxMb(Context c) {
        int v = db(c).optInt(K_CACHE_MB, DEFAULT_CACHE_MB);
        return v < 50 || v > 4096 ? DEFAULT_CACHE_MB : v;
    }

    public static void setCacheMaxMb(Context c, int mb) {
        int v = Math.max(50, Math.min(4096, mb));
        try {
            db(c).put(K_CACHE_MB, v);
        } catch (Exception ignored) {
        }
        flush(c);
    }
}
