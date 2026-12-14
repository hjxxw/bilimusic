package com.local.bilimusic;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

/** 收藏夹：存成 JSON 文件，进程重启后仍在。 */
public final class Favorites {

    private static final String FILE = "favorites.json";

    private Favorites() {
    }

    private static File file(Context c) {
        return new File(c.getFilesDir(), FILE);
    }

    public static List<VideoItem> load(Context c) {
        List<VideoItem> out = new ArrayList<VideoItem>();
        File f = file(c);
        if (!f.exists()) {
            return out;
        }
        FileInputStream in = null;
        try {
            in = new FileInputStream(f);
            byte[] b = Net.readAll(in);
            String s = new String(b, Net.UTF8).trim();
            if (s.length() == 0) {
                return out;
            }
            JSONArray arr = new JSONArray(s);
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                VideoItem v = VideoItem.fromJson(o);
                if (v.bvid.length() > 0) {
                    out.add(v);
                }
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
        return out;
    }

    public static void save(Context c, List<VideoItem> items) {
        JSONArray arr = new JSONArray();
        for (VideoItem v : items) {
            arr.put(v.toJson());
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

    /** 返回 true 表示新加入，false 表示已存在。 */
    public static boolean toggle(Context c, VideoItem v) {
        List<VideoItem> list = load(c);
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).bvid.equals(v.bvid)) {
                list.remove(i);
                save(c, list);
                return false;
            }
        }
        v.addedAt = System.currentTimeMillis();
        list.add(0, v);
        save(c, list);
        return true;
    }

    public static boolean contains(Context c, String bvid) {
        for (VideoItem v : load(c)) {
            if (v.bvid.equals(bvid)) {
                return true;
            }
        }
        return false;
    }

    public static void remove(Context c, String bvid) {
        List<VideoItem> list = load(c);
        for (int i = 0; i < list.size(); i++) {
            if (list.get(i).bvid.equals(bvid)) {
                list.remove(i);
                break;
            }
        }
        save(c, list);
    }
}
