"""精确定位截图里唱片的圆心与半径，然后再和 QQ 官方封面比对。"""
import io, sys, os, urllib.request
from PIL import Image, ImageDraw

ADB = r"D:\AndroidEnv\sdk\platform-tools\adb.exe"
OUT = r"C:\Users\ASUS\Documents\deepseek-harness\default-workspace\bilimusic\screenshots"
BG = (15, 17, 21)   # 0xFF0F1115
H = {"User-Agent": "Mozilla/5.0 (Linux; Android 13) Chrome/122.0", "Referer": "https://y.qq.com/"}


def is_bg(p, tol=12):
    return all(abs(p[i] - BG[i]) <= tol for i in range(3))


def find_disc(im):
    w, h = im.size
    # 在 25%~75% 高度里找非背景像素的包围盒
    xs, ys = [], []
    for y in range(int(h * 0.10), int(h * 0.80), 2):
        for x in range(0, w, 2):
            if not is_bg(im.getpixel((x, y))):
                xs.append(x)
                ys.append(y)
    if not xs:
        return None
    x1, x2, y1, y2 = min(xs), max(xs), min(ys), max(ys)
    cx, cy = (x1 + x2) // 2, (y1 + y2) // 2
    rad = (x2 - x1) // 2
    return cx, cy, rad, (x1, y1, x2, y2)


def sig(im, n=16):
    return list(im.convert("L").resize((n, n), Image.LANCZOS).getdata())


def dist(a, b):
    return sum(abs(x - y) for x, y in zip(a, b)) / len(a)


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
    shot = Image.open(os.path.join(OUT, "v1.png")).convert("RGB")
    d = find_disc(shot)
    print("唱片检测:", d)
    if not d:
        return
    cx, cy, rad, bbox = d
    ref = sig(qq_cover(albummid))

    # 内嵌封面约在半径 40% 处
    inner = int(rad * 0.40)
    print(f"圆心=({cx},{cy}) 盘半径={rad} 封面半径≈{inner}")

    best = None
    for r in range(int(inner * 0.75), int(inner * 1.25) + 1, 2):
        for dx in range(-12, 13, 3):
            for dy in range(-12, 13, 3):
                c = circle(shot, cx + dx, cy + dy, r)
                v = dist(sig(c), ref)
                if best is None or v < best[0]:
                    best = (v, r, dx, dy)
    print(f"最佳匹配 距离={best[0]:.2f} 半径={best[1]} 偏移=({best[2]},{best[3]})")

    ctrl = dist(sig(circle(shot, 200, 1700, inner)), ref)
    rnd = dist(sig(circle(shot, 900, 1700, inner)), ref)
    print(f"对照 A(左下背景)={ctrl:.2f}   对照 B(右下背景)={rnd:.2f}")
    ok = best[0] < min(ctrl, rnd) - 12
    print("结论:", "封面与 QQ 官方一致" if ok else "需要进一步确认")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    main()
