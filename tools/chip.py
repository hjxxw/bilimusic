import sys
from PIL import Image
from collections import Counter

for p in sys.argv[1:]:
    im = Image.open(p).convert("RGB")
    px = im.load()
    c = Counter()
    for y in range(2050, 2151):
        for x in range(400, 680):
            c[px[x, y]] += 1
    top = ["#%02X%02X%02X:%d" % (k[0], k[1], k[2], v) for k, v in c.most_common(5)]
    print(p, " ".join(top))
