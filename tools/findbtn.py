import io, re, sys

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

data = open(sys.argv[1], encoding="utf-8", errors="replace").read()
for m in re.finditer(r"<node[^>]*>", data):
    n = m.group(0)
    t = re.search(r'text="([^"]*)"', n)
    if not t or not t.group(1).strip():
        continue
    label = t.group(1).strip()
    if not any(k in label for k in sys.argv[2:]):
        continue
    b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
    if not b:
        continue
    x1, y1, x2, y2 = map(int, b.groups())
    print("%-16s center=(%d,%d)  bounds=(%d,%d)-(%d,%d)" % (
        label, (x1 + x2) // 2, (y1 + y2) // 2, x1, y1, x2, y2))
