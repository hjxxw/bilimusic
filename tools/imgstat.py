import sys
from PIL import Image
from collections import Counter

for f in sys.argv[1:]:
    im = Image.open(f).convert("RGB")
    print(f, im.size)
    c = Counter(im.getdata())
    print("  top colors:", c.most_common(6))
    # sample column x=540 vertical structure
    prev = None
    segs = []
    start = 0
    for y in range(0, im.size[1]):
        p = im.getpixel((540, y))
        if prev is None:
            prev = p
        elif p != prev:
            if y - start > 12:
                segs.append((start, y - 1, prev))
            prev = p
            start = y
    if im.size[1] - start > 12:
        segs.append((start, im.size[1] - 1, prev))
    print("  x=540 segs:", segs[:14])
