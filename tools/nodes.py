# -*- coding: utf-8 -*-
"""打印 uiautomator dump 每个节点的 bounds + text，方便定位按钮。"""
import io
import re
import sys

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")

data = io.open(sys.argv[1], encoding="utf-8", errors="replace").read()
for n in re.findall(r"<node[^>]*>", data):
    t = re.search(r'text="([^"]*)"', n)
    b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
    if not t or not t.group(1).strip() or not b:
        continue
    x1, y1, x2, y2 = (int(b.group(i)) for i in range(1, 5))
    print("%4d,%4d - %4d,%4d  c=(%3d,%3d)  %s"
          % (x1, y1, x2, y2, (x1 + x2) // 2, (y1 + y2) // 2, t.group(1).strip()[:44]))
