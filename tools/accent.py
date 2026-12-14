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
for y in range(0, h, 2):
    n = 0
    for x in range(0, w, 2):
        if near(px[x, y], ACC):
            n += 1
    if n > 3:
        rows[y] = n
# group contiguous bands
bands = []
cur = None
for y in sorted(rows):
    if cur and y - cur[1] <= 6:
        cur[1] = y
        cur[2] += rows[y]
    else:
        if cur:
            bands.append(cur)
        cur = [y, y, rows[y]]
if cur:
    bands.append(cur)
print(p)
for b in bands:
    print("  band y=%d..%d  accentPix=%d" % (b[0], b[1], b[2]))
