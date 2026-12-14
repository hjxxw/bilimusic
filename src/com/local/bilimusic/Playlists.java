package com.local.bilimusic;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;

/** 用户自建歌单：一个文件里装多份列表，每份有名字和歌。 */
public final class Playlists {

    private static final String FILE = "playlists.json";

    public static class Pl {
        public String name = "";
        public long createdAt = 0;
        public final List<VideoItem> items = new ArrayList<VideoItem>();
    }

    private Playlists() {
    }

    private static File file(Context c) {
        return new File(c.getFilesDir(), FILE);
    }

    public static List<Pl> load(Context c) {
        List<Pl> out = new ArrayList<Pl>();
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
                Pl p = new Pl();
                p.name = o.optString("name", "").trim();
                p.createdAt = o.optLong("createdAt", 0);
                if (p.name.length() == 0) {
                    continue;
                }
                JSONArray songs = o.optJSONArray("songs");
                if (songs != null) {
                    for (int k = 0; k < songs.length(); k++) {
                        JSONObject so = songs.optJSONObject(k);
                        if (so == null) {
                            continue;
                        }
                        VideoItem v = VideoItem.fromJson(so);
                        if (v.bvid.length() > 0 || v.title.length() > 0) {
                            p.items.add(v);
                        }
                    }
                }
                out.add(p);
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

    public static void save(Context c, List<Pl> list) {
        JSONArray arr = new JSONArray();
        for (Pl p : list) {
            JSONObject o = new JSONObject();
            JSONArray songs = new JSONArray();
            for (VideoItem v : p.items) {
                songs.put(v.toJson());
            }
            try {
                o.put("name", p.name);
                o.put("createdAt", p.createdAt);
                o.put("songs", songs);
            } catch (Exception ignored) {
            }
            arr.put(o);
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

    public static Pl find(Context c, String name) {
        if (name == null || name.length() == 0) {
            return null;
        }
        for (Pl p : load(c)) {
            if (p.name.equals(name)) {
                return p;
            }
        }
        return null;
    }

    /** 建一个空歌单，重名直接返回已有的。 */
    public static Pl create(Context c, String name) {
        String n = cleanName(name);
        List<Pl> all = load(c);
        for (Pl p : all) {
            if (p.name.equals(n)) {
                return p;
            }
        }
        Pl p = new Pl();
        p.name = n;
        p.createdAt = System.currentTimeMillis();
        all.add(0, p);
        save(c, all);
        return p;
    }

    public static void delete(Context c, String name) {
        List<Pl> all = load(c);
        for (int i = 0; i < all.size(); i++) {
            if (all.get(i).name.equals(name)) {
                all.remove(i);
                save(c, all);
                return;
            }
        }
    }

    public static boolean rename(Context c, String from, String to) {
        String n = cleanName(to);
        List<Pl> all = load(c);
        for (Pl p : all) {
            if (p.name.equals(n) && !p.name.equals(from)) {
                return false;
            }
        }
        for (Pl p : all) {
            if (p.name.equals(from)) {
                p.name = n;
                save(c, all);
                return true;
            }
        }
        return false;
    }

    /** 返回 true 表示新加进去，false 表示本来就在里面。 */
    public static boolean add(Context c, String name, VideoItem v) {
        if (v == null || name == null || name.length() == 0) {
            return false;
        }
        List<Pl> all = load(c);
        for (Pl p : all) {
            if (!p.name.equals(name)) {
                continue;
            }
            for (VideoItem x : p.items) {
                if (x.bvid.length() > 0 && x.bvid.equals(v.bvid)) {
                    return false;
                }
            }
            p.items.add(PlayQueue.copyOf(v));
            save(c, all);
            return true;
        }
        // 歌单不见了就顺手建一个
        Pl p = new Pl();
        p.name = cleanName(name);
        p.createdAt = System.currentTimeMillis();
        p.items.add(PlayQueue.copyOf(v));
        all.add(0, p);
        save(c, all);
        return true;
    }

    public static void remove(Context c, String name, String bvid) {
        List<Pl> all = load(c);
        for (Pl p : all) {
            if (!p.name.equals(name)) {
                continue;
            }
            for (int i = 0; i < p.items.size(); i++) {
                if (p.items.get(i).bvid.equals(bvid)) {
                    p.items.remove(i);
                    save(c, all);
                    return;
                }
            }
        }
    }

    public static boolean contains(Context c, String name, String bvid) {
        for (Pl p : load(c)) {
            if (!p.name.equals(name)) {
                continue;
            }
            for (VideoItem v : p.items) {
                if (v.bvid.equals(bvid)) {
                    return true;
                }
            }
        }
        return false;
    }

    static String cleanName(String s) {
        String n = s == null ? "" : s.trim()
                .replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", "_");
        if (n.length() == 0) {
            n = "未命名歌单";
        }
        if (n.length() > 24) {
            n = n.substring(0, 24);
        }
        return n;
    }
}
