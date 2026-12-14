package com.local.bilimusic;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.util.ArrayList;
import java.util.List;
import java.util.Random;

/**
 * 当前播放队列。
 *
 * 点列表里的任意一首歌时，把"当时看到的整个列表 + 点中的位置"塞进来，
 * 播完一首就能顺着往下走。QQ 音乐 / 网易云 都是这个模型：播放队列 = 列表快照，
 * 之后你切标签页、重新搜索都不影响正在播的这一串。
 *
 * 三种模式（列表循环 / 随机播放 / 单曲循环）存在 Prefs 里，这里只负责解释。
 */
public final class PlayQueue {

    private static final String FILE = "queue.json";

    private static final Object LOCK = new Object();
    private static List<VideoItem> items = null;
    private static int index = -1;

    private PlayQueue() {
    }

    private static File file(Context c) {
        return new File(c.getFilesDir(), FILE);
    }

    /** 列表快照 + 起始位置。start 超界时夹到合法范围。 */
    public static void set(Context c, List<VideoItem> list, int start) {
        if (list == null || list.isEmpty()) {
            return;
        }
        synchronized (LOCK) {
            List<VideoItem> copy = new ArrayList<VideoItem>(list.size());
            for (VideoItem v : list) {
                if (v != null && v.bvid.length() > 0) {
                    copy.add(copyOf(v));
                }
            }
            if (copy.isEmpty()) {
                return;
            }
            // 快照过滤后下标会漂移，按 bvid 重新定位
            String want = (start >= 0 && start < list.size() && list.get(start) != null)
                    ? list.get(start).bvid : "";
            int at = 0;
            for (int i = 0; i < copy.size(); i++) {
                if (copy.get(i).bvid.equals(want)) {
                    at = i;
                    break;
                }
            }
            items = copy;
            index = at;
            save(c);
        }
    }

    public static int size() {
        synchronized (LOCK) {
            return items == null ? 0 : items.size();
        }
    }

    public static int index() {
        synchronized (LOCK) {
            return index;
        }
    }

    public static VideoItem current() {
        synchronized (LOCK) {
            if (items == null || index < 0 || index >= items.size()) {
                return null;
            }
            return items.get(index);
        }
    }

    /** 手动「下一首」：随机模式跳别的，其它模式顺序前进并循环。 */
    public static VideoItem next(Context c) {
        synchronized (LOCK) {
            return step(c, true, false);
        }
    }

    /** 手动「上一首」。 */
    public static VideoItem prev(Context c) {
        synchronized (LOCK) {
            return step(c, false, false);
        }
    }

    /**
     * 一首歌自然播完时该放什么。
     * 单曲循环 → 还是这首（重新开始）；随机 → 随一首别的；
     * 列表循环 → 下一首，到底回第一首。
     */
    public static VideoItem advanceOnComplete(Context c) {
        synchronized (LOCK) {
            return step(c, true, true);
        }
    }

    private static VideoItem step(Context c, boolean forward, boolean auto) {
        if (items == null || items.isEmpty()) {
            return null;
        }
        int n = items.size();
        int mode = Prefs.playMode(c);
        if (auto && mode == Prefs.MODE_SINGLE) {
            return items.get(index);
        }
        if (mode == Prefs.MODE_SHUFFLE && n > 1) {
            // 随机不要原地踏步，否则听起来像卡住了
            Random r = new Random();
            int k = index;
            for (int guard = 0; guard < 24 && k == index; guard++) {
                k = r.nextInt(n);
            }
            if (k == index) {
                k = (index + 1) % n;
            }
            index = k;
            save(c);
            return items.get(index);
        }
        if (index < 0 || index >= n) {
            index = 0;
        } else if (forward) {
            index = (index + 1) % n;
        } else {
            index = (index - 1 + n) % n;
        }
        save(c);
        return items.get(index);
    }

    /** 队列快照（拷贝），给「播放列表」面板用。 */
    public static List<VideoItem> items(Context c) {
        synchronized (LOCK) {
            if (items == null) {
                return new ArrayList<VideoItem>();
            }
            List<VideoItem> out = new ArrayList<VideoItem>(items.size());
            for (VideoItem v : items) {
                out.add(copyOf(v));
            }
            return out;
        }
    }

    /** 直接跳到第 i 首（点播放列表里的某一行）。越界返回 null。 */
    public static VideoItem select(Context c, int i) {
        synchronized (LOCK) {
            if (items == null || i < 0 || i >= items.size()) {
                return null;
            }
            index = i;
            save(c);
            return items.get(index);
        }
    }

    public static void clear() {
        synchronized (LOCK) {
            items = null;
            index = -1;
        }
    }

    /** 重新从磁盘读（进程重启后第一次用到时）。 */
    public static void restore(Context c) {
        synchronized (LOCK) {
            if (items != null) {
                return;
            }
            List<VideoItem> out = new ArrayList<VideoItem>();
            int at = 0;
            FileInputStream in = null;
            try {
                in = new FileInputStream(file(c));
                byte[] b = Net.readAll(in);
                String s = new String(b, Net.UTF8).trim();
                if (s.length() > 0) {
                    JSONObject root = new JSONObject(s);
                    at = root.optInt("index", 0);
                    JSONArray arr = root.optJSONArray("items");
                    if (arr != null) {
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
            items = out.isEmpty() ? null : out;
            index = (items == null || at < 0 || at >= items.size()) ? 0 : at;
        }
    }

    private static void save(Context c) {
        if (items == null) {
            return;
        }
        JSONObject root = new JSONObject();
        JSONArray arr = new JSONArray();
        for (VideoItem v : items) {
            arr.put(v.toJson());
        }
        try {
            root.put("index", index);
            root.put("items", arr);
        } catch (Exception ignored) {
        }
        FileOutputStream out = null;
        File tmp = new File(c.getFilesDir(), FILE + ".tmp");
        try {
            out = new FileOutputStream(tmp);
            out.write(root.toString().getBytes(Net.UTF8));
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

    static VideoItem copyOf(VideoItem s) {
        VideoItem v = new VideoItem();
        v.bvid = s.bvid;
        v.title = s.title;
        v.author = s.author;
        v.pic = s.pic;
        v.durationSec = s.durationSec;
        v.cid = s.cid;
        v.addedAt = s.addedAt;
        return v;
    }
}
