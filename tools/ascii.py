import sys
from PIL import Image

f = sys.argv[1]
y0 = int(sys.argv[2])
y1 = int(sys.argv[3])
cols = int(sys.argv[4]) if len(sys.argv) > 4 else 96

im = Image.open(f).convert("RGB")
W, H = im.size
y1 = min(y1, H)
band = im.crop((0, y0, W, y1))
bh = band.size[1]
rows = max(1, int(cols * bh / W / 2.0))
small = band.resize((cols, rows), Image.BOX)
chars = " .:-=+*#%@"
for y in range(rows):
    line = ""
    for x in range(cols):
        r, g, b = small.getpixel((x, y))
        v = (r * 299 + g * 587 + b * 114) // 1000
        line += chars[min(9, v * 10 // 256)]
    print("%4d|%s" % (y0 + int(y * bh / rows), line))
