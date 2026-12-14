# -*- coding: utf-8 -*-
"""直接验证 QQ 歌词接口对指定 songmid 返回什么。"""
import json
import sys
import urllib.parse
import urllib.request

UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/120.0 Safari/537.36")
REF = "https://y.qq.com/"


def get(url):
    req = urllib.request.Request(url, headers={"User-Agent": UA, "Referer": REF})
    with urllib.request.urlopen(req, timeout=12) as r:
        return r.read()


def lyric(songmid):
    u = ("https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg"
         "?songmid=%s&format=json&nobase64=1&g_tk=5381" % songmid)
    raw = get(u).decode("utf-8", "replace")
    print("RAW head:", raw[:200].replace("\n", " "))
    d = json.loads(raw)
    return d.get("lyric") or ""


for mid in ["0039MnYb0qxYhV", "000pgbEQ1C4Hsv"]:
    print("=" * 60)
    print("mid", mid)
    try:
        ly = lyric(mid)
        print("len", len(ly))
        print("\n".join(ly.splitlines()[:8]))
    except Exception as e:
        print("FAIL", e)
