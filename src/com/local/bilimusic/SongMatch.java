package com.local.bilimusic;

import android.util.Log;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.io.UnsupportedEncodingException;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/**
 * 歌曲匹配 + 封面/歌词获取。
 *
 * 为什么要重写：原来的做法是拿整条 B 站标题去 smartbox 搜一次，
 * 标题里全是「Nightcore - 」「【我会 等你回头...】」这类噪声，
 * 搜出来经常是同名翻唱，于是封面贴错、歌词干脆没有。
 *
 * 现在的流程：
 *   1. 把 B 站标题拆成「候选歌名」若干（按 - / | / ｜ 分段，去掉括号噪声）；
 *   2. 每个候选歌名去 QQ 音乐 smartbox 搜，拿歌名/歌手/mid；
 *   3. 用「歌名相似度 + 歌手是否出现在标题里 + 时长差」综合打分；
 *   4. 分数最高的补详情（专辑 mid、真实时长），再打一次分，过门槛才认。
 * 匹配不上就老老实实返回 null，绝不贴一张错的封面上去。
 */
public final class SongMatch {

    private static final String TAG = "SongMatch";
    /** 低于这个分就不认，宁可没有封面也别贴错。 */
    private static final double MIN_SCORE = 62;

    private SongMatch() {
    }

    // ------------------------------------------------------------ 数据

    public static class Song {
        public String songMid = "";
        public String albumMid = "";
        public String name = "";
        public String singers = "";
        public String albumName = "";
        public int interval = 0;   // 秒
        public double score = 0;
        /** 歌词来源标记：qq / netease / 空。 */
        public String source = "";
    }

    // ------------------------------------------------------------ 标题清洗

    /** B 站标题里常见的、跟歌名无关的词。比较时用，剥离时也用。 */
    private static final String[] NOISE = {
            "官方", "高音质", "无损", "无损音质", "音质", "完整版", "超清", "动态歌词",
            "歌词版", "歌词", "带歌词", "纯音乐", "合集", "精选", "收藏", "已更新",
            "持续更新", "耳机", "循环", "单曲循环", "搬运", "中字", "字幕", "原版",
            "原曲", "原唱", "试听", "在线", "免费", "分享", "推荐", "必听", "神曲",
            "nightcore", "Nightcore", "NightCore", "NIGHTCORE",
            "mv", "MV", "Mv", "cover", "Cover", "COVER", "remix", "Remix", "REMIX",
            "4k", "4K", "1080p", "1080P", "720P", "hires", "HiRes", "hi-res",
            "音乐", "歌曲", "最新", "热门", "好听", "超好听", "经典", "老歌", "翻唱",
            "伴奏", "demo", "Demo", "现场", "live", "Live", "LIVE",
            "完整", "无损版", "高品质", "高清", "重制", "修复"
    };

    /** 从 B 站标题里拆出若干个「可能就是歌名」的候选，越靠前越可信。 */
    public static List<String> titleCandidates(String raw) {
        List<String> out = new ArrayList<String>();
        if (raw == null) {
            return out;
        }
        String s = raw;
        // 【】[]（）()《》<> 内的内容：有的是歌名（歌曲名常写在《》里），
        // 有的是噪声（如【高音质】）。先整体收集《》内容作为高优先候选。
        java.util.regex.Matcher book = java.util.regex.Pattern
                .compile("[《<]([^》>]{1,40})[》>]").matcher(s);
        while (book.find()) {
            String t = tidy(book.group(1));
            if (t.length() > 0) {
                out.add(t);
            }
        }
        // 去掉所有括号内容，得到"主干"
        String main = s.replaceAll("[【\\[（(《<][^】\\]）)》>]*[】\\]）)》>]", " ");
        // 按分隔符切段：Nightcore - 宿蝶【...】 的主干是 "Nightcore - 宿蝶"
        String[] parts = main.split("\\s*[-–—|｜/]\\s*");
        for (String p : parts) {
            String t = tidy(p);
            if (t.length() >= 1 && t.length() <= 60) {
                out.add(t);
            }
        }
        String whole = tidy(main);
        if (whole.length() > 0 && whole.length() <= 60) {
            out.add(whole);
        }
        // 去掉纯噪声段的候选（如 "nightcore"）
        List<String> clean = new ArrayList<String>();
        for (String t : out) {
            if (t.length() == 0) {
                continue;
            }
            if (isNoiseOnly(t)) {
                continue;
            }
            if (!clean.contains(t)) {
                clean.add(t);
            }
        }
        // 「宿蝶」比「Nightcore - 宿蝶」更像歌名：短且不含噪声的排前面
        Collections.sort(clean, new Comparator<String>() {
            public int compare(String a, String b) {
                return Integer.compare(rank(a), rank(b));
            }
        });
        return clean;
    }

    private static int rank(String t) {
        String low = t.toLowerCase();
        int r = t.length();
        for (String w : NOISE) {
            if (low.contains(w.toLowerCase())) {
                r += 40;
            }
        }
        // 英文数字混杂的长串多半不是歌名
        if (t.length() > 24) {
            r += 60;
        }
        return r;
    }

    private static boolean isNoiseOnly(String t) {
        String low = t.toLowerCase();
        for (String w : NOISE) {
            low = low.replace(w.toLowerCase(), "");
        }
        low = low.replaceAll("[\\s\\-–—_·.,，。!！?？'\"“”‘’()（）【】\\[\\]]", "");
        return low.length() == 0;
    }

    /** 去掉噪声词与首尾分隔符。 */
    public static String tidy(String raw) {
        if (raw == null) {
            return "";
        }
        String s = " " + raw + " ";
        for (String w : NOISE) {
            s = s.replace(w, " ");
        }
        s = s.replaceAll("[\\[\\]【】（）()《》<>\"'“”‘’]", " ");
        s = s.replaceAll("^[\\s\\-–—|｜/·.,，。!！?？]+", "");
        s = s.replaceAll("[\\s\\-–—|｜/·.,，。!！?？]+$", "");
        s = s.replaceAll("\\s+", " ").trim();
        return s;
    }

    /** 归一化：小写、只留字母数字汉字。 */
    public static String norm(String s) {
        if (s == null) {
            return "";
        }
        String low = s.toLowerCase();
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < low.length(); i++) {
            char c = low.charAt(i);
            if (Character.isLetterOrDigit(c)) {
                sb.append(c);
            }
        }
        return sb.toString();
    }

    private static double ratio(String a, String b) {
        if (a.length() == 0 || b.length() == 0) {
            return 0;
        }
        if (a.equals(b)) {
            return 1.0;
        }
        int[] prev = new int[b.length() + 1];
        int[] cur = new int[b.length() + 1];
        for (int j = 0; j <= b.length(); j++) {
            prev[j] = j;
        }
        for (int i = 1; i <= a.length(); i++) {
            cur[0] = i;
            for (int j = 1; j <= b.length(); j++) {
                int cost = a.charAt(i - 1) == b.charAt(j - 1) ? 0 : 1;
                int v = prev[j - 1] + cost;
                if (prev[j] + 1 < v) {
                    v = prev[j] + 1;
                }
                if (cur[j - 1] + 1 < v) {
                    v = cur[j - 1] + 1;
                }
                cur[j] = v;
            }
            int[] t = prev;
            prev = cur;
            cur = t;
        }
        int d = prev[b.length()];
        return Math.max(0, 1.0 - (double) d / Math.max(a.length(), b.length()));
    }

    // ------------------------------------------------------------ 打分

    private static double score(Song s, String wantTitle, String wantArtist, int wantDur) {
        String sn = norm(s.name);
        String wt = norm(wantTitle);
        if (sn.length() == 0 || wt.length() == 0) {
            return -1;
        }
        double r = ratio(sn, wt);
        if (sn.equals(wt)) {
            r = 1.0;
        } else if (wt.contains(sn) && sn.length() * 10 >= wt.length() * 5) {
            r = Math.max(r, 0.9);
        } else if (sn.contains(wt) && wt.length() * 10 >= sn.length() * 5) {
            r = Math.max(r, 0.9);
        }
        double sc = r * 100;

        // 翻唱/伴奏/纯音乐版：歌名对上了也不是原版
        String low = s.name.toLowerCase();
        String[] bad = {"remix", "伴奏", "inst", "纯音乐", "dj", "钢琴", "吉他", "弦乐",
                "女声", "童声", "翻唱", "cover", "beat", "史詩", "史诗", "治愈", "安静",
                "睡眠", "助眠", "轻音乐", "八音盒", "口琴", "萨克斯", "小提琴", "古筝",
                "二胡", "笛", "live", "现场", "片段", "剪辑", "加速", "降调", "升调",
                "0.8x", "1.1x", "1.2x", "sped", "slowed", "nightcore"};
        for (String b : bad) {
            if (low.contains(b)) {
                sc -= 34;
                break;
            }
        }

        // 歌手出现在 B 站标题（多半是作者名或标题里带了歌手）就加分。
        // 这一步是区分"原版 vs 同名翻唱"的关键。
        if (wantArtist != null && wantArtist.length() > 0) {
            String wa = norm(wantArtist);
            String ss = norm(s.singers);
            if (wa.length() > 0 && ss.length() > 0) {
                if (ss.contains(wa) || wa.contains(ss)) {
                    sc += 28;
                } else if (ratio(wa, ss) > 0.6) {
                    sc += 12;
                }
            }
        }

        if (wantDur > 0 && s.interval > 0) {
            int diff = Math.abs(s.interval - wantDur);
            if (diff <= 2) {
                sc += 45;
            } else if (diff <= 6) {
                sc += 20;
            } else if (diff > 45) {
                sc -= 120;      // 差一分钟以上，绝不是同一首
            } else if (diff > 25) {
                sc -= 60;
            }
        }
        return sc;
    }

    // ------------------------------------------------------------ 匹配

    /**
     * 按分数从高到低排；同分时优先「歌手更长更具体」的条目。
     * 单纯按分数排时，同分候选的顺序取决于 HashMap 的遍历顺序，
     * 会出现同样一次搜索这次选原版、下次选翻唱。
     */
    private static void sortByScore(List<Song> all) {
        Collections.sort(all, new Comparator<Song>() {
            public int compare(Song a, Song b) {
                int c = Double.compare(b.score, a.score);
                if (c != 0) {
                    return c;
                }
                // 同分：主歌手的条目优先于 "群星/合辑" 这类
                return Integer.compare(w(a.singers), w(b.singers));
            }

            private int w(String singers) {
                if (singers == null || singers.length() == 0) {
                    return 90;
                }
                if (singers.contains("/") || singers.contains("群星")
                        || singers.contains("Various")) {
                    return 60;
                }
                return 100 - Math.min(40, singers.length());
            }
        });
    }

    /**
     * 找出这首歌在音乐库里对应的条目。
     *
     * @param rawTitle    B 站标题（可能很脏）
     * @param author      UP 主名，可作为歌手线索
     * @param durationSec 时长，<=0 表示未知
     * @return 匹配到的曲目；匹配不上返回 null
     */
    public static Song resolve(String rawTitle, String author, int durationSec) {
        List<String> cands = titleCandidates(rawTitle);
        if (cands.isEmpty()) {
            return null;
        }
        // 作者名也当作"可能的歌手"，但只有当它不是 UP 主常见后缀时才用
        String artist = guessArtist(author, rawTitle);

        Map<String, Song> pool = new HashMap<String, Song>();
        int tries = 0;
        for (String kw : cands) {
            if (tries >= 3) {
                break;
            }
            tries++;
            for (Song s : searchQQ(kw, 10)) {
                if (!pool.containsKey(s.songMid)) {
                    s.score = score(s, kw, artist, durationSec);
                    pool.put(s.songMid, s);
                }
            }
        }
        if (pool.isEmpty()) {
            Log.w(TAG, "resolve \"" + rawTitle + "\" 无候选");
            return null;
        }
        List<Song> all = new ArrayList<Song>(pool.values());
        sortByScore(all);
        // 只给前 3 名补详情（补一次要一次网络往返）
        for (int i = 0; i < all.size() && i < 3; i++) {
            Song s = all.get(i);
            detailQQ(s);
            s.score = score(s, s.name, artist, durationSec) + 0;   // 用真实时长重算
        }
        sortByScore(all);
        Song win = all.get(0);
        if (win.score < MIN_SCORE) {
            Log.w(TAG, "resolve \"" + rawTitle + "\" 未达标 best=" + win.name
                    + "/" + win.singers + " score=" + (int) win.score);
            return null;
        }
        win.source = "qq";
        Log.i(TAG, "resolve \"" + rawTitle + "\" -> " + win.name + " / " + win.singers
                + " score=" + (int) win.score + " album=" + win.albumMid
                + " mid=" + win.songMid + " dur=" + win.interval);
        return win;
    }

    /**
     * 从 UP 主名猜歌手。
     * B 站音乐区常见 "周杰伦"、"XX音乐"、"XX官方" 这类，剥掉后缀再试。
     * 但搬运号的号名根本不是歌手，所以标题里明写了歌手时以标题为准。
     */
    private static String guessArtist(String author, String rawTitle) {
        String a = author == null ? "" : author.trim();
        if (a.length() > 0) {
            a = a.replaceAll("(官方|音乐|频道|Music|music|MUSIC|工作室|Studio|studio|局|FM|fm|电台|歌单)$", "").trim();
        }
        // 标题里若出现 "《歌名》- 歌手 - 备注"，紧跟《歌名》的那段才是歌手。
        // 这一步很关键：「【Hi-Res无损音质】｜《晴天》- 周杰伦」的 UP 主是搬运号，
        // 用它当歌手会一直匹配到同名翻唱。
        String fromTitle = artistFromTitle(rawTitle);
        if (fromTitle.length() > 0) {
            return fromTitle;
        }
        return a;
    }

    /** 在中括号剥掉后的标题里，找紧挨着歌名的那一段当歌手。 */
    private static String artistFromTitle(String raw) {
        if (raw == null || raw.length() == 0) {
            return "";
        }
        // 先把与歌名无关的方括号段抹掉，避免把噪声段当歌手
        String t = raw.replaceAll("[【\\[][^】\\]]*[】\\]]", " ");
        String[] parts = t.split("\\s*[-–—|｜/、·]\\s*");
        if (parts.length < 2) {
            return "";
        }
        // 1) 先定位「哪一段是歌名」：书名号里的一定是，否则取最短的干净段
        int at = -1;
        java.util.regex.Matcher book = java.util.regex.Pattern
                .compile("[《<]([^》>]{1,40})[》>]").matcher(t);
        if (book.find()) {
            String sn = norm(book.group(1));
            for (int i = 0; i < parts.length; i++) {
                if (sn.length() > 0 && norm(parts[i]).contains(sn)) {
                    at = i;
                    break;
                }
            }
        }
        // 2) 歌名后面那段优先；若歌名在末尾，则取它前面那段
        for (int k = at + 1; at >= 0 && k < parts.length && k <= at + 2; k++) {
            String c = tidy(parts[k]);
            if (plausibleArtist(c)) {
                return c;
            }
        }
        for (int k = at - 1; at > 0 && k >= 0 && k >= at - 2; k--) {
            String c = tidy(parts[k]);
            if (plausibleArtist(c)) {
                return c;
            }
        }
        return "";
    }

    private static boolean plausibleArtist(String c) {
        if (c == null) {
            return false;
        }
        String s = c.trim();
        if (s.length() < 2 || s.length() > 20) {
            return false;
        }
        if (isNoiseOnly(s)) {
            return false;
        }
        // 明显是备注/口号，不是人名
        String low = s.toLowerCase();
        String[] no = {"故事", "歌词", "完整", "无损", "音质", "高音", "第", "期", "集",
                "推荐", "必听", "好听", "经典", "循环", "分享", "下载", "在线", "原版"};
        for (String w : no) {
            if (low.contains(w)) {
                return false;
            }
        }
        return true;
    }

    // ------------------------------------------------------------ QQ 音乐

    private static final String QQ_REF = "https://y.qq.com/";

    private static List<Song> searchQQ(String keyword, int limit) {
        List<Song> out = new ArrayList<Song>();
        if (keyword == null || keyword.trim().length() == 0) {
            return out;
        }
        try {
            String url = "https://c.y.qq.com/splcloud/fcgi-bin/smartbox_new.fcg"
                    + "?format=json&key=" + enc(keyword);
            JSONObject d = new JSONObject(fetch(url, QQ_REF));
            JSONObject songs = d.optJSONObject("data");
            if (songs == null) {
                return out;
            }
            JSONArray list = songs.optJSONObject("song") == null ? null
                    : songs.optJSONObject("song").optJSONArray("itemlist");
            if (list == null) {
                return out;
            }
            for (int i = 0; i < list.length() && i < limit; i++) {
                JSONObject o = list.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                Song s = new Song();
                s.songMid = o.optString("mid", "");
                s.name = o.optString("name", "");
                s.singers = o.optString("singer", "");
                if (s.songMid.length() == 0 || s.name.length() == 0) {
                    continue;
                }
                out.add(s);
            }
        } catch (Throwable t) {
            Log.w(TAG, "searchQQ \"" + keyword + "\" 失败: " + t);
        }
        return out;
    }

    /** 补专辑 mid 与真实时长。失败时保持原样，不影响已有分数。 */
    private static void detailQQ(Song s) {
        try {
            String url = "https://c.y.qq.com/v8/fcg-bin/fcg_play_single_song.fcg"
                    + "?songmid=" + enc(s.songMid) + "&format=json";
            JSONObject d = new JSONObject(fetch(url, QQ_REF));
            JSONArray arr = d.optJSONArray("data");
            if (arr == null || arr.length() == 0) {
                return;
            }
            JSONObject o = arr.optJSONObject(0);
            if (o == null) {
                return;
            }
            JSONObject album = o.optJSONObject("album");
            if (album != null) {
                s.albumMid = album.optString("mid", "");
                s.albumName = album.optString("name", "");
            }
            int iv = o.optInt("interval", 0);
            if (iv > 0) {
                s.interval = iv;
            }
            JSONArray singers = o.optJSONArray("singer");
            if (singers != null && singers.length() > 0) {
                StringBuilder sb = new StringBuilder();
                for (int i = 0; i < singers.length(); i++) {
                    JSONObject so = singers.optJSONObject(i);
                    if (so == null) {
                        continue;
                    }
                    if (sb.length() > 0) {
                        sb.append('/');
                    }
                    sb.append(so.optString("name", ""));
                }
                if (sb.length() > 0) {
                    s.singers = sb.toString();
                }
            }
        } catch (Throwable t) {
            Log.w(TAG, "detailQQ " + s.songMid + " 失败: " + t);
        }
    }

    /** 封面地址（500x500）。albumMid 为空返回 null。 */
    public static String coverUrl(String albumMid) {
        if (albumMid == null || albumMid.length() == 0) {
            return null;
        }
        return "https://y.gtimg.cn/music/photo_new/T002R500x500M000" + albumMid + ".jpg";
    }

    /** QQ 歌词；取不到返回空串。 */
    public static String lyricQQ(String songMid) {
        if (songMid == null || songMid.length() == 0) {
            return "";
        }
        try {
            String url = "https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg"
                    + "?songmid=" + enc(songMid) + "&format=json&nobase64=1&g_tk=5381";
            JSONObject d = new JSONObject(fetch(url, QQ_REF));
            String ly = d.optString("lyric", "");
            return ly == null ? "" : ly;
        } catch (Throwable t) {
            Log.w(TAG, "lyricQQ " + songMid + " 失败: " + t);
            return "";
        }
    }

    // ------------------------------------------------------------ 网易云（歌词兜底）

    private static final String NE_REF = "https://music.163.com/";

    /**
     * 网易云歌词兜底。QQ 没有版权时（如周杰伦原版）走这里。
     * 仍然要用歌名+歌手+时长挑，不能拿第一条。
     */
    public static String lyricNetease(String title, String artist, int durationSec) {
        try {
            String kw = title == null ? "" : title.trim();
            if (kw.length() == 0) {
                return "";
            }
            if (artist != null && artist.trim().length() > 0) {
                kw = kw + " " + artist.trim();
            }
            String url = "https://music.163.com/api/search/get/web?s=" + enc(kw)
                    + "&type=1&limit=15&offset=0";
            JSONObject d = new JSONObject(fetch(url, NE_REF));
            JSONObject res = d.optJSONObject("result");
            if (res == null) {
                return "";
            }
            JSONArray songs = res.optJSONArray("songs");
            if (songs == null || songs.length() == 0) {
                return "";
            }
            long bestId = 0;
            double bestScore = -1e9;
            for (int i = 0; i < songs.length(); i++) {
                JSONObject o = songs.optJSONObject(i);
                if (o == null) {
                    continue;
                }
                String nm = o.optString("name", "");
                StringBuilder ar = new StringBuilder();
                JSONArray artists = o.optJSONArray("artists");
                if (artists != null) {
                    for (int j = 0; j < artists.length(); j++) {
                        JSONObject ao = artists.optJSONObject(j);
                        if (ao == null) {
                            continue;
                        }
                        if (ar.length() > 0) {
                            ar.append('/');
                        }
                        ar.append(ao.optString("name", ""));
                    }
                }
                int dur = o.optInt("duration", 0) / 1000;
                Song s = new Song();
                s.name = nm;
                s.singers = ar.toString();
                s.interval = dur;
                double sc = score(s, title, artist, durationSec);
                if (sc > bestScore) {
                    bestScore = sc;
                    bestId = o.optLong("id", 0);
                }
            }
            if (bestId <= 0 || bestScore < MIN_SCORE) {
                Log.w(TAG, "netease \"" + title + "\" 未达标 score=" + (int) bestScore);
                return "";
            }
            String lu = "https://music.163.com/api/song/lyric?id=" + bestId
                    + "&lv=1&kv=1&tv=-1";
            JSONObject ld = new JSONObject(fetch(lu, NE_REF));
            JSONObject lrc = ld.optJSONObject("lrc");
            String ly = lrc == null ? "" : lrc.optString("lyric", "");
            if (ly != null && ly.length() > 20) {
                Log.i(TAG, "netease \"" + title + "\" -> id=" + bestId
                        + " score=" + (int) bestScore + " len=" + ly.length());
                return ly;
            }
            return "";
        } catch (Throwable t) {
            Log.w(TAG, "lyricNetease \"" + title + "\" 失败: " + t);
            return "";
        }
    }

    /**
     * 取歌词：先 QQ，失败再网易云。
     * 两边都拿不到就是空串，界面显示"没有找到歌词"。
     */
    public static String lyric(String title, String artist, int durationSec, Song hint) {
        String clean = title == null ? "" : title;
        List<String> cands = titleCandidates(clean);
        String key = cands.isEmpty() ? tidy(clean) : cands.get(0);
        if (key.length() == 0) {
            key = clean;
        }
        if (hint != null && hint.songMid != null && hint.songMid.length() > 0) {
            String ly = lyricQQ(hint.songMid);
            if (ly != null && ly.length() > 20) {
                Log.i(TAG, "lyric via hint mid=" + hint.songMid + " len=" + ly.length());
                return ly;
            }
            Log.w(TAG, "hint mid=" + hint.songMid + " 没歌词，继续找");
        }
        // 没有现成 mid：单独按歌名搜一次 QQ
        for (Song s : searchQQ(key, 6)) {
            s.score = score(s, key, artist, durationSec);
            if (s.score < MIN_SCORE) {
                continue;
            }
            String ly = lyricQQ(s.songMid);
            if (ly != null && ly.length() > 20) {
                Log.i(TAG, "lyric via qq mid=" + s.songMid + " len=" + ly.length());
                return ly;
            }
        }
        // LRCLIB：开源歌词库（lrclib.net），带时间轴、免 key，
        // 放在网易云前面——网易云那套接口经常返回纯文本或干脆 403。
        String lr = lyricLrclib(key, artist, durationSec);
        if (lr != null && lr.length() > 20) {
            Log.i(TAG, "lyric via lrclib len=" + lr.length());
            return lr;
        }
        return lyricNetease(key, artist, durationSec);
    }

    /**
     * lrclib.net 的公开接口，不用 key 不用登录。
     * /api/get 命中就返回 syncedLyrics（LRC 带 [mm:ss.xx]），
     * 没有就退 plainLyrics（纯文本，解析器会当成一行）。
     */
    public static String lyricLrclib(String title, String artist, int durationSec) {
        if (title == null || title.length() == 0) {
            return "";
        }
        try {
            String q = "https://lrclib.net/api/get?track_name=" + enc(tidy(title))
                    + "&artist_name=" + enc(artist == null ? "" : tidy(artist));
            if (durationSec > 0) {
                q += "&duration=" + durationSec;
            }
            String body = fetch(q, "https://lrclib.net/");
            if (body == null || body.length() < 10) {
                return "";
            }
            JSONObject o = new JSONObject(body);
            if (!o.has("syncedLyrics") || o.isNull("syncedLyrics")) {
                return o.optString("plainLyrics", "");
            }
            String synced = o.getString("syncedLyrics");
            return synced == null ? "" : synced;
        } catch (Throwable t) {
            Log.w(TAG, "lyricLrclib \"" + title + "\" 失败: " + t);
            return "";
        }
    }

    // ------------------------------------------------------------ 网络

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (UnsupportedEncodingException e) {
            return "";
        }
    }

    private static String fetch(String url, String referer) throws Exception {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(10000);
            c.setRequestProperty("User-Agent", Net.UA);
            c.setRequestProperty("Referer", referer);
            c.setRequestProperty("Accept", "*/*");
            c.setInstanceFollowRedirects(true);
            int code = c.getResponseCode();
            if (code != 200) {
                throw new Exception("HTTP " + code);
            }
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bo.write(buf, 0, n);
                if (bo.size() > 2 * 1024 * 1024) {
                    break;
                }
            }
            in.close();
            return new String(bo.toByteArray(), "UTF-8");
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }

    /** 拉封面图字节，失败返回 null。 */
    public static byte[] coverBytes(String albumMid) {
        String u = coverUrl(albumMid);
        if (u == null) {
            return null;
        }
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(u).openConnection();
            c.setConnectTimeout(6000);
            c.setReadTimeout(8000);
            c.setRequestProperty("User-Agent", Net.UA);
            c.setRequestProperty("Referer", QQ_REF);
            if (c.getResponseCode() != 200) {
                return null;
            }
            InputStream in = c.getInputStream();
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            byte[] buf = new byte[8192];
            int n;
            while ((n = in.read(buf)) > 0) {
                bo.write(buf, 0, n);
                if (bo.size() > 6 * 1024 * 1024) {
                    break;
                }
            }
            in.close();
            byte[] b = bo.toByteArray();
            return b.length > 512 ? b : null;
        } catch (Throwable t) {
            return null;
        } finally {
            if (c != null) {
                c.disconnect();
            }
        }
    }
}
