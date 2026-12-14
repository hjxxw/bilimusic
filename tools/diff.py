import sys
from PIL import Image

a = Image.open(sys.argv[1]).convert("RGB")
b = Image.open(sys.argv[2]).convert("RGB")
x0, y0, x1, y1 = [int(v) for v in sys.argv[3:7]]
pa, pb = a.load(), b.load()

def ink(px):
    # count pixels noticeably brighter than the dark background
    return [[1 if (px[x, y][0] + px[x, y][1] + px[x, y][2]) > 260 else 0
             for x in range(x0, x1, 4)] for y in range(y0, y1, 4)]

ma, mb = ink(pa), ink(pb)
H = len(ma)
W = len(ma[0])
tot_a = sum(map(sum, ma))
tot_b = sum(map(sum, mb))

# vertical profile centroids
def centroid(m):
    num = den = 0
    for i, row in enumerate(m):
        s = sum(row)
        num += s * i
        den += s
    return (num / den) if den else 0.0

print("ink a=%d b=%d" % (tot_a, tot_b))
print("centroid a=%.2f b=%.2f  delta=%.2f rows" % (centroid(ma), centroid(mb), abs(centroid(ma) - centroid(mb))))
diff = 0
for i in range(H):
    for j in range(W):
        if ma[i][j] != mb[i][j]:
            diff += 1
print("cell diff = %d / %d  (%.1f%%)" % (diff, H * W, 100.0 * diff / (H * W)))
