"""检查列表行左侧的封面缩略图区域是否真的有彩色内容。"""
import subprocess, sys, os
from PIL import Image

ADB = r"D:\AndroidEnv\sdk\platform-tools\adb.exe"
OUT = r"C:\Users\ASUS\Documents\deepseek-harness\default-workspace\bilimusic\screenshots"


def grab(name="cur.png"):
    subprocess.run([ADB, "shell", "screencap", "-p", "/sdcard/_s.png"], capture_output=True)
    dst = os.path.join(OUT, name)
    subprocess.run([ADB, "pull", "/sdcard/_s.png", dst], capture_output=True)
    return Image.open(dst).convert("RGB")


def region_stats(im, x1, y1, x2, y2, label):
    cols = set()
    sat = 0
    for y in range(y1, y2, 3):
        for x in range(x1, x2, 3):
            p = im.getpixel((x, y))
            cols.add(p)
            mx, mn = max(p), min(p)
            if mx > 70 and (mx - mn) > 35:
                sat += 1
    print(f"{label:<22} 颜色数={len(cols):<5} 高饱和={sat:<5}")
    return len(cols), sat


def main():
    im = grab()
    print(f"尺寸 {im.size}")
    # 封面缩略图在每行最左边
    rows = [(700, 745), (880, 925), (1060, 1105)]
    for i, (y1, y2) in enumerate(rows):
        region_stats(im, 60, y1, 250, y2, f"行{i+1} 封面区")
    print("--- 对照：纯文字区 ---")
    region_stats(im, 640, 700, 900, 745, "行1 文字区")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    main()
