import http.cookiejar
import json
import re
import sys
import urllib.parse
import urllib.request

UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/120.0 Safari/537.36")
cj = http.cookiejar.CookieJar()
op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cj))
op.addheaders = [("User-Agent", UA), ("Referer", "https://y.qq.com/"),
                 ("Accept", "application/json, text/plain, */*")]

TAG = re.compile(r"<[^>]+>")
EMOJI = re.compile("[" "\U0001F300-\U0001FAFF" "\u2600-\u27BF" "\uFE0F" "]")
BRACK = re.compile(r"[【\[（(][^】\]）)]*[】\]）)]")


def tidy(s):
    s = TAG.sub("", s or "")
    s = EMOJI.sub("", s)
    s = s.replace("｜", "|").replace("｜", "|")
    return s.strip()


def candidates(raw):
    t = tidy(raw)
    out = []
    # 《书名号》里通常就是歌名
    for m in re.findall(r"《([^》]{1,40})》", t):
        out.append(m.strip())
    # 去掉所有括号段后的主干
    bare = BRACK.sub(" ", t)
    for part in re.split(r"[|｜/、·\-—–~]", bare):
        p = part.strip()
        if p:
            out.append(p)
    out.append(bare.strip())
    out.append(t)
    seen, res = set(), []
    for c in out:
        c = c.strip(" -—–·|｜")
        if len(c) < 1 or c in seen:
            continue
        seen.add(c)
        res.append(c)
    return res


def smartbox(key):
    u = ("https://c.y.qq.com/splcloud/fcgi-bin/smartbox_new.fcg?format=json&key="
         + urllib.parse.quote(key))
    d = json.loads(op.open(u, timeout=20).read().decode("utf-8", "replace"))
    songs = (d.get("data") or {}).get("song") or {}
    return songs.get("itemlist") or []


raw = sys.argv[1] if len(sys.argv) > 1 else "【𝐇𝐢-𝐑𝐞𝐬无损音质】｜《晴天》- 周杰伦 -‘故事的小黄花’"
print("RAW   ", raw)
print("TIDY  ", tidy(raw))
for c in candidates(raw):
    print("  cand:", repr(c))
print()
for c in candidates(raw)[:6]:
    hits = smartbox(c)
    print("QUERY %-24s -> %d hits" % (repr(c), len(hits)))
    for h in hits[:4]:
        print("     %-14s %-20s %s" % (h.get("mid", ""), h.get("name", "")[:20],
                                       h.get("singer", "")[:24]))
