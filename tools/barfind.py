import sys
from PIL import Image
p = sys.argv[1]
im = Image.open(p).convert("RGB")
w,h = im.size
# progress bar row ~ y1662
best=None
for y in range(1640,1690):
    row=[im.getpixel((x,y)) for x in range(120,960)]
    n=sum(1 for c in row if c[0]>180 and 60<c[1]<160 and 100<c[2]<190)
    if best is None or n>best[1]: best=(y,n)
print("bar y=%d accent px=%d" % best)
