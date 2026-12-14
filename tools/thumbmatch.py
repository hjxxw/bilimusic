"""定位列表封面缩略图，并用旋转不变直方图确认是 QQ 官方封面。"""
import io, sys, os, subprocess, urllib.request
from PIL import Image

ADB = r"D:\AndroidEnv\sdk\platform-tools\adb.exe"
OUT = r"C:\Users\ASUS\Documents\deepseek-harness\default-workspace\bilimusic\screenshots"
BG = (15, 17, 21)
H = {"User-Agent": "Mozilla/5.0 (Linux; Android 13) Chrome/122.0", "Referer": "https://y.qq.com/"}


def hist(im, bins=4):
    im = im.convert("RGB").resize((96, 96), Image.LANCZOS)
    h = [0] * (bins ** 3)
    n = 0
    for r, g, b in im.getdata():
        h[(r * bins // 256) * bins * bins + (g * bins // 256) * bins + (b * bins // 256)] += 1
        n += 1
    return [v / n for v in h]


def chi2(a, b):
    s = 0.0
    for x, y in zip(a, b):
        m = (x + y) / 2
        if m > 1e-6:
            s += (x - y) ** 2 / m
    return s


def qq_cover(albummid, size=300):
    url = f"https://y.gtimg.cn/music/photo_new/T002R{size}x{size}M000{albummid}.jpg"
    with urllib.request.urlopen(urllib.request.Request(url, headers=H), timeout=20) as r:
        return Image.open(io.BytesIO(r.read())).convert("RGB")


def main():
    albummid, wrongmid = sys.argv[1], sys.argv[2]
    im = Image.open(os.path.join(OUT, "l1.png")).convert("RGB")

    # 在左半边 y 600~1000 找非背景包围盒
    xs, ys = [], []
    for y in range(600, 1000, 2):
        for x in range(30, 400, 2):
            p = im.getpixel((x, y))
            if not all(abs(p[i] - BG[i]) <= 10 for i in range(3)):
                xs.append(x)
                ys.append(y)
    if not xs:
        print("没找到封面区域")
        return
    x1, x2, y1, y2 = min(xs), max(xs), min(ys), max(ys)
    print(f"封面缩略图包围盒: ({x1},{y1})-({x2},{y2})  {x2-x1}x{y2-y1}")

    crop = im.crop((x1, y1, x2 + 1, y2 + 1))
    ref, bad = qq_cover(albummid), qq_cover(wrongmid)
    d_ok, d_bad = chi2(hist(crop), hist(ref)), chi2(hist(crop), hist(bad))
    print(f"与正确专辑 χ²={d_ok:.3f}   与其它专辑 χ²={d_bad:.3f}   比值={d_ok/max(d_bad,1e-9):.3f}")
    print("结论:", "列表封面 = QQ 官方封面" if d_ok < d_bad * 0.75 else "疑似不是")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    main()
