import sys
from PIL import Image

p = sys.argv[1]
im = Image.open(p).convert("RGB")
w, h = im.size
px = im.load()
cols, rows = 54, 60
sx, sy = w // cols, h // rows
print(p)
for r in range(rows):
    line = ""
    for c in range(cols):
        x = min(w - 1, c * sx + sx // 2)
        y = min(h - 1, r * sy + sy // 2)
        v = sum(px[x, y])
        line += " " if v < 60 else ("." if v < 160 else ("o" if v < 400 else ("O" if v < 640 else "#")))
    print("%4d |%s|" % (r * sy, line))
