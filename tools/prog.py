import sys
from PIL import Image
im = Image.open(sys.argv[1]).convert("RGB")
w,h = im.size
# 找进度条：一条细的水平亮条，x 145..894
best=(0,0)
for y in range(1500,1800):
    n=0
    for x in range(145,900,4):
        c=im.getpixel((x,y))
        if c[0]>140 and c[1]<140 and c[2]<190 and c[0]-c[1]>50: n+=1
    if n>best[1]: best=(y,n)
y,n=best
print("bar y=%d n=%d" % (y,n))
if n>3:
    xs=[x for x in range(145,900) if (lambda c: c[0]>140 and c[0]-c[1]>50)(im.getpixel((x,y)))]
    print("x range %d..%d fill=%.3f" % (min(xs),max(xs),(max(xs)-145)/749.0))
