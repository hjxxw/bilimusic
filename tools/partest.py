# -*- coding: utf-8 -*-
"""宿主机复现：取 B 站音频 URL，比较「整包下载」与「6 段并行 Range 下载」的 SHA-256。"""
import hashlib
import json
import sys
import threading
import urllib.request

UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/120.0 Safari/537.36")
BV = sys.argv[1] if len(sys.argv) > 1 else "BV1BZbSzZEGT"
HDR = {"User-Agent": UA, "Referer": "https://www.bilibili.com"}


def get(url, extra=None):
    h = dict(HDR)
    if extra:
        h.update(extra)
    req = urllib.request.Request(url, headers=h)
    with urllib.request.urlopen(req, timeout=20) as r:
        return r.read(), dict(r.headers)


def audio_url(bv):
    d = json.loads(get("https://api.bilibili.com/x/web-interface/view?bvid=" + bv)[0])
    cid = d["data"]["cid"]
    u = ("https://api.bilibili.com/x/player/playurl?bvid=%s&cid=%s"
         "&fnval=4048&fourk=1&fnver=0" % (bv, cid))
    j = json.loads(get(u)[0])
    dash = j["data"].get("dash", {})
    au = dash.get("audio") or []
    if not au:
        print("no dash audio:", json.dumps(j)[:300])
        return None
    au.sort(key=lambda x: x.get("bandwidth", 0), reverse=True)
    for a in au:
        print("audio id=%s bw=%s codec=%s" % (a["id"], a["bandwidth"], a.get("codecs")))
    return au[0]["baseUrl"]


url = audio_url(BV)
if not url:
    sys.exit(1)
print("url host:", url.split("/")[2])

full, hdrs = get(url)
print("full len:", len(full), "cr:", hdrs.get("Content-Range"),
      "ar:", hdrs.get("Accept-Ranges"))
open("out/par_full.m4s", "wb").write(full)

# 探测长度
_, h2 = get(url, {"Range": "bytes=0-0"})
cr = h2.get("Content-Range", "")
total = int(cr.split("/")[-1]) if "/" in cr else len(full)
print("probe total:", total, "matches full:", total == len(full))

N = 6
unit = total // N
parts = [None] * N
errs = [None] * N


def work(i):
    a = unit * i
    b = total - 1 if i == N - 1 else unit * (i + 1) - 1
    try:
        body, hh = get(url, {"Range": "bytes=%d-%d" % (a, b),
                             "Accept-Encoding": "identity"})
        parts[i] = body
        print("  seg%d %d-%d got=%d want=%d code_cr=%s"
              % (i, a, b, len(body), b - a + 1, hh.get("Content-Range")))
    except Exception as e:
        errs[i] = e


ts = [threading.Thread(target=work, args=(i,)) for i in range(N)]
for t in ts:
    t.start()
for t in ts:
    t.join()

if any(errs):
    print("errors:", errs)
    sys.exit(1)
joined = b"".join(parts)
open("out/par_join.m4s", "wb").write(joined)
print("joined len:", len(joined))
h1 = hashlib.sha256(full).hexdigest()
h2 = hashlib.sha256(joined).hexdigest()
print("sha full :", h1)
print("sha join :", h2)
print("IDENTICAL" if h1 == h2 else "DIFFERENT")
if h1 != h2:
    for i in range(min(len(full), len(joined))):
        if full[i] != joined[i]:
            print("first diff at byte", i, full[i], joined[i])
            break
