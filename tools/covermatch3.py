"""旋转不变的颜色直方图比对：确认唱片上贴的是 QQ 官方封面。

唱片在转，所以不能用像素位置比对；用 4x4x4 RGB 直方图 + 卡方距离。
"""
import io, sys, os, urllib.request
from PIL import Image, ImageDraw

OUT = r"C:\Users\ASUS\Documents\deepseek-harness\default-workspace\bilimusic\screenshots"
H = {"User-Agent": "Mozilla/5.0 (Linux; Android 13) Chrome/122.0", "Referer": "https://y.qq.com/"}


def hist(im, bins=4):
    im = im.convert("RGB").resize((96, 96), Image.LANCZOS)
    h = [0] * (bins ** 3)
    n = 0
    for r, g, b in im.getdata():
        i = (r * bins // 256) * bins * bins + (g * bins // 256) * bins + (b * bins // 256)
        h[i] += 1
        n += 1
    return [v / n for v in h]


def chi2(a, b):
    s = 0.0
    for x, y in zip(a, b):
        m = (x + y) / 2
        if m > 1e-6:
            s += (x - y) ** 2 / m
    return s


def circle(im, cx, cy, rad):
    size = rad * 2
    box = im.crop((cx - rad, cy - rad, cx + rad, cy + rad)).convert("RGB")
    mask = Image.new("L", (size, size), 0)
    ImageDraw.Draw(mask).ellipse((0, 0, size - 1, size - 1), fill=255)
    out = Image.new("RGB", (size, size), (0, 0, 0))
    out.paste(box, (0, 0), mask)
    return out


def qq_cover(albummid, size=500):
    url = f"https://y.gtimg.cn/music/photo_new/T002R{size}x{size}M000{albummid}.jpg"
    req = urllib.request.Request(url, headers=H)
    with urllib.request.urlopen(req, timeout=20) as r:
        return Image.open(io.BytesIO(r.read())).convert("RGB")


def main():
    albummid = sys.argv[1] if len(sys.argv) > 1 else "0040F7CK2GiAfN"
    other = sys.argv[2] if len(sys.argv) > 2 else "002427t60qR8FC"
    shot = Image.open(os.path.join(OUT, "v1.png")).convert("RGB")

    ref = qq_cover(albummid)
    wrong = qq_cover(other)
    hr, hw = hist(ref), hist(wrong)

    # 在 (540,930) 附近扫半径，找最像 QQ 封面的那块
    rows = []
    for rad in (95, 105, 112, 118, 125, 132):
        c = circle(shot, 540, 930, rad)
        d_ok = chi2(hist(c), hr)
        d_bad = chi2(hist(c), hw)
        rows.append((d_ok, d_bad, rad))
        print(f"  r={rad:<4} 与正确封面 χ²={d_ok:8.2f}   与错误封面 χ²={d_bad:8.2f}")

    rows.sort()
    best = rows[0]
    print(f"\n最佳半径 {best[2]}: χ²={best[0]:.2f}")
    print(f"判定: {'封面 = QQ 官方封面' if best[0] < best[1] * 0.75 else '疑似不同封面'}")
    print(f"（正确/错误 比值 = {best[0] / max(best[1], 1e-9):.3f}，越小越确定）")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    main()
