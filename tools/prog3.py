import sys
from PIL import Image
im = Image.open(sys.argv[1]).convert("RGB")
TRACK=(66,67,71)
def near(c,t,tol=14): return all(abs(c[i]-t[i])<=tol for i in range(3))
for y in (1660,1662,1664):
    xs=[x for x in range(185,895) if not near(im.getpixel((x,y)),TRACK)]
    if xs:
        print("y=%d fill_x=%d..%d frac=%.3f" % (y,min(xs),max(xs),(max(xs)-185)/709.0))
