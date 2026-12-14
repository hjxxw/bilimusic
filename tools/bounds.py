import io, re, sys

p = sys.argv[1]
s = io.open(p, encoding='utf-8').read()
for m in re.finditer(r'<node[^>]*>', s):
    t = m.group(0)
    tx = re.search(r'text="([^"]*)"', t)
    bd = re.search(r'bounds="([^"]*)"', t)
    cl = re.search(r'class="([^"]*)"', t)
    if not tx or not bd:
        continue
    txt = tx.group(1).replace('\n', '\\n')
    if not txt:
        continue
    print('%-40s %-22s %s' % (txt[:40], bd.group(1), cl.group(1).split('.')[-1]))
