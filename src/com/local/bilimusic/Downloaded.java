package com.local.bilimusic;

import android.content.Context;
import android.os.Environment;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.LinkedHashMap;
import java.util.Map;

/**
 * 下载记录：bvid -> 落盘位置。
 *
 * 记录会持久化，而且每次读取都重新确认文件真的还在、大小也对得上。
 * 所以“显示已下载但其实没有文件”不会发生；用户在系统里删了歌，
 * 列表里的 ✓ 也会自动消失。
 */
public final class Downloaded {

    private static final String FILE = "downloaded.json";

    private Downloaded() {
    }

    private static File file(Context c) {
        return new File(c.getFilesDir(), FILE);
    }

    /** 落到 /sdcard 绝对路径；拿不到就返回空串。 */
    private static String absoluteOf(String path) {
        if (path == null || path.length() == 0) {
            return "";
        }
        File f = new File(path);
        if (f.isAbsolute()) {
            return path;
        }
        try {
            File root = Environment.getExternalStorageDirectory();
            if (root == null) {
                return "";
            }
            return new File(root, path).getAbsolutePath();
        } catch (Exception e) {
            return "";
        }
    }

    /**
     * 原路径失效时，按文件名到当前音乐目录里找同一首。
     * 只认「文件确实存在且非空」的，找不到返回空串，调用方据此作废记录。
     */
    private static String relocate(String gone) {
        try {
            String name = new File(gone).getName();
            if (name.length() == 0) {
                return "";
            }
            File root = Environment.getExternalStorageDirectory();
            if (root == null) {
                return "";
            }
            File cand = new File(new File(root, Store.FOLDER), name);
            if (!cand.exists() || cand.length() <= 0) {
                return "";
            }
            return cand.getAbsolutePath();
        } catch (Exception e) {
            return "";
        }
    }

    /** 读取记录，顺手剔除文件已不存在的条目。返回 bvid -> 绝对路径。 */
    public static Map<String, String> load(Context c) {
        Map<String, String> out = new LinkedHashMap<String, String>();
        File f = file(c);
        if (!f.exists()) {
            return out;
        }
        FileInputStream in = null;
        boolean dirty = false;
        try {
            in = new FileInputStream(f);
            String s = new String(Net.readAll(in), Net.UTF8).trim();
            if (s.length() == 0) {
                return out;
            }
            JSONArray arr = new JSONArray(s);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    dirty = true;
                    continue;
                }
                String bvid = o.optString("bvid", "");
                String path = o.optString("path", "");
                String abs = o.optString("abs", "");
                long bytes = o.optLong("bytes", 0);
                if (bvid.length() == 0 || path.length() == 0) {
                    dirty = true;
                    continue;
                }
                String real = abs.length() > 0 ? abs : absoluteOf(path);
                if (real.length() == 0) {
                    dirty = true;
                    continue;
                }
                File t = new File(real);
                if (!t.exists() || t.length() <= 0) {
                    // 文件不在原处：可能是改目录名后被搬走了，按文件名去新目录找
                    String moved = relocate(real);
                    if (moved.length() == 0) {
                        dirty = true;   // 文件真的没了，记录作废
                        continue;
                    }
                    real = moved;
                    t = new File(real);
                    dirty = true;   // 路径变了，要写回文件
                }
                if (bytes > 0 && t.length() != bytes) {
                    dirty = true;   // 被替换过，记录作废
                    continue;
                }
                out.put(bvid, real);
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
        if (dirty) {
            write(c, out);
        }
        return out;
    }

    /** 写入 bvid -> 绝对路径；展示用路径从绝对路径反推。 */
    private static void write(Context c, Map<String, String> map) {
        JSONArray arr = new JSONArray();
        for (Map.Entry<String, String> e : map.entrySet()) {
            String abs = absoluteOf(e.getValue());
            if (abs.length() == 0) {
                continue;
            }
            File t = new File(abs);
            if (!t.exists()) {
                continue;
            }
            try {
                JSONObject o = new JSONObject();
                o.put("bvid", e.getKey());
                o.put("abs", abs);
                o.put("path", e.getValue());
                o.put("bytes", t.length());
                o.put("at", System.currentTimeMillis());
                arr.put(o);
            } catch (Exception ignored) {
            }
        }
        FileOutputStream out = null;
        File tmp = new File(c.getFilesDir(), FILE + ".tmp");
        try {
            out = new FileOutputStream(tmp);
            out.write(arr.toString().getBytes(Net.UTF8));
            out.flush();
            out.getFD().sync();
            out.close();
            out = null;
            File f = file(c);
            if (f.exists()) {
                f.delete();
            }
            tmp.renameTo(f);
        } catch (Exception ignored) {
            try {
                if (out != null) {
                    out.close();
                }
            } catch (Exception ignored2) {
            }
        }
    }

    /** 记录一首歌已经成功落盘。displayPath 可以是相对路径。 */
    public static void mark(Context c, String bvid, String displayPath, String absPath) {
        Map<String, String> m = load(c);
        String abs = absoluteOf(absPath != null && absPath.length() > 0 ? absPath : displayPath);
        if (abs.length() == 0) {
            return;
        }
        m.put(bvid, abs);
        write(c, m);
    }

    /** 返回已落盘文件绝对路径，没有则 null。 */
    public static String pathOf(Context c, String bvid) {
        return load(c).get(bvid);
    }

    public static void forget(Context c, String bvid) {
        Map<String, String> m = load(c);
        if (m.remove(bvid) != null) {
            write(c, m);
        }
    }
}
