# -*- coding: utf-8 -*-
"""看 B 站详情接口里 title 的原始字节形态。"""
import json
import urllib.request

UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/120.0 Safari/537.36")


def get(url):
    req = urllib.request.Request(url, headers={
        "User-Agent": UA, "Referer": "https://www.bilibili.com"})
    with urllib.request.urlopen(req, timeout=15) as r:
        return r.read()


raw = get("https://api.bilibili.com/x/web-interface/view?bvid=BV1BZbSzZEGT")
d = json.loads(raw.decode("utf-8", "replace"))
t = d["data"]["title"]
print("repr:", repr(t))
print("ascii:", t.encode("unicode_escape").decode())
