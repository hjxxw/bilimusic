import zipfile, hashlib, sys
sys.stdout.reconfigure(encoding="utf-8")
p = r"C:\Users\ASUS\Documents\deepseek-harness\default-workspace\bilimusic\out\bilimusic.apk"
with zipfile.ZipFile(p) as z:
    for i in z.infolist():
        d = z.read(i.filename)
        print(f"{i.filename:<24} {len(d):>9}  sha1={hashlib.sha1(d).hexdigest()[:12]}  {i.date_time}")
