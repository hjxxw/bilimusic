import sys
from PIL import Image

for p in sys.argv[1:]:
    im = Image.open(p).convert("RGB")
    w, h = im.size
    px = im.load()
    # sample a grid to find dominant colours
    from collections import Counter
    c = Counter()
    for y in range(0, h, 7):
        for x in range(0, w, 7):
            c[px[x, y]] += 1
    print("==", p, w, h)
    for col, n in c.most_common(8):
        print("   #%02X%02X%02X  %6.2f%%" % (col[0], col[1], col[2], 100.0 * n / (len(range(0, h, 7)) * len(range(0, w, 7)))))
