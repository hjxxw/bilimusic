import sys
from PIL import Image

for f in sys.argv[1:]:
    im = Image.open(f).convert("RGB")
    W, H = im.size
    print("==", f, W, H)

    rows = [y for y in range(H) if im.getpixel((12, y)) == (22, 24, 29)
            and im.getpixel((W - 13, y)) == (22, 24, 29)]
    print("  sheet:", (min(rows), max(rows)) if rows else None)

    hl = []
    for y in range(H):
        for x in range(20, W - 20, 4):
            if im.getpixel((x, y)) == (42, 26, 33):
                hl.append(y)
                break
    print("  highlight:", (min(hl), max(hl)) if hl else None, len(hl))

    acc = []
    for y in range(H):
        for x in range(20, 900, 2):
            r, g, b = im.getpixel((x, y))
            if abs(r - 251) < 6 and abs(g - 114) < 12 and abs(b - 153) < 12:
                acc.append(y)
                break
    print("  accent:", (min(acc), max(acc)) if acc else None, len(acc))
