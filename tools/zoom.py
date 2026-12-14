import sys
from PIL import Image

p = sys.argv[1]
x0, y0, x1, y1 = (int(v) for v in sys.argv[2:6])
cols = int(sys.argv[6]) if len(sys.argv) > 6 else 70
im = Image.open(p).convert("RGB")
box = im.crop((x0, y0, x1, y1))
w, h = box.size
px = box.load()
rows = max(1, int(cols * h / w / 2.1))
sx, sy = w / cols, h / rows
for r in range(rows):
    line = ""
    for c in range(cols):
        x = min(w - 1, int(c * sx + sx / 2))
        y = min(h - 1, int(r * sy + sy / 2))
        v = sum(px[x, y]) / 3.0
        line += " " if v < 25 else ("." if v < 70 else ("o" if v < 130 else ("O" if v < 200 else "#")))
    print("%4d |%s|" % (y0 + int(r * sy), line))
