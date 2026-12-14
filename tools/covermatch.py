"""把截图里的封面区域和 QQ 官方封面图做相似度比对。"""
import io, sys, subprocess, os, urllib.request
from PIL import Image

ADB = r"D:\AndroidEnv\sdk\platform-tools\adb.exe"
OUT = r"C:\Users\ASUS\Documents\deepseek-harness\default-workspace\bilimusic\screenshots"
H = {
    "User-Agent": "Mozilla/5.0 (Linux; Android 13) Chrome/122.0 Mobile Safari/537.36",
    "Referer": "https://y.qq.com/",
}


def qq_cover(albummid, size=300):
    url = f"https://y.gtimg.cn/music/photo_new/T002R{size}x{size}M000{albummid}.jpg"
    req = urllib.request.Request(url, headers=H)
    with urllib.request.urlopen(req, timeout=15) as r:
        return Image.open(io.BytesIO(r.read())).convert("RGB")


def sig(im, n=8):
    """缩到 n x n 的灰度指纹。"""
    return list(im.convert("L").resize((n, n), Image.LANCZOS).getdata())


def dist(a, b):
    return sum(abs(x - y) for x, y in zip(a, b)) / len(a)


def circle_crop(im, cx, cy, rad):
    box = im.crop((cx - rad, cy - rad, cx + rad, cy + rad))
    mask = Image.new("L", (rad * 2, rad * 2), 0)
    from PIL import ImageDraw
    ImageDraw.Draw(mask).ellipse((0, 0, rad * 2 - 1, rad * 2 - 1), fill=255)
    bg = Image.new("RGB", (rad * 2, rad * 2), (0, 0, 0))
    bg.paste(box, (0, 0), mask)
    return bg


def main():
    albummid = sys.argv[1] if len(sys.argv) > 1 else "0040F7CK2GiAfN"
    shot = Image.open(os.path.join(OUT, "v1.png")).convert("RGB")
    ref = qq_cover(albummid)
    rs = sig(ref)

    best = None
    # 封面半径约 120~180，先扫一遍找最匹配的位置/半径
    for rad in (110, 120, 130, 140, 150, 160, 170):
        for dx in (-20, -10, 0, 10, 20):
            for dy in (-20, -10, 0, 10, 20):
                crop = circle_crop(shot, 540 + dx, 930 + dy, rad)
                d = dist(sig(crop), rs)
                if best is None or d < best[0]:
                    best = (d, rad, dx, dy)
    print(f"QQ 参考封面: {ref.size}")
    print(f"最佳匹配: 距离={best[0]:.2f} 半径={best[1]} 偏移=({best[2]},{best[3]})")

    # 对照：随便截一块背景，看随机区域的距离是多少
    crop = circle_crop(shot, 300, 1500, 140)
    print(f"对照(背景区域) 距离={dist(sig(crop), rs):.2f}")
    print("（距离越小越像，<25 基本可认为同一张图）")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    main()
