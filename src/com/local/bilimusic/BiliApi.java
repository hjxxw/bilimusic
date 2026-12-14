package com.local.bilimusic;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** B 站接口封装：Cookie 预热、搜索、取 cid、取音频流地址。 */
public final class BiliApi {

    private static boolean primed = false;

    private BiliApi() {
    }

    /** 首次访问需要拿 buvid3 / b_3 / b_4，否则接口返回 412。 */
    public static synchronized void prime() {
        if (primed) {
            return;
        }
        try {
            Map<String, String> h = new HashMap<String, String>();
            h.put("User-Agent", Net.UA);
            h.put("Referer", "https://www.bilibili.com/");
            Net.getFull("https://www.bilibili.com/", h, true, 12000, 15000);

            Net.Resp spi = Net.getFull("https://api.bilibili.com/x/frontend/finger/spi",
                    h, true, 12000, 15000);
            JSONObject o = new JSONObject(spi.text());
            if (o.optInt("code", -1) == 0) {
                JSONObject d = o.optJSONObject("data");
                if (d != null) {
                    String b3 = d.optString("b_3", "");
                    String b4 = d.optString("b_4", "");
                    if (b3.length() > 0) {
                        Net.COOKIES.put("buvid3", b3);
                    }
                    if (b4.length() > 0) {
                        Net.COOKIES.put("buvid4", b4);
                    }
                }
            }
            Net.COOKIES.put("b_nut", String.valueOf(System.currentTimeMillis() / 1000));
            primed = true;
        } catch (Throwable ignored) {
        }
    }

    public static class ApiError extends Exception {
        public ApiError(String m) {
            super(m);
        }
    }

    private static JSONObject data(String url) throws Exception {
        prime();
        Net.Resp r = Net.get(url);
        if (r.code == 412) {
            primed = false;
            prime();
            r = Net.get(url);
        }
        if (!r.ok()) {
            throw new ApiError("网络错误 HTTP " + r.code);
        }
        String t = r.text().trim();
        if (t.length() == 0 || t.charAt(0) != '{') {
            throw new ApiError("接口返回异常");
        }
        JSONObject o = new JSONObject(t);
        int code = o.optInt("code", -1);
        if (code != 0) {
            throw new ApiError("接口错误 " + code + " " + o.optString("message", ""));
        }
        return o;
    }

    /** 关键词搜索视频。 */
    public static List<VideoItem> search(String keyword, int page) throws Exception {
        String kw = java.net.URLEncoder.encode(keyword, "UTF-8");
        String url = "https://api.bilibili.com/x/web-interface/search/type"
                + "?search_type=video&keyword=" + kw + "&page=" + page;
        JSONObject o = data(url);
        JSONObject d = o.optJSONObject("data");
        List<VideoItem> out = new ArrayList<VideoItem>();
        if (d == null) {
            return out;
        }
        JSONArray arr = d.optJSONArray("result");
        if (arr == null) {
            return out;
        }
        for (int i = 0; i < arr.length(); i++) {
            JSONObject it = arr.optJSONObject(i);
            if (it == null) {
                continue;
            }
            VideoItem v = VideoItem.fromSearch(it);
            if (v.bvid.length() == 0) {
                continue;
            }
            out.add(v);
        }
        return out;
    }

    /** 从各种 B 站链接 / BV 号里提取 bvid。短链（b23.tv）会联网展开。 */
    public static String parseBvid(String input) {
        if (input == null) {
            return null;
        }
        String s = input.trim();
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile("BV[0-9A-Za-z]{10}").matcher(s);
        if (m.find()) {
            return m.group();
        }
        m = java.util.regex.Pattern.compile("(?:^|/)(?:av|AV)(\\d+)").matcher(s);
        if (m.find()) {
            return "av" + m.group(1);
        }
        if (s.matches("\\d{5,}")) {
            return "av" + s;
        }
        return null;
    }

    /**
     * 分享出来的多是 b23.tv 短链，里面没有 BV 号，需要跟一次跳转。
     * 拿到最终地址后再用 parseBvid 抠。
     */
    public static String resolveShortLink(String input) {
        if (input == null) {
            return null;
        }
        String s = input.trim();
        String direct = parseBvid(s);
        if (direct != null) {
            return direct;
        }
        java.util.regex.Matcher m =
                java.util.regex.Pattern.compile("https?://(?:b23\\.tv|bili2233\\.cn)/\\S+")
                        .matcher(s);
        if (!m.find()) {
            return null;
        }
        String url = m.group().replaceAll("[,，。、;；)）】\"'<>]+$", "");
        try {
            prime();
            // 短链会 302 到 /video/BVxxx/...，follow=false 才能看到 Location
            Net.Resp r = Net.getFull(url, mediaHeaders(), false, 12000, 12000);
            if (r.location != null) {
                String bv = parseBvid(r.location);
                if (bv != null) {
                    return bv;
                }
                // 有的跳两层
                Net.Resp r2 = Net.getFull(r.location, mediaHeaders(), false, 12000, 12000);
                if (r2.location != null) {
                    String bv2 = parseBvid(r2.location);
                    if (bv2 != null) {
                        return bv2;
                    }
                }
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    /** 取视频信息（含 cid）。bvid 可以是 BV 号或 av 号。 */
    public static VideoItem detail(String bvid) throws Exception {
        String q = bvid.startsWith("av")
                ? "aid=" + bvid.substring(2)
                : "bvid=" + bvid;
        JSONObject o = data("https://api.bilibili.com/x/web-interface/view?" + q);
        JSONObject d = o.optJSONObject("data");
        if (d == null) {
            throw new ApiError("视频信息为空");
        }
        VideoItem v = new VideoItem();
        v.bvid = d.optString("bvid", bvid);
        v.title = VideoItem.clean(d.optString("title", ""));
        v.author = VideoItem.clean(d.optString("owner", ""));
        JSONObject owner = d.optJSONObject("owner");
        if (owner != null) {
            v.author = VideoItem.clean(owner.optString("name", ""));
        }
        v.pic = VideoItem.normalizePic(d.optString("pic", ""));
        v.durationSec = d.optInt("duration", 0);
        JSONArray pages = d.optJSONArray("pages");
        if (pages != null && pages.length() > 0) {
            JSONObject p0 = pages.optJSONObject(0);
            if (p0 != null) {
                v.cid = p0.optLong("cid", 0);
            }
        }
        if (v.cid == 0) {
            v.cid = d.optLong("cid", 0);
        }
        if (v.cid == 0) {
            throw new ApiError("拿不到 cid");
        }
        return v;
    }

    public static class AudioStream {
        public String url = "";
        public List<String> backups = new ArrayList<String>();
        public int bandwidth = 0;
        public int audioId = 0;
        public String codecs = "";
    }

    /**
     * 取最高音质的 dash 音频流；若 dash 为空则回退到 durl 渐进流。
     */
    public static AudioStream audio(VideoItem v) throws Exception {
        String url = "https://api.bilibili.com/x/player/playurl?bvid=" + v.bvid
                + "&cid=" + v.cid + "&fnval=4048&fourk=1";
        JSONObject o = data(url);
        JSONObject d = o.optJSONObject("data");
        if (d == null) {
            throw new ApiError("播放地址为空");
        }
        JSONObject dash = d.optJSONObject("dash");
        AudioStream best = null;
        if (dash != null) {
            JSONArray audios = dash.optJSONArray("audio");
            if (audios != null) {
                for (int i = 0; i < audios.length(); i++) {
                    JSONObject a = audios.optJSONObject(i);
                    if (a == null) {
                        continue;
                    }
                    AudioStream s = new AudioStream();
                    s.url = a.optString("baseUrl", a.optString("base_url", ""));
                    s.audioId = a.optInt("id", 0);
                    s.bandwidth = a.optInt("bandwidth", 0);
                    s.codecs = a.optString("codecs", "");
                    JSONArray bu = a.optJSONArray("backupUrl");
                    if (bu == null) {
                        bu = a.optJSONArray("backup_url");
                    }
                    if (bu != null) {
                        for (int j = 0; j < bu.length(); j++) {
                            String u = bu.optString(j, "");
                            if (u.length() > 0) {
                                s.backups.add(u);
                            }
                        }
                    }
                    if (s.url.length() == 0) {
                        continue;
                    }
                    if (best == null || s.bandwidth > best.bandwidth) {
                        best = s;
                    }
                }
            }
        }
        if (best != null) {
            return best;
        }
        // 回退：durl 渐进流
        JSONArray durl = d.optJSONArray("durl");
        if (durl != null && durl.length() > 0) {
            JSONObject u0 = durl.optJSONObject(0);
            if (u0 != null) {
                AudioStream s = new AudioStream();
                s.url = u0.optString("url", "");
                JSONArray bu = u0.optJSONArray("backup_url");
                if (bu != null) {
                    for (int j = 0; j < bu.length(); j++) {
                        String u = bu.optString(j, "");
                        if (u.length() > 0) {
                            s.backups.add(u);
                        }
                    }
                }
                if (s.url.length() > 0) {
                    return s;
                }
            }
        }
        throw new ApiError("没有可用音频流");
    }

    /** 媒体下载需要 Referer / Origin，否则 403。Range 由调用方按需设置。 */
    public static Map<String, String> mediaHeaders() {
        Map<String, String> h = new HashMap<String, String>();
        h.put("User-Agent", Net.UA);
        h.put("Referer", "https://www.bilibili.com/");
        h.put("Origin", "https://www.bilibili.com");
        h.put("Accept", "*/*");
        return h;
    }
}
