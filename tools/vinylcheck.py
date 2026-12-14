"""检查唱片区域：封面是否真的画上了（不是空白/纯黑）。"""
import subprocess, sys, os
from PIL import Image

ADB = r"D:\AndroidEnv\sdk\platform-tools\adb.exe"
OUT = r"C:\Users\ASUS\Documents\deepseek-harness\default-workspace\bilimusic\screenshots"


def grab(name):
    subprocess.run([ADB, "shell", "screencap", "-p", "/sdcard/_s.png"], capture_output=True)
    dst = os.path.join(OUT, name)
    subprocess.run([ADB, "pull", "/sdcard/_s.png", dst], capture_output=True)
    return dst


def report(path, cx, cy):
    im = Image.open(path).convert("RGB")
    w, h = im.size
    print(f"{os.path.basename(path)}  {w}x{h}  probe centre ({cx},{cy})")

    # 沿半径方向采样，找出唱片外缘
    for rad in (40, 70, 100, 130, 160, 200, 260, 320, 380, 420):
        r, g, b = im.getpixel((cx + rad, cy))
        print(f"  r={rad:<4} -> ({r:3},{g:3},{b:3})")

    # 封面圆内（半径 120）的颜色多样性：真封面应该色彩丰富
    cols = set()
    for dy in range(-120, 121, 8):
        for dx in range(-120, 121, 8):
            if dx * dx + dy * dy > 120 * 120:
                continue
            cols.add(im.getpixel((cx + dx, cy + dy)))
    print(f"  封面圆内不同颜色数: {len(cols)}")
    sat = 0
    for c in cols:
        mx, mn = max(c), min(c)
        if mx > 60 and (mx - mn) > 40:
            sat += 1
    print(f"  其中高饱和色: {sat}")

    # 唱片盘面（半径 200~300 的环）应当接近纯黑灰
    dark = 0
    tot = 0
    for dy in range(-300, 301, 10):
        for dx in range(-300, 301, 10):
            d2 = dx * dx + dy * dy
            if d2 < 200 * 200 or d2 > 300 * 300:
                continue
            tot += 1
            r, g, b = im.getpixel((cx + dx, cy + dy))
            if r < 60 and g < 60 and b < 70:
                dark += 1
    print(f"  盘面环内暗像素: {100.0 * dark / max(tot,1):.0f}%")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    name = sys.argv[1] if len(sys.argv) > 1 else "v1.png"
    cx = int(sys.argv[2]) if len(sys.argv) > 2 else 540
    cy = int(sys.argv[3]) if len(sys.argv) > 3 else 930
    report(grab(name), cx, cy)
