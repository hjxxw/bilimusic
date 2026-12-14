import sys
from PIL import Image

a = Image.open(sys.argv[1]).convert("RGB")
b = Image.open(sys.argv[2]).convert("RGB")
x0, y0, x1, y1 = [int(v) for v in sys.argv[3:7]]
pa, pb = a.load(), b.load()
step = int(sys.argv[7]) if len(sys.argv) > 7 else 20

for y in range(y0, y1, step):
    n = 0
    for x in range(x0, x1, 4):
        ca, cb = pa[x, y], pb[x, y]
        if abs(ca[0] - cb[0]) + abs(ca[1] - cb[1]) + abs(ca[2] - cb[2]) > 30:
            n += 1
    if n > 0:
        print("y=%4d  changed cells=%d" % (y, n))
