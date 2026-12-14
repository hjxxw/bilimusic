import sys

from PIL import Image

path = sys.argv[1]
im = Image.open(path).convert("RGB")
w, h = im.size
print("size", w, h)


def stat(name, box):
    reg = im.crop(box)
    px = list(reg.getdata())
    n = len(px)
    uniq = len(set(px))
    avg = tuple(sum(p[i] for p in px) // n for i in range(3))
    # 亮度方差：真实照片内容方差大，纯色占位方差接近 0
    lum = [0.299 * p[0] + 0.587 * p[1] + 0.114 * p[2] for p in px]
    m = sum(lum) / n
    var = sum((x - m) ** 2 for x in lum) / n
    print("%-14s uniq=%-6d avg=%-16s lumAvg=%5.1f lumVar=%8.1f"
          % (name, uniq, avg, m, var))


# 唱片中心区域（vinyl 直径大约 700px，中心在 540,930 附近）
stat("vinyl", (340, 730, 740, 1130))
# 唱片中心标签（半径约 110）
stat("vinyl-label", (430, 820, 650, 1040))
# 标题区
stat("title", (100, 1290, 980, 1360))
# 歌词区（下半屏）
stat("lyrics", (80, 1400, 1000, 1900))
# 底部控制条
stat("controls", (100, 2000, 980, 2100))
