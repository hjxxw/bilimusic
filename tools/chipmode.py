import sys
from PIL import Image
from collections import Counter

MODES = {
    "列表循环": ("#1B1E25", "#3A3F4B"),
    "随机播放": ("#1E2A38", "#4C8DFF"),
    "单曲循环": ("#3A1F2A", "#FB7299"),
}

for p in sys.argv[1:]:
    im = Image.open(p).convert("RGB")
    box = im.crop((400, 2040, 690, 2165))
    c = Counter(box.getdata())
    top = c.most_common(6)
    print(p)
    for col, n in top:
        print("   #%02X%02X%02X  %d" % (col[0], col[1], col[2], n))
    for name, cols in MODES.items():
        bg = tuple(int(cols[0][i:i+2], 16) for i in (1, 3, 5))
        st = tuple(int(cols[1][i:i+2], 16) for i in (1, 3, 5))
        nb = sum(n for col, n in c.items()
                 if all(abs(col[i] - bg[i]) <= 3 for i in range(3)))
        ns = sum(n for col, n in c.items()
                 if all(abs(col[i] - st[i]) <= 3 for i in range(3)))
        print("   %s bg=%d stroke=%d" % (name, nb, ns))
