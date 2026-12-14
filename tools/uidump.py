import re, subprocess, sys, time

ADB = r"D:\AndroidEnv\sdk\platform-tools\adb.exe"


def sh(*args, timeout=60):
    return subprocess.run([ADB, "shell"] + list(args), capture_output=True,
                          timeout=timeout)


def dump(retries=8):
    """uiautomator 在持续重绘的界面（旋转唱片）上会报 could not get idle state，
    所以每次先删掉旧文件，失败就重试。"""
    last = ""
    for i in range(retries):
        sh("rm", "-f", "/sdcard/ui.xml")
        r = sh("uiautomator", "dump", "/sdcard/ui.xml", "--compressed")
        last = (r.stdout + r.stderr).decode("utf-8", "replace")
        c = subprocess.run([ADB, "exec-out", "cat", "/sdcard/ui.xml"],
                           capture_output=True)
        txt = c.stdout.decode("utf-8", "replace")
        if "<hierarchy" in txt and len(txt) > 400:
            return txt
        time.sleep(0.6)
    return ""


def main():
    s = dump()
    if not s:
        print("DUMP FAILED")
        return
    for n in re.finditer(r'<node[^>]*>', s):
        tag = n.group(0)
        tm = re.search(r'text="([^"]*)"', tag)
        bm = re.search(r'bounds="\[(\d+),(\d+)\]\[(\d+),(\d+)\]"', tag)
        cm = re.search(r'class="([^"]*)"', tag)
        if not bm:
            continue
        text = tm.group(1) if tm else ""
        if not text.strip():
            continue
        x1, y1, x2, y2 = map(int, bm.groups())
        cx, cy = (x1 + x2) // 2, (y1 + y2) // 2
        cls = (cm.group(1) if cm else "").split(".")[-1]
        print(f"{text[:56]:<58} tap({cx},{cy}) {cls}")


if __name__ == "__main__":
    sys.stdout.reconfigure(encoding="utf-8")
    main()
