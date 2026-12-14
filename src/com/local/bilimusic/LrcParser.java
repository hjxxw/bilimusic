package com.local.bilimusic;

import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/** LRC 歌词解析：按时间排序，支持一行多个时间戳。 */
public final class LrcParser {

    public static class Line {
        public long timeMs;
        public String text = "";
    }

    /** [mm:ss.xx] / [mm:ss:xx] / [mm:ss] */
    private static final Pattern TS =
            Pattern.compile("\\[(\\d{1,3}):(\\d{1,2})(?:[.:](\\d{1,3}))?\\]");

    private LrcParser() {
    }

    public static List<Line> parse(String lrc) {
        List<Line> out = new ArrayList<Line>();
        if (lrc == null || lrc.length() == 0) {
            return out;
        }
        String[] rows = lrc.split("\\r?\\n");
        for (String row : rows) {
            if (row == null) {
                continue;
            }
            String line = row.trim();
            if (line.length() == 0) {
                continue;
            }
            Matcher m = TS.matcher(line);
            List<Long> times = new ArrayList<Long>();
            int end = 0;
            while (m.find()) {
                int min = parseInt(m.group(1));
                int sec = parseInt(m.group(2));
                int frac = m.group(3) == null ? 0 : parseFrac(m.group(3));
                times.add((long) min * 60000L + sec * 1000L + frac);
                end = m.end();
            }
            if (times.isEmpty()) {
                continue;   // [ti:] [ar:] 这类元信息直接跳过
            }
            String text = line.substring(end).trim();
            if (text.length() == 0) {
                continue;
            }
            for (Long t : times) {
                Line l = new Line();
                l.timeMs = t;
                l.text = text;
                out.add(l);
            }
        }
        // 按时间升序（LRC 通常是顺序的，但有多时间戳时会乱）
        java.util.Collections.sort(out, new java.util.Comparator<Line>() {
            public int compare(Line a, Line b) {
                return a.timeMs < b.timeMs ? -1 : (a.timeMs > b.timeMs ? 1 : 0);
            }
        });
        return out;
    }

    private static int parseInt(String s) {
        try {
            return Integer.parseInt(s);
        } catch (Exception e) {
            return 0;
        }
    }

    /** .xx 是百分秒，.xxx 是毫秒。 */
    private static int parseFrac(String s) {
        if (s.length() == 1) {
            return parseInt(s) * 100;
        }
        if (s.length() == 2) {
            return parseInt(s) * 10;
        }
        if (s.length() >= 3) {
            return parseInt(s.substring(0, 3));
        }
        return 0;
    }

    /** 当前时间对应的行号，没有则 -1。 */
    public static int indexAt(List<Line> lines, long ms) {
        if (lines == null || lines.isEmpty()) {
            return -1;
        }
        int lo = 0, hi = lines.size() - 1, ans = -1;
        while (lo <= hi) {
            int mid = (lo + hi) >>> 1;
            if (lines.get(mid).timeMs <= ms) {
                ans = mid;
                lo = mid + 1;
            } else {
                hi = mid - 1;
            }
        }
        return ans;
    }
}
