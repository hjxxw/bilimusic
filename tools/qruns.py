import sys
from PIL import Image


def runs(im, y0, y1, x0, x1, th=240):
    cols = set()
    for x in range(x0, x1):
        for y in range(y0, y1):
            if sum(im.getpixel((x, y))) > th:
                cols.add(x)
                break
    out = []
    s = None
    p = None
    for x in sorted(cols):
        if s is None:
            s = x
            p = x
        elif x - p <= 5:
            p = x
        else:
            out.append((s, p))
            s = x
            p = x
    if s is not None:
        out.append((s, p))
    return out


if __name__ == "__main__":
    for spec in sys.argv[1:]:
        f, y0, y1 = spec.split(":")
        im = Image.open(f).convert("RGB")
        hl = [y for y in range(1850, 2300) if im.getpixel((60, y)) == (42, 26, 33)]
        print(f, "highlight", (min(hl), max(hl)) if hl else None)
        print("  ", runs(im, int(y0), int(y1), 60, 1040))
