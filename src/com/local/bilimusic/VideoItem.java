package com.local.bilimusic;

import org.json.JSONObject;

/** 一条音乐（对应 B 站一个视频）。 */
public class VideoItem {

    public String bvid = "";
    public String title = "";
    public String author = "";
    public String pic = "";
    public int durationSec = 0;
    public long cid = 0;
    public long addedAt = 0;

    public static VideoItem fromSearch(JSONObject o) {
        VideoItem v = new VideoItem();
        v.bvid = o.optString("bvid", "");
        v.title = clean(o.optString("title", ""));
        v.author = clean(o.optString("author", ""));
        v.pic = normalizePic(o.optString("pic", ""));
        v.durationSec = parseDuration(o.optString("duration", "0:00"));
        return v;
    }

    public JSONObject toJson() {
        JSONObject o = new JSONObject();
        try {
            o.put("bvid", bvid);
            o.put("title", title);
            o.put("author", author);
            o.put("pic", pic);
            o.put("duration", durationSec);
            o.put("cid", cid);
            o.put("addedAt", addedAt);
        } catch (Exception ignored) {
        }
        return o;
    }

    public static VideoItem fromJson(JSONObject o) {
        VideoItem v = new VideoItem();
        v.bvid = o.optString("bvid", "");
        v.title = o.optString("title", "");
        v.author = o.optString("author", "");
        v.pic = o.optString("pic", "");
        v.durationSec = o.optInt("duration", 0);
        v.cid = o.optLong("cid", 0);
        v.addedAt = o.optLong("addedAt", 0);
        return v;
    }

    /** 去掉 B 站搜索结果的 <em> 高亮和 HTML 实体。 */
    public static String clean(String s) {
        if (s == null) {
            return "";
        }
        s = s.replaceAll("<[^>]+>", "");
        s = s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
                .replace("&quot;", "\"").replace("&#39;", "'").replace("&nbsp;", " ")
                .replace("&apos;", "'");
        // B 站标题里带大量数字实体（𝐇𝐢-𝐑𝐞𝐬 这类样式字母会变成 &#119815;），
        // 不解码就整串显示成码点
        s = decodeEntities(s);
        return s.trim();
    }

    /** 把 &#123; / &#x1F600; 形式的实体换成真字符。 */
    private static String decodeEntities(String s) {
        if (s.indexOf("&#") < 0) {
            return s;
        }
        StringBuilder out = new StringBuilder(s.length());
        int i = 0;
        while (i < s.length()) {
            char c = s.charAt(i);
            if (c == '&' && i + 2 < s.length() && s.charAt(i + 1) == '#') {
                int j = i + 2;
                boolean hex = j < s.length()
                        && (s.charAt(j) == 'x' || s.charAt(j) == 'X');
                if (hex) {
                    j++;
                }
                int start = j;
                while (j < s.length() && j - start < 8
                        && (hex ? isHex(s.charAt(j)) : isDigit(s.charAt(j)))) {
                    j++;
                }
                if (j > start && j < s.length() && s.charAt(j) == ';') {
                    int cp;
                    try {
                        cp = Integer.parseInt(s.substring(start, j), hex ? 16 : 10);
                    } catch (NumberFormatException e) {
                        cp = -1;
                    }
                    if (cp > 0 && cp <= 0x10FFFF) {
                        out.appendCodePoint(cp);
                        i = j + 1;
                        continue;
                    }
                }
            }
            out.append(c);
            i++;
        }
        return out.toString();
    }

    private static boolean isDigit(char c) {
        return c >= '0' && c <= '9';
    }

    private static boolean isHex(char c) {
        return isDigit(c) || (c >= 'a' && c <= 'f') || (c >= 'A' && c <= 'F');
    }

    public static String normalizePic(String p) {
        if (p == null) {
            return "";
        }
        if (p.startsWith("//")) {
            return "https:" + p;
        }
        if (p.startsWith("http://")) {
            return "https://" + p.substring(7);
        }
        return p;
    }

    public static int parseDuration(String d) {
        if (d == null) {
            return 0;
        }
        d = d.trim();
        int total = 0;
        for (String part : d.split(":")) {
            try {
                total = total * 60 + Integer.parseInt(part.trim());
            } catch (Exception e) {
                return total;
            }
        }
        return total;
    }

    public String durationText() {
        int s = durationSec;
        if (s <= 0) {
            return "--:--";
        }
        int h = s / 3600, m = (s % 3600) / 60, sec = s % 60;
        if (h > 0) {
            return String.format("%d:%02d:%02d", h, m, sec);
        }
        return String.format("%02d:%02d", m, sec);
    }

    public String fileName() {
        String t = title.replaceAll("[\\\\/:*?\"<>|\\r\\n\\t]", "_").trim();
        if (t.length() == 0) {
            t = bvid;
        }
        if (t.length() > 80) {
            t = t.substring(0, 80);
        }
        return t;
    }
}
