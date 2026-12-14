#!/usr/bin/env python3
"""Print the visible texts of a uiautomator XML dump, in reading order."""
import re
import sys
import io

sys.stdout = io.TextIOWrapper(sys.stdout.buffer, encoding="utf-8", errors="replace")


def decode(s):
    """uiautomator 会把非 BMP 字符写成 &#119815; 实体，还原回来。"""
    def rep(m):
        try:
            return chr(int(m.group(1)))
        except (ValueError, OverflowError):
            return m.group(0)

    s = re.sub(r"&#(\d+);", rep, s)
    return (s.replace("&amp;", "&").replace("&lt;", "<").replace("&gt;", ">")
            .replace("&quot;", '"').replace("&apos;", "'"))


def main(path):
    data = open(path, encoding="utf-8", errors="replace").read()
    nodes = re.findall(r'<node[^>]*>', data)
    out = []
    for n in nodes:
        m = re.search(r'text="([^"]*)"', n)
        if not m or not m.group(1).strip():
            continue
        b = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', n)
        y = int(b.group(2)) if b else 0
        out.append((y, decode(m.group(1).strip())))
    for y, t in sorted(out):
        print("%5d  %s" % (y, t))


if __name__ == "__main__":
    main(sys.argv[1])
