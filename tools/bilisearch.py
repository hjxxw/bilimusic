import http.cookiejar
import json
import sys
import urllib.parse
import urllib.request

UA = ("Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 "
      "(KHTML, like Gecko) Chrome/120.0 Safari/537.36")
kw = sys.argv[1] if len(sys.argv) > 1 else "晴天"

cj = http.cookiejar.CookieJar()
op = urllib.request.build_opener(urllib.request.HTTPCookieProcessor(cj))
op.addheaders = [("User-Agent", UA), ("Referer", "https://www.bilibili.com/"),
                 ("Accept", "application/json, text/plain, */*"),
                 ("Accept-Language", "zh-CN,zh;q=0.9")]

# 1) 首页 + spi，拿 buvid3/buvid4/nav cookie
for u in ("https://www.bilibili.com",
          "https://api.bilibili.com/x/frontend/finger/spi"):
    try:
        op.open(u, timeout=20).read()
    except Exception as e:
        print("prime fail", u, e)

q = urllib.parse.urlencode({
    "search_type": "video",
    "keyword": kw,
    "page": 1,
    "page_size": 20,
})
url = "https://api.bilibili.com/x/web-interface/search/type?" + q
try:
    raw = op.open(url, timeout=25).read()
    data = json.loads(raw.decode("utf-8"))
except Exception as e:
    print("FETCH FAIL", e)
    raise SystemExit(1)

print("code", data.get("code"), data.get("message"))
res = data.get("data", {}).get("result") or []
for i, it in enumerate(res[:12], 1):
    t = it.get("title", "").replace('<em class="keyword">', "").replace("</em>", "")
    print("%2d  %-12s %6s  %-16s  %s" % (
        i, it.get("bvid", ""), it.get("duration", ""),
        it.get("author", "")[:16], t[:60]))
