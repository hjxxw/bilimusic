import sys
from PIL import Image
from collections import Counter

p = sys.argv[1]
target = tuple(int(sys.argv[2][i:i+2], 16) for i in (1, 3, 5))
tol = int(sys.argv[3]) if len(sys.argv) > 3 else 6
im = Image.open(p).convert("RGB")
w, h = im.size
px = im.load()
xs, ys = [], []
step = 2
for y in range(0, h, step):
    for x in range(0, w, step):
        r, g, b = px[x, y]
        if abs(r - target[0]) <= tol and abs(g - target[1]) <= tol and abs(b - target[2]) <= tol:
            xs.append(x); ys.append(y)
if not xs:
    print("none")
    raise SystemExit
print("count", len(xs))
print("bbox x %d..%d  y %d..%d" % (min(xs), max(xs), min(ys), max(ys)))
# row histogram by 40px bands
c = Counter((y // 40) * 40 for y in ys)
for k in sorted(c):
    print("  y=%4d..%4d  %d" % (k, k + 40, c[k]))
