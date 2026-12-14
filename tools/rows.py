import sys
from PIL import Image

p = sys.argv[1]
im = Image.open(p).convert("RGB")
w, h = im.size
px = im.load()
BG = (0x0F, 0x11, 0x15)


def ink(c):
    return abs(c[0] - BG[0]) + abs(c[1] - BG[1]) + abs(c[2] - BG[2]) > 24


rows = {}
for y in range(0, h, 2):
    xs = [x for x in range(0, w, 2) if ink(px[x, y])]
    if len(xs) > 2:
        rows[y] = (min(xs), max(xs), len(xs))
bands = []
cur = None
for y in sorted(rows):
    if cur and y - cur[1] <= 14:
        cur[1] = y
        cur[2] = min(cur[2], rows[y][0])
        cur[3] = max(cur[3], rows[y][1])
        cur[4] += rows[y][2]
    else:
        if cur:
            bands.append(cur)
        cur = [y, y, rows[y][0], rows[y][1], rows[y][2]]
if cur:
    bands.append(cur)
print(p)
for b in bands:
    print("  y=%4d..%4d  x=%4d..%4d  mid=(%d,%d)  px=%d" %
          (b[0], b[1], b[2], b[3], (b[2] + b[3]) // 2, (b[0] + b[1]) // 2, b[4]))
