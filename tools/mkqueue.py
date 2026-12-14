import json, subprocess, sys

ADB = r"D:\AndroidEnv\sdk\platform-tools\adb.exe"
W = r"C:\Users\ASUS\Documents\deepseek-harness\default-workspace\bilimusic"

def item(bvid, title, author, dur):
    return {"bvid": bvid, "title": title, "author": author,
            "pic": "", "duration": dur, "cid": 0, "addedAt": 0}

def push(payload, name):
    p = W + "\\out\\" + name
    with open(p, "w", encoding="utf-8", newline="") as f:
        json.dump(payload, f, ensure_ascii=False, separators=(",", ":"))
    subprocess.run([ADB, "shell", "am", "force-stop", "com.local.bilimusic"],
                   capture_output=True)
    r = subprocess.run([ADB, "push", p,
                        "/data/user/0/com.local.bilimusic/files/queue.json"],
                       capture_output=True)
    print("push", name, r.returncode)
    back = subprocess.run([ADB, "shell", "cat",
                           "/data/user/0/com.local.bilimusic/files/queue.json"],
                          capture_output=True)
    print(back.stdout.decode("utf-8", "replace")[:200])

real = {"index": 0, "items": [
    item("BV1GJ411x7h7", "Never Gonna Give You Up - Rick Astley", "索尼音乐中国", 213),
    item("BV1BZbSzZEGT", "晴天", "周杰伦", 269),
]}

long = {"index": 3, "items": [
    item("BV1GJ411x7h7", "Never Gonna Give You Up - Rick Astley", "索尼音乐中国", 213),
    item("BV1BZbSzZEGT", "晴天", "周杰伦", 269),
    item("BV1Qyt6zQEG9", "稻香", "周杰伦", 223),
    item("BV1opkszQEca", "宿蝶", "刘瑞琦", 245),
    item("BV1Ss411h7p3", "精选400首华语金曲合集", "华语音乐", 3600),
    item("BV1GJ411x7h7", "Never Gonna Give You Up (Live)", "Rick Astley", 240),
    item("BV1BZbSzZEGT", "晴天 (钢琴版)", "纯音乐", 300),
    item("BV1Qyt6zQEG9", "稻香 (吉他版)", "纯音乐", 230),
]}

if len(sys.argv) > 1 and sys.argv[1] == "long":
    push(long, "queue_long.json")
else:
    push(real, "queue_real.json")
