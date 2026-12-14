import sys

from PIL import Image

im = Image.open(sys.argv[1]).convert("RGB")
w, h = im.size
print("size", w, h)
# 歌词区（stage 在 55,153-1025,1494）
box = (55, 300, 1025, 1400)
reg = im.crop(box)
px = list(reg.getdata())
lum = [0.299 * p[0] + 0.587 * p[1] + 0.114 * p[2] for p in px]
n = len(lum)
print("region px", n)
for th in (40, 60, 80, 120, 180):
    c = sum(1 for x in lum if x > th)
    print("  lum>%-4d : %6d (%.3f%%)" % (th, c, 100.0 * c / n))

# 逐行统计亮点，找出文字行的 y 位置
rows = []
for y in range(box[1], box[3], 4):
    line = [0.299 * im.getpixel((x, y))[0] + 0.587 * im.getpixel((x, y))[1]
            + 0.114 * im.getpixel((x, y))[2] for x in range(box[0], box[2], 4)]
    bright = sum(1 for v in line if v > 70)
    if bright > 3:
        rows.append((y, bright))
print("bright rows:", len(rows))
for y, b in rows[:30]:
    print("   y=%4d bright=%d" % (y, b))
