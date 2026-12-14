# -*- coding: utf-8 -*-
"""把 QQ 专辑封面和播放页唱片标签区域的平均色做对比。"""
import io
import sys
import urllib.request

from PIL import Image

UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/120.0 Safari/537.36")
REF = "https://y.qq.com/"

for album in ["000MkMni19ClKG", "0036XVtV4VvtcX"]:
    url = "https://y.gtimg.cn/music/photo_new/T002R500x500M000%s.jpg" % album
    try:
        req = urllib.request.Request(url, headers={"User-Agent": UA, "Referer": REF})
        data = urllib.request.urlopen(req, timeout=15).read()
    except Exception as e:
        print(album, "FAIL", e)
        continue
    io.open("out/cov_%s.jpg" % album, "wb").write(data)
    im = Image.open(io.BytesIO(data)).convert("RGB")
    px = list(im.resize((60, 60)).getdata())
    n = len(px)
    avg = tuple(sum(p[i] for p in px) // n for i in range(3))
    print("%s  bytes=%-7d size=%s avg=%s" % (album, len(data), im.size, avg))
