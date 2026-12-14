import sys
from PIL import Image
im = Image.open(sys.argv[1]).convert("RGB")
BG=(15,17,21)
def near(c,t,tol=10): return all(abs(c[i]-t[i])<=tol for i in range(3))
rows=[]
for y in range(1500,1800):
    # count pixels that are not background and not text-bright in the bar span
    n=0
    for x in range(145,895,3):
        c=im.getpixel((x,y))
        if not near(c,BG,12): n+=1
    rows.append((n,y))
rows.sort(reverse=True)
for n,y in rows[:8]:
    c1=im.getpixel((160,y)); c2=im.getpixel((540,y)); c3=im.getpixel((880,y))
    print("y=%d n=%d  left=%s mid=%s right=%s" % (y,n,c1,c2,c3))
