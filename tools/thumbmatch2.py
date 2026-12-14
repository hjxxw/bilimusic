"""精确扫描列表封面缩略图位置并比对 QQ 官方封面。"""
import io, sys, os, urllib.request
from PIL import Image

OUT = r"C:\Users\ASUS\Documents\deepseek-harness\default-workspace\bilimusic\screenshots"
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


def qq(a, s=300):
    u = f"https://y.gtimg.cn/music/photo_new/T002R{s}x{s}M000{a}.jpg"
    with urllib.request.urlopen(urllib.request.Request(u, headers=H), timeout=20) as r:
        return Image.open(io.BytesIO(r.read())).convert("RGB")


def main():
    name = sys.argv[1] if len(sys.argv) > 1 else "l1.png"
    im = Image.open(os.path.join(OUT, name)).convert("RGB")
    ref = hist(qq("002427t60qR8FC"))
    bad = hist(qq("0040F7CK2GiAfN"))
    best = None
    for w in (140, 150, 160, 170, 180, 190, 200):
        for x in (60, 70, 80, 90, 100, 110, 120):
            for y in (735, 745, 755, 765, 775, 785, 795):
                if x + w > im.size[0] or y + w > im.size[1]:
                    continue
                c = im.crop((x, y, x + w, y + w))
                d = chi2(hist(c), ref)
                db = chi2(hist(c), bad)
                if best is None or d < best[0]:
                    best = (d, db, w, x, y)
    print(f"最佳: w={best[2]} at ({best[3]},{best[4]})  正确χ²={best[0]:.3f} 错误χ²={best[1]:.3f} 比值={best[0]/max(best[1],1e-9):.3f}")
    print("结论:", "QQ 官方封面" if best[0] < best[1] * 0.5 else "不确定")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    main()
