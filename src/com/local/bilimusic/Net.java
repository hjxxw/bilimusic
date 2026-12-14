package com.local.bilimusic;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.nio.charset.Charset;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.zip.GZIPInputStream;

/** 极简 HTTP 客户端：统一 UA、Cookie 管理、gzip 解压、重定向控制。 */
public final class Net {

    public static final String UA =
            "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
                    + "(KHTML, like Gecko) Chrome/122.0.0.0 Safari/537.36";

    public static final Charset UTF8 = Charset.forName("UTF-8");

    public static final Map<String, String> COOKIES = new HashMap<String, String>();

    public static class Resp {
        public int code;
        public byte[] body = new byte[0];
        public String location;
        public String contentType = "";
        public long contentLength = -1;
        public Map<String, List<String>> headers;

        public String text() {
            return new String(body, UTF8);
        }

        public boolean ok() {
            return code >= 200 && code < 300;
        }
    }

    private Net() {
    }

    public static void absorbCookies(Map<String, List<String>> h) {
        if (h == null) {
            return;
        }
        for (Map.Entry<String, List<String>> e : h.entrySet()) {
            String k = e.getKey();
            if (k == null || !k.equalsIgnoreCase("Set-Cookie")) {
                continue;
            }
            List<String> vs = e.getValue();
            if (vs == null) {
                continue;
            }
            for (String c : vs) {
                if (c == null) {
                    continue;
                }
                int semi = c.indexOf(';');
                String kv = semi >= 0 ? c.substring(0, semi) : c;
                int eq = kv.indexOf('=');
                if (eq <= 0) {
                    continue;
                }
                String name = kv.substring(0, eq).trim();
                String val = kv.substring(eq + 1).trim();
                if (name.length() > 0 && !name.equalsIgnoreCase("deleted")) {
                    COOKIES.put(name, val);
                }
            }
        }
    }

    public static String cookieHeader() {
        StringBuilder sb = new StringBuilder();
        for (Map.Entry<String, String> e : COOKIES.entrySet()) {
            if (sb.length() > 0) {
                sb.append("; ");
            }
            sb.append(e.getKey()).append('=').append(e.getValue());
        }
        return sb.toString();
    }

    public static Resp get(String url) throws Exception {
        Map<String, String> h = new HashMap<String, String>();
        h.put("User-Agent", UA);
        h.put("Referer", "https://www.bilibili.com/");
        return getFull(url, h, true, 15000, 20000);
    }

    public static Resp getFull(String url, Map<String, String> headers, boolean follow)
            throws Exception {
        return getFull(url, headers, follow, 15000, 25000);
    }

    public static Resp getFull(String url, Map<String, String> headers, boolean follow,
                               int connectMs, int readMs) throws Exception {
        int redirects = 0;
        String cur = url;
        while (true) {
            HttpURLConnection c = (HttpURLConnection) new URL(cur).openConnection();
            c.setConnectTimeout(connectMs);
            c.setReadTimeout(readMs);
            c.setRequestMethod("GET");
            c.setInstanceFollowRedirects(false);
            c.setRequestProperty("Accept-Encoding", "gzip");
            String cookie = cookieHeader();
            if (cookie.length() > 0) {
                c.setRequestProperty("Cookie", cookie);
            }
            if (headers != null) {
                for (Map.Entry<String, String> e : headers.entrySet()) {
                    c.setRequestProperty(e.getKey(), e.getValue());
                }
            }
            int code = c.getResponseCode();
            Resp r = new Resp();
            r.code = code;
            r.headers = c.getHeaderFields();
            r.contentType = c.getContentType() == null ? "" : c.getContentType();
            r.contentLength = c.getContentLengthLong();
            absorbCookies(c.getHeaderFields());

            if (code >= 300 && code < 400 && follow) {
                String loc = c.getHeaderField("Location");
                c.disconnect();
                if (loc == null || redirects++ > 6) {
                    r.location = loc;
                    return r;
                }
                if (loc.startsWith("/")) {
                    URL base = new URL(cur);
                    loc = base.getProtocol() + "://" + base.getHost()
                            + (base.getPort() > 0 ? ":" + base.getPort() : "") + loc;
                }
                cur = loc;
                continue;
            }
            r.location = c.getHeaderField("Location");

            InputStream in;
            try {
                in = code >= 400 ? c.getErrorStream() : c.getInputStream();
            } catch (Exception ex) {
                in = c.getErrorStream();
            }
            if (in != null) {
                if ("gzip".equalsIgnoreCase(c.getContentEncoding())) {
                    in = new GZIPInputStream(in);
                }
                r.body = readAll(in);
                try {
                    in.close();
                } catch (Exception ignored) {
                }
            }
            c.disconnect();
            return r;
        }
    }

    public static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bos = new ByteArrayOutputStream(16384);
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) {
            bos.write(buf, 0, n);
        }
        return bos.toByteArray();
    }
}
