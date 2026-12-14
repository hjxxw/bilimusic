import sys
from PIL import Image


def pink_rows(im, y0=1880, y1=2300, x0=55, x1=960):
    """Rows containing accent-pink text (0xFFFB7299-ish)."""
    out = []
    for y in range(y0, y1):
        for x in range(x0, x1):
            r, g, b = im.getpixel((x, y))
            if r > 200 and 90 < g < 145 and 125 < b < 175:
                out.append(y)
                break
    return out


def band(rows, gap=8):
    if not rows:
        return []
    res = []
    s = rows[0]
    p = rows[0]
    for y in rows[1:]:
        if y - p <= gap:
            p = y
        else:
            res.append((s, p))
            s = y
            p = y
    res.append((s, p))
    return res


def gray_band(im, y0=1880, y1=2300, x0=55, x1=960):
    """Rows containing the current-row background 0xFF2A1A21."""
    rows = [y for y in range(y0, y1) if im.getpixel((62, y)) == (42, 26, 33)]
    if not rows:
        return None
    return (min(rows), max(rows))


if __name__ == "__main__":
    for f in sys.argv[1:]:
        im = Image.open(f).convert("RGB")
        pr = band(pink_rows(im))
        print(f, "accentText", pr, "curRowBg", gray_band(im))
