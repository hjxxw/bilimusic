import sys
from PIL import Image
im = Image.open(sys.argv[1]).convert("RGB")
y=1662
prev=None; start=0
for x in range(100,1000):
    c=im.getpixel((x,y))
    k=c if (c[0]>40 or c[1]>40 or c[2]>40) else None
    tag = "BG" if k is None else str(c)
    if tag!=prev:
        if prev is not None: print("%d-%d %s" % (start,x-1,prev))
        prev=tag; start=x
print("%d-%d %s" % (start,999,prev))
