import sys
from PIL import Image
from collections import Counter

f = sys.argv[1]
im = Image.open(f).convert("RGB")
W, H = im.size
# classify rows in bottom region by dominant color
for y in range(1800, H):
    c = Counter(im.crop((0, y, W, y + 1)).getdata()).most_common(2)
    if y % 1 == 0:
        pass
rows = {}
for y in range(1800, H):
    px = [im.getpixel((x, y)) for x in (0, 30, 60, 200, 540, 900, 1079)]
    rows[y] = px
print("y : x0,x30,x60,x200,x540,x900,x1079")
for y in range(1800, H, 10):
    print(y, rows[y])
print("bright colors in sheet band 1832-2273:")
c = Counter(im.crop((0, 1832, W, 2273)).getdata()).most_common(12)
for k, v in c:
    print("   ", k, v)
