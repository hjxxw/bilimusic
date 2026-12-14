package com.local.bilimusic;

import android.content.Context;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Map;

/**
 * 曲目元数据仓库：既存「我下载的歌单」，也存「听过的音乐」。
 *
 * 和 {@link Downloaded} 的分工：
 *   Downloaded 只关心 bvid -> 文件路径，负责"文件还在不在"的自愈；
 *   Library 关心"这首歌叫什么、谁唱的、多长、什么时候听过"，负责界面展示。
 * 两者都用 bvid 做键，可以互相补充：Library 里的记录若在 Downloaded 中失效，
 * 展示时会自动标记为未下载。
 */
public final class Library {

    private static final String FILE = "library.json";
    private static final int MAX_HISTORY = 300;

    /** 一条曲目。字段全用 public 方便直接读写。 */
    public static class Entry {
        public String bvid = "";
        public String title = "";
        public String artist = "";
        public String cover = "";     // 封面 URL，可能为空
        public int durationSec = 0;
        public String path = "";      // 相对 /sdcard 的成品路径
        public long addedAt = 0;      // 下载完成时间
        public long playedAt = 0;     // 最近播放时间
        public int playCount = 0;

        public boolean downloaded() {
            return path != null && path.length() > 0;
        }
    }

    private Library() {
    }

    // ------------------------------------------------------------ 读写

    private static File file(Context c) {
        return new File(c.getApplicationContext().getFilesDir(), FILE);
    }

    public static synchronized List<Entry> load(Context c) {
        List<Entry> out = new ArrayList<Entry>();
        File f = file(c);
        if (!f.exists() || f.length() == 0) {
            return out;
        }
        InputStream in = null;
        try {
            in = new FileInputStream(f);
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bo.write(buf, 0, n);
            }
            JSONArray arr = new JSONArray(new String(bo.toByteArray(), "UTF-8"));
            for (int i = 0; i < arr.length(); i++) {
                JSONObject o = arr.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                Entry e = new Entry();
                e.bvid = o.optString("bvid", "");
                e.title = o.optString("title", "");
                e.artist = o.optString("artist", "");
                e.cover = o.optString("cover", "");
                e.durationSec = o.optInt("dur", 0);
                e.path = o.optString("path", "");
                e.addedAt = o.optLong("added", 0);
                e.playedAt = o.optLong("played", 0);
                e.playCount = o.optInt("count", 0);
                if (e.bvid.length() == 0 && e.path.length() == 0) {
                    continue;
                }
                out.add(e);
            }
        } catch (Throwable ignored) {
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

    private static synchronized void save(Context c, List<Entry> list) {
        FileOutputStream fo = null;
        try {
            JSONArray arr = new JSONArray();
            for (Entry e : list) {
                JSONObject o = new JSONObject();
                o.put("bvid", e.bvid);
                o.put("title", e.title);
                o.put("artist", e.artist);
                o.put("cover", e.cover);
                o.put("dur", e.durationSec);
                o.put("path", e.path);
                o.put("added", e.addedAt);
                o.put("played", e.playedAt);
                o.put("count", e.playCount);
                arr.put(o);
            }
            File f = file(c);
            File tmp = new File(f.getAbsolutePath() + ".tmp");
            fo = new FileOutputStream(tmp);
            fo.write(arr.toString().getBytes("UTF-8"));
            fo.flush();
            fo.getFD().sync();
            fo.close();
            fo = null;
            if (f.exists() && !f.delete()) {
                // 删不掉就退而求其次直接覆盖
            }
            if (!tmp.renameTo(f)) {
                FileOutputStream o2 = new FileOutputStream(f);
                try {
                    o2.write(arr.toString().getBytes("UTF-8"));
                    o2.flush();
                } finally {
                    o2.close();
                }
                tmp.delete();
            }
        } catch (Throwable ignored) {
        } finally {
            try {
                if (fo != null) {
                    fo.close();
                }
            } catch (Exception ignored) {
            }
        }
    }

    // ------------------------------------------------------------ 查询

    /** 我下载的歌单：只返回文件还在的，按下载时间倒序。 */
    public static List<Entry> downloaded(Context c) {
        syncFromDisk(c);
        List<Entry> all = load(c);
        List<Entry> out = new ArrayList<Entry>();
        for (Entry e : all) {
            if (!e.downloaded()) {
                continue;
            }
            File f = new File(Store.absoluteOf(e.path));
            if (!f.exists() || f.length() == 0) {
                continue;
            }
            out.add(e);
        }
        Collections.sort(out, new Comparator<Entry>() {
            public int compare(Entry a, Entry b) {
                return Long.compare(b.addedAt, a.addedAt);
            }
        });
        return out;
    }

    /** 听过的音乐：按最近播放倒序。 */
    public static List<Entry> history(Context c) {
        List<Entry> all = load(c);
        List<Entry> out = new ArrayList<Entry>();
        for (Entry e : all) {
            if (e.playedAt > 0) {
                out.add(e);
            }
        }
        Collections.sort(out, new Comparator<Entry>() {
            public int compare(Entry a, Entry b) {
                return Long.compare(b.playedAt, a.playedAt);
            }
        });
        return out;
    }

    /**
     * 把下载目录里"还没登记"的 MP3 补进 library。
     *
     * 为什么需要：老版本只写 downloaded.json，没有 library.json；
     * 用户也可能用别的工具往目录里丢歌。不补的话歌单页永远是空的，
     * 明明文件就在那儿。这里只扫一层目录，读 ID3 拿标题/歌手，
     * 读不出来就用文件名。已经有记录的（按路径或文件名匹配）跳过。
     *
     * 结果写回磁盘，但只在真的有新增时才落盘，避免每次进页面都 IO。
     */
    public static synchronized void syncFromDisk(Context c) {
        File dir = new File(Store.absoluteOf(Store.FOLDER));
        File[] fs = dir.listFiles();
        if (fs == null || fs.length == 0) {
            return;
        }
        List<Entry> all = load(c);
        // 已登记的路径 + 已登记的文件名，用于快速跳过
        java.util.HashSet<String> havePath = new java.util.HashSet<String>();
        java.util.HashSet<String> haveName = new java.util.HashSet<String>();
        for (Entry e : all) {
            if (e.path.length() > 0) {
                havePath.add(e.path);
                int k = e.path.lastIndexOf('/');
                haveName.add(k >= 0 ? e.path.substring(k + 1) : e.path);
            }
        }
        boolean added = false;
        // downloaded.json 里有 bvid，扫描进来的条目按文件名回填，
        // 否则这些歌既不能被"重复下载"拦下，也记不住来源
        java.util.HashMap<String, String> byLeaf = new java.util.HashMap<String, String>();
        try {
            for (Map.Entry<String, String> en : Downloaded.load(c).entrySet()) {
                String leaf = leafOf(en.getValue());
                if (leaf.length() > 0) {
                    byLeaf.put(leaf, en.getKey());
                }
            }
        } catch (Throwable ignored) {
        }
        for (Entry e : all) {
            if (e.bvid.length() == 0 && e.path.length() > 0) {
                String b = byLeaf.get(leafOf(e.path));
                if (b != null && b.length() > 0) {
                    e.bvid = b;
                    added = true;
                }
            }
        }
        // 第一遍：已有记录但缺时长/缺标题的，补一下（老版本写进来的记录都缺）；
        // 同时用 MP3 里的 ID3 覆盖标题/歌手——下载时写入的是 QQ 官方元数据
        // （晴天 / 周杰伦），比 B 站标题「【Hi-Res无损】｜《晴天》-…」干净，
        // 不刷新的话歌单页显示的永远是那串脏标题。
        for (Entry e : all) {
            if (e.path.length() == 0) {
                continue;
            }
            File f = new File(Store.absoluteOf(e.path));
            if (!f.exists() || f.length() == 0) {
                continue;
            }
            if (e.durationSec <= 0) {
                e.durationSec = Store.durationSecOf(f);
                if (e.durationSec > 0) {
                    added = true;
                }
            }
            Entry probe = new Entry();
            readId3(f, probe, "");
            if (probe.title.length() > 0 && !probe.title.equals(e.title)) {
                e.title = probe.title;
                added = true;
            }
            if (probe.artist.length() > 0 && !probe.artist.equals(e.artist)) {
                e.artist = probe.artist;
                added = true;
            }
        }
        // 第二遍：有记录但 path 是空的（历史遗留），磁盘上同名文件若存在就补上，
        // 否则这条永远进不了歌单——文件明明就在文件夹里躺着。
        {
            java.util.HashMap<String, Entry> byName = new java.util.HashMap<String, Entry>();
            for (Entry e : all) {
                if (e.path.length() == 0 && e.title.length() > 0) {
                    byName.put(e.title, e);
                }
            }
            if (!byName.isEmpty()) {
                for (File f : fs) {
                    if (f == null || !f.isFile()) {
                        continue;
                    }
                    String nm = f.getName();
                    if (!nm.toLowerCase().endsWith(".mp3") || f.length() == 0) {
                        continue;
                    }
                    String base = nm.substring(0, nm.length() - 4);
                    Entry e = byName.get(base);
                    if (e != null) {
                        e.path = Store.FOLDER + "/" + nm;
                        e.addedAt = f.lastModified();
                        added = true;
                    }
                }
            }
        }
        for (File f : fs) {
            if (f == null || !f.isFile()) {
                continue;
            }
            String nm = f.getName();
            if (!nm.toLowerCase().endsWith(".mp3") || f.length() == 0) {
                continue;
            }
            if (haveName.contains(nm)) {
                continue;
            }
            Entry e = new Entry();
            e.path = Store.FOLDER + "/" + nm;
            if (havePath.contains(e.path)) {
                continue;
            }
            String base = nm.substring(0, nm.length() - 4);
            e.title = base;
            // downloaded.json 里记过 bvid 的，扫回来时带上，才能被"重复下载"拦下
            String bv = byLeaf.get(nm);
            if (bv != null) {
                e.bvid = bv;
            }
            // 从 ID3 里补更准确的信息（标题/歌手/时长）
            readId3(f, e, base);
            e.addedAt = f.lastModified();
            all.add(e);
            haveName.add(nm);
            havePath.add(e.path);
            added = true;
        }
        // 收尾：同一 bvid 只保留一条（优先留 path 有效的、听过次数多的）。
        // 老版本删文件重下会留下 path 为空的孤儿记录，和新记录并存，
        // 歌单里就会出现两首一模一样的歌。
        {
            java.util.HashMap<String, Entry> keep = new java.util.HashMap<String, Entry>();
            List<Entry> merged = new ArrayList<Entry>();
            for (Entry e : all) {
                String b = e.bvid == null ? "" : e.bvid;
                if (b.length() == 0) {
                    merged.add(e);
                    continue;
                }
                Entry prev = keep.get(b);
                if (prev == null) {
                    keep.put(b, e);
                    merged.add(e);
                    continue;
                }
                Entry win = better(prev, e);
                Entry lose = win == prev ? e : prev;
                if (win.cover.length() == 0) {
                    win.cover = lose.cover;
                }
                if (win.durationSec <= 0) {
                    win.durationSec = lose.durationSec;
                }
                win.playCount = Math.max(win.playCount, lose.playCount);
                win.playedAt = Math.max(win.playedAt, lose.playedAt);
                win.addedAt = Math.max(win.addedAt, lose.addedAt);
                if (win.title.length() == 0) {
                    win.title = lose.title;
                }
                if (win.artist.length() == 0) {
                    win.artist = lose.artist;
                }
                if (lose != win) {
                    merged.remove(lose);
                }
                added = true;
            }
            if (added) {
                all = merged;
            }
        }
        if (added) {
            save(c, all);
        }
    }

    /** 两条同 bvid 记录里挑更该保留的那条：有文件路径的优先，其次播放次数。 */
    private static Entry better(Entry a, Entry b) {
        boolean fa = a.path.length() > 0, fb = b.path.length() > 0;
        if (fa != fb) {
            return fa ? a : b;
        }
        return a.playCount >= b.playCount ? a : b;
    }

    /** 尽力从 MP3 的 ID3v2 里读标题/歌手；读不到就全部留空。 */
    private static void readId3(File f, Entry e, String base) {
        java.io.RandomAccessFile raf = null;
        try {
            raf = new java.io.RandomAccessFile(f, "r");
            byte[] head = new byte[10];
            if (raf.read(head) != 10) {
                return;
            }
            if (head[0] != 'I' || head[1] != 'D' || head[2] != '3') {
                return;
            }
            int size = ((head[6] & 0x7F) << 21) | ((head[7] & 0x7F) << 14)
                    | ((head[8] & 0x7F) << 7) | (head[9] & 0x7F);
            if (size <= 0 || size > 4 * 1024 * 1024) {
                return;
            }
            byte[] body = new byte[size];
            if (raf.read(body) != size) {
                return;
            }
            int p = 0;
            while (p + 10 <= body.length) {
                String id = new String(body, p, 4, "ISO-8859-1");
                if (id.charAt(0) < 'A' || id.charAt(0) > 'Z') {
                    break;
                }
                int fsz = ((body[p + 4] & 0xFF) << 24) | ((body[p + 5] & 0xFF) << 16)
                        | ((body[p + 6] & 0xFF) << 8) | (body[p + 7] & 0xFF);
                if (fsz <= 0 || p + 10 + fsz > body.length) {
                    break;
                }
                String val = decodeText(body, p + 10, fsz);
                if ("TIT2".equals(id) && val.length() > 0) {
                    e.title = val;
                } else if ("TPE1".equals(id) && val.length() > 0) {
                    e.artist = val;
                } else if ("TLEN".equals(id) && val.length() > 0) {
                    try {
                        int ms = Integer.parseInt(val.trim());
                        if (ms > 0) {
                            e.durationSec = ms / 1000;
                        }
                    } catch (Exception ignored) {
                    }
                }
                p += 10 + fsz;
            }
        } catch (Throwable ignored) {
        } finally {
            if (raf != null) {
                try {
                    raf.close();
                } catch (Exception ignored) {
                }
            }
        }
        if (e.title.length() == 0 || base.length() > 0) {
            // 老版本没写 TIT2 时，至少别把整行弄空
            if (e.title.length() == 0) {
                e.title = base;
            }
        }
        if (e.durationSec <= 0) {
            // ID3 里没有 TLEN（我们自己的 tag 不写它），用帧头比特率估算
            e.durationSec = Store.durationSecOf(f);
        }
    }

    /** ID3 文本帧解码：第 1 字节是编码，0=ISO-8859-1, 1/2=UTF-16, 3=UTF-8。 */
    private static String decodeText(byte[] b, int off, int len) {
        if (len <= 1) {
            return "";
        }
        int enc = b[off] & 0xFF;
        String s;
        try {
            if (enc == 0 || enc == 3) {
                String cs = enc == 0 ? "ISO-8859-1" : "UTF-8";
                s = new String(b, off + 1, len - 1, cs);
            } else {
                s = new String(b, off + 1, len - 1, "UTF-16");
            }
        } catch (Exception ex) {
            return "";
        }
        int z = s.indexOf(0);
        if (z >= 0) {
            s = s.substring(0, z);
        }
        return s.trim();
    }

    private static String leafOf(String p) {
        if (p == null) {
            return "";
        }
        int k = p.lastIndexOf('/');
        return k >= 0 ? p.substring(k + 1) : p;
    }

    public static Entry find(Context c, String bvid) {
        if (bvid == null || bvid.length() == 0) {
            return null;
        }
        for (Entry e : load(c)) {
            if (bvid.equals(e.bvid)) {
                return e;
            }
        }
        return null;
    }

    // ------------------------------------------------------------ 写入

    /** 下载完成后登记，未登记的字段保留原值。 */
    public static synchronized void markDownloaded(Context c, String bvid, String title,
                                                   String artist, int durationSec,
                                                   String cover, String relPath) {
        if (bvid == null || bvid.length() == 0) {
            return;
        }
        List<Entry> all = load(c);
        Entry e = null;
        for (Entry x : all) {
            if (bvid.equals(x.bvid)) {
                e = x;
                break;
            }
        }
        // bvid 对不上时按成品文件名认：删掉文件重下会在「听过」里留一条
        // path 为空的旧记录，不认它就会新建一条，歌单里同一首歌出现两次。
        if (e == null && relPath != null && relPath.length() > 0) {
            String leaf = leafOf(relPath);
            if (leaf.length() > 0) {
                for (Entry x : all) {
                    if (leafOf(x.path).equals(leaf)) {
                        e = x;
                        if (x.bvid.length() == 0) {
                            x.bvid = bvid;
                        }
                        break;
                    }
                }
            }
        }
        if (e == null) {
            e = new Entry();
            e.bvid = bvid;
            all.add(e);
        }
        if (title != null && title.length() > 0) {
            e.title = title;
        }
        if (artist != null && artist.length() > 0) {
            e.artist = artist;
        }
        if (cover != null && cover.length() > 0) {
            e.cover = cover;
        }
        if (durationSec > 0) {
            e.durationSec = durationSec;
        }
        if (relPath != null && relPath.length() > 0) {
            e.path = relPath;
        }
        if (e.addedAt <= 0) {
            e.addedAt = System.currentTimeMillis();
        }
        save(c, all);
    }

    /**
     * 记一次播放；同时把它从"未听过"变成历史里的第一条。
     *
     * bvid 可能是空的 —— 从文件夹扫描补进来的歌没有 bvid，
     * 这时改用 relPath 认条目，否则这些歌永远进不了"听过"。
     */
    public static synchronized void markPlayed(Context c, String bvid, String title,
                                               String artist, int durationSec,
                                               String cover, String relPath) {
        if ((bvid == null || bvid.length() == 0)
                && (relPath == null || relPath.length() == 0)) {
            return;
        }
        List<Entry> all = load(c);
        Entry e = null;
        if (bvid != null && bvid.length() > 0) {
            for (Entry x : all) {
                if (bvid.equals(x.bvid)) {
                    e = x;
                    break;
                }
            }
        }
        if (e == null && relPath != null && relPath.length() > 0) {
            // 没有 bvid（或 bvid 对不上）时按路径认：扫描进来的条目只有路径可靠
            String leaf = leafOf(relPath);
            for (Entry x : all) {
                if (x.path.equals(relPath)
                        || (leaf.length() > 0 && leafOf(x.path).equals(leaf))) {
                    e = x;
                    break;
                }
            }
        }
        if (e == null) {
            e = new Entry();
            e.bvid = bvid == null ? "" : bvid;
            all.add(e);
        }
        if (title != null && title.length() > 0) {
            e.title = title;
        }
        if (artist != null && artist.length() > 0) {
            e.artist = artist;
        }
        if (cover != null && cover.length() > 0) {
            e.cover = cover;
        }
        if (durationSec > 0) {
            e.durationSec = durationSec;
        }
        if (relPath != null && relPath.length() > 0) {
            e.path = relPath;
        }
        e.playedAt = System.currentTimeMillis();
        e.playCount++;
        // 历史太长就砍掉最久没听的，但绝不砍"已下载"的记录
        if (all.size() > MAX_HISTORY) {
            List<Entry> hist = new ArrayList<Entry>();
            for (Entry x : all) {
                if (x.playedAt > 0 && !x.downloaded()) {
                    hist.add(x);
                }
            }
            Collections.sort(hist, new Comparator<Entry>() {
                public int compare(Entry a, Entry b) {
                    return Long.compare(a.playedAt, b.playedAt);
                }
            });
            int over = all.size() - MAX_HISTORY;
            for (int i = 0; i < over && i < hist.size(); i++) {
                all.remove(hist.get(i));
            }
        }
        save(c, all);
    }

    /** 文件被用户删了，把记录降级成"仅历史"。 */
    public static synchronized void forgetDownload(Context c, String bvid) {
        List<Entry> all = load(c);
        for (Entry e : all) {
            if (bvid != null && bvid.equals(e.bvid)) {
                e.path = "";
                break;
            }
        }
        save(c, all);
    }

    /** 删除一条历史记录（不影响文件）。 */
    public static synchronized void removeHistory(Context c, String bvid) {
        List<Entry> all = load(c);
        List<Entry> keep = new ArrayList<Entry>();
        for (Entry e : all) {
            if (bvid != null && bvid.equals(e.bvid)) {
                if (e.downloaded()) {
                    e.playedAt = 0;
                    e.playCount = 0;
                    keep.add(e);
                }
                continue;
            }
            keep.add(e);
        }
        save(c, keep);
    }

    public static synchronized void clearHistory(Context c) {
        List<Entry> all = load(c);
        List<Entry> keep = new ArrayList<Entry>();
        for (Entry e : all) {
            if (e.downloaded()) {
                e.playedAt = 0;
                e.playCount = 0;
                keep.add(e);
            }
        }
        save(c, keep);
    }
}
