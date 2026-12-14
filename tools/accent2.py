import sys
from PIL import Image

p = sys.argv[1]
im = Image.open(p).convert("RGB")
w, h = im.size
px = im.load()
ACC = (0xFB, 0x72, 0x99)


def near(c, t, tol=40):
    return abs(c[0] - t[0]) <= tol and abs(c[1] - t[1]) <= tol and abs(c[2] - t[2]) <= tol


rows = {}
for y in range(0, h):
    xs = [x for x in range(0, w, 2) if near(px[x, y], ACC)]
    if len(xs) > 3:
        rows[y] = (min(xs), max(xs), len(xs))
bands = []
cur = None
for y in sorted(rows):
    if cur and y - cur[1] <= 6:
        cur[1] = y
        cur[2] = min(cur[2], rows[y][0])
        cur[3] = max(cur[3], rows[y][1])
    else:
        if cur:
            bands.append(cur)
        cur = [y, y, rows[y][0], rows[y][1]]
if cur:
    bands.append(cur)
print(p)
for b in bands:
    print("  y=%4d..%4d  x=%4d..%4d  width=%d" % (b[0], b[1], b[2], b[3], b[3] - b[2]))
