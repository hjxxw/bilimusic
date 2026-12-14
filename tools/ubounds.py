import re, sys
p = sys.argv[1] if len(sys.argv) > 1 else r'out\u.xml'
s = open(p, encoding='utf-8', errors='ignore').read()
pat = re.compile(r'text="([^"]*)"[^>]*?bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"')
seen = []
for m in pat.finditer(s):
    t = m.group(1).strip()
    if not t:
        continue
    x1, y1, x2, y2 = map(int, m.group(2, 3, 4, 5))
    seen.append((t, (x1 + x2) // 2, (y1 + y2) // 2, x1, y1, x2, y2))
for t, cx, cy, x1, y1, x2, y2 in seen:
    print('%-28s center=(%d,%d)  bounds=[%d,%d][%d,%d]' % (repr(t), cx, cy, x1, y1, x2, y2))
