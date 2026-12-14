import sys, json, urllib.request, urllib.parse

sys.stdout.reconfigure(encoding="utf-8")

H = {
    "User-Agent": "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/122.0 Mobile Safari/537.36",
    "Referer": "https://y.qq.com/",
    "Accept": "*/*",
}


def get(url, timeout=15):
    req = urllib.request.Request(url, headers=H)
    with urllib.request.urlopen(req, timeout=timeout) as r:
        return r.status, r.read()


def search(w, n=8):
    u = ("https://c.y.qq.com/soso/fcgi-bin/search_for_qq_cp?format=json&w="
         + urllib.parse.quote(w) + "&n=" + str(n) + "&p=1")
    st, b = get(u)
    o = json.loads(b.decode("utf-8", "replace"))
    lst = (o.get("data") or {}).get("song") or {}
    return lst.get("list") or []


def lyric(songmid):
    u = ("https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid="
         + songmid + "&format=json&nobase64=1&g_tk=5381")
    st, b = get(u)
    o = json.loads(b.decode("utf-8", "replace"))
    return o.get("retcode"), (o.get("lyric") or "")[:600]


print("=== search ===")
for s in search("Never Gonna Give You Up Rick Astley"):
    alb = s.get("albummid", "")
    print(f"  {s.get('songname')} | {s.get('songmid')} | {alb} | {s.get('interval')}s")

print("\n=== lyric for known mid ===")
for mid in ["003S9Jbj1Gpsaq", "000cdjof4Kk5nx"]:
    rc, ly = lyric(mid)
    print(f"  {mid} retcode={rc}")
    print("   ", repr(ly[:200]))
