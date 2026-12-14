"""截图取色分析：验证唱片/歌词是否真的画出来了。"""
import subprocess, sys, os

ADB = r"D:\AndroidEnv\sdk\platform-tools\adb.exe"
OUT = r"C:\Users\ASUS\Documents\deepseek-harness\default-workspace\bilimusic\screenshots"


def grab(name):
    subprocess.run([ADB, "shell", "screencap", "-p", "/sdcard/_s.png"],
                   capture_output=True)
    dst = os.path.join(OUT, name)
    subprocess.run([ADB, "pull", "/sdcard/_s.png", dst], capture_output=True)
    return dst


def analyse(path):
    from PIL import Image
    im = Image.open(path).convert("RGB")
    w, h = im.size
    print(f"size {w}x{h}")
    # 唱片区域：中心横向一条带、纵向一条带
    cx, cy = w // 2, int(h * 0.42)
    print("center pixel", im.getpixel((cx, cy)))
    # 沿水平线采样，找粉色外圈 (#FB7299)
    pink = 0
    dark = 0
    for x in range(0, w):
        r, g, b = im.getpixel((x, cy))
        if abs(r - 0xFB) < 40 and abs(g - 0x72) < 45 and abs(b - 0x99) < 45:
            pink += 1
        if r < 45 and g < 45 and b < 55:
            dark += 1
    print(f"pink px on center row: {pink}   dark px: {dark}")
    # 圆形检测：统计非背景像素占中心方形比例
    box = im.crop((cx - 400, cy - 400, cx + 400, cy + 400))
    px = list(box.getdata())
    nonbg = sum(1 for r, g, b in px if not (abs(r - 0x0F) < 14 and abs(g - 0x11) < 14 and abs(b - 0x15) < 16))
    print(f"non-background in 800x800 centre: {100.0 * nonbg / len(px):.1f}%")
    # 上半/下半亮度对比（歌词行应当有亮字）
    for label, y0, y1 in (("top", 0, int(h * 0.3)), ("mid", int(h * 0.3), int(h * 0.62))):
        reg = im.crop((0, y0, w, y1))
        p = list(reg.getdata())
        bright = sum(1 for r, g, b in p if r > 190 and g > 190 and b > 190)
        print(f"{label} bright px: {bright}")
    return im


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    name = sys.argv[1] if len(sys.argv) > 1 else "n2.png"
    analyse(grab(name))
