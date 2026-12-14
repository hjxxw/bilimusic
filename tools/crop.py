import sys
from PIL import Image

# usage: crop.py in.png out.png x0 y0 x1 y1
p = sys.argv[1]
out = sys.argv[2]
x0, y0, x1, y1 = [int(v) for v in sys.argv[3:7]]
im = Image.open(p).convert("RGB")
im.crop((x0, y0, x1, y1)).save(out)
print("saved", out, im.crop((x0, y0, x1, y1)).size)
