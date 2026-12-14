import sys, time, urllib.request, urllib.parse, json
sys.stdout.reconfigure(encoding="utf-8")

H = {
    "User-Agent": "Mozilla/5.0 (Linux; Android 13) AppleWebKit/537.36 Chrome/122.0 Mobile Safari/537.36",
    "Referer": "https://y.qq.com/",
}

def timed(url, label):
    t0 = time.time()
    try:
        req = urllib.request.Request(url, headers=H)
        with urllib.request.urlopen(req, timeout=40) as r:
            b = r.read()
        dt = time.time() - t0
        print(f"{label}: {dt*1000:.0f} ms  {len(b)} bytes  http={r.status}")
        return b
    except Exception as e:
        dt = time.time() - t0
        print(f"{label}: FAILED after {dt*1000:.0f} ms  {type(e).__name__}: {e}")
        return None

kw = "宿蝶"
u1 = ("https://c.y.qq.com/soso/fcgi-bin/search_for_qq_cp?format=json&p=1&n=10&w="
      + urllib.parse.quote(kw))
b = timed(u1, "search_for_qq_cp")
if b:
    o = json.loads(b.decode("utf-8", "replace"))
    for s in (o.get("data", {}).get("song", {}).get("list") or [])[:4]:
        print("   ", s.get("songname"), "|", s.get("songmid"), "|", s.get("albummid"))

timed("https://c.y.qq.com/lyric/fcgi-bin/fcg_query_lyric_new.fcg?songmid=000cdjof4Kk5nx&format=json&nobase64=1&g_tk=5381", "lyric")
timed("https://y.gtimg.cn/music/photo_new/T002R500x500M0000040F7CK2GiAfN.jpg", "cover")
