import json, subprocess
ADB = r"D:\AndroidEnv\sdk\platform-tools\adb.exe"
W = r"C:\Users\ASUS\Documents\deepseek-harness\default-workspace\bilimusic"
def it(b,t,a,d): return {"bvid":b,"title":t,"author":a,"pic":"","duration":d,"cid":0,"addedAt":0}
p = {"index":0,"items":[
 it("BV1opkszQEca","宿蝶","刘瑞琦",245),
 it("BV1GJ411x7h7","Never Gonna Give You Up - Rick Astley","索尼音乐中国",213),
 it("BV1BZbSzZEGT","晴天","周杰伦",269),
 it("BV1Ss411h7p3","精选400首华语金曲合集","华语音乐",3600),
 it("BV1Qyt6zQEG9","稻香","周杰伦",223),
]}
out = W + r"\out\queue5.json"
open(out,"w",encoding="utf-8",newline="").write(json.dumps(p,ensure_ascii=False,separators=(",",":")))
subprocess.run([ADB,"shell","am","force-stop","com.local.bilimusic"],capture_output=True)
r = subprocess.run([ADB,"push",out,"/data/user/0/com.local.bilimusic/files/queue.json"],capture_output=True)
print("push rc",r.returncode)
b = subprocess.run([ADB,"shell","cat","/data/user/0/com.local.bilimusic/files/queue.json"],capture_output=True)
print(b.stdout.decode("utf-8","replace")[:260])
