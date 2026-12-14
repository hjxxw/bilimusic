$ErrorActionPreference = "Stop"

# ---------------------------------------------------------------------------
# 拾音 build script.  No Gradle: aapt2 -> javac -> d8 -> zip-merge -> sign.
#
# Paths default to this checkout and can be overridden with environment vars:
#   SHIYIN_SDK   Android SDK root            (default D:\AndroidEnv\sdk)
#   SHIYIN_JDK   JDK 17 root                 (default D:\AndroidEnv\jdk\jdk-17.0.21.1+2)
#   SHIYIN_KS    signing keystore            (default ..\apk-build\sign.keystore)
#   SHIYIN_KSPASS keystore + key password    (default videodl123)
# ---------------------------------------------------------------------------

$root = $PSScriptRoot
if (-not $root) { $root = (Get-Location).Path }

$sdk  = if ($env:SHIYIN_SDK)  { $env:SHIYIN_SDK }  else { "D:\AndroidEnv\sdk" }
$jdk  = if ($env:SHIYIN_JDK)  { $env:SHIYIN_JDK }  else { "D:\AndroidEnv\jdk\jdk-17.0.21.1+2" }
$ks   = if ($env:SHIYIN_KS)   { $env:SHIYIN_KS }   else { "D:\apk-build\sign.keystore" }
$ksPass = if ($env:SHIYIN_KSPASS) { $env:SHIYIN_KSPASS } else { "videodl123" }

$bt   = "$sdk\build-tools\34.0.0"
$aj   = "$sdk\platforms\android-34\android.jar"
$env:JAVA_HOME = $jdk
$env:PATH = "$jdk\bin;" + $env:PATH

$out  = "$root\out"
$gen  = "$root\gen"
$cls  = "$root\classes"
$libs = "$root\jniLibs"                      # libandroidlame.so for every ABI
$j3jar = "$root\libs\jump3r-1.0.5.jar"       # vendored pure-Java LAME fallback
$lameSrc = "$root\libs\androidlame-src"      # vendored JNI bridge for the .so

Write-Host "== clean ==" -ForegroundColor Cyan
foreach ($d in @($out, $gen, $cls)) {
    if (Test-Path $d) { Remove-Item -Recurse -Force $d }
    New-Item -ItemType Directory -Path $d -Force | Out-Null
}
if (!(Test-Path $j3jar))   { throw "缺少 $j3jar" }
if (!(Test-Path $lameSrc)) { throw "缺少 $lameSrc" }
if (!(Test-Path $libs))    { throw "缺少原生库目录 $libs" }
if (!(Test-Path $ks))      { throw "缺少签名密钥 $ks（用 SHIYIN_KS 指定）" }

Write-Host "== 1. aapt2 compile res ==" -ForegroundColor Cyan
$resZip = "$out\res.zip"
& "$bt\aapt2.exe" compile --dir "$root\apk\res" -o $resZip
if ($LASTEXITCODE -ne 0) { throw "aapt2 compile 失败" }

Write-Host "== 2. aapt2 link ==" -ForegroundColor Cyan
& "$bt\aapt2.exe" link -o "$out\base.apk" -I $aj `
    --manifest "$root\apk\AndroidManifest.xml" `
    --min-sdk-version 29 --target-sdk-version 34 `
    --version-code 1 --version-name "1.0" `
    --java $gen --auto-add-overlay $resZip
if ($LASTEXITCODE -ne 0) { throw "aapt2 link 失败" }

Write-Host "== 3. javac ==" -ForegroundColor Cyan
$srcs = @()
$srcs += Get-ChildItem -Recurse -Filter *.java "$root\src"      | ForEach-Object { $_.FullName }
$srcs += Get-ChildItem -Recurse -Filter *.java $gen              | ForEach-Object { $_.FullName }
$srcs += Get-ChildItem -Recurse -Filter *.java $lameSrc          | ForEach-Object { $_.FullName }
$argFile = "$out\javac.args"
$lines = @("-encoding","UTF-8","-nowarn","-source","8","-target","8",
           "-bootclasspath",$aj,"-classpath",$j3jar,"-d",$cls) + $srcs
[System.IO.File]::WriteAllLines($argFile, $lines, (New-Object System.Text.UTF8Encoding($false)))
& "$jdk\bin\javac.exe" "@$argFile"
if ($LASTEXITCODE -ne 0) { throw "javac 失败" }

Write-Host "== 4. d8 ==" -ForegroundColor Cyan
# jump3r ships .class files; unpack the jar so d8 can take them as loose inputs.
$j3dir = "$out\j3jar"
if (Test-Path $j3dir) { Remove-Item -Recurse -Force $j3dir }
New-Item -ItemType Directory -Path $j3dir -Force | Out-Null
python -c "import zipfile,sys; zipfile.ZipFile(sys.argv[1]).extractall(sys.argv[2])" $j3jar $j3dir
if ($LASTEXITCODE -ne 0) { throw "解压 jump3r 失败" }

$allClasses = @()
$allClasses += Get-ChildItem -Recurse -Filter *.class $cls   | ForEach-Object { $_.FullName }
$allClasses += Get-ChildItem -Recurse -Filter *.class $j3dir | ForEach-Object { $_.FullName }
Write-Host "  classes: $($allClasses.Count)"
$dexArgs = @("--release","--lib",$aj,"--min-api","29","--output",$out) + $allClasses
$d8args = Join-Path $out "d8.args"
[System.IO.File]::WriteAllLines($d8args, $dexArgs, (New-Object System.Text.UTF8Encoding($false)))
& "$bt\d8.bat" "@$d8args"
if ($LASTEXITCODE -ne 0) { throw "d8 失败" }

Write-Host "== 5. 合并 dex + 原生库进 apk ==" -ForegroundColor Cyan
$pyMerge = @'
import zipfile, sys, os
apk, dex, libs = sys.argv[1], sys.argv[2], sys.argv[3]
tmp = apk + ".tmp"
zin = zipfile.ZipFile(apk, "r")
names = zin.namelist()
if "classes.dex" in names:
    zin.close(); raise SystemExit("classes.dex already present")
zout = zipfile.ZipFile(tmp, "w", zipfile.ZIP_DEFLATED)
for it in zin.infolist():
    zout.writestr(it, zin.read(it.filename))
zout.write(dex, "classes.dex")
# .so 必须不压缩存放，否则安装时解压失败 / 加载器拒绝
added = []
for abi in ("arm64-v8a", "armeabi-v7a", "x86_64", "x86"):
    p = os.path.join(libs, abi, "libandroidlame.so")
    if not os.path.exists(p):
        continue
    arc = "lib/%s/libandroidlame.so" % abi
    with open(p, "rb") as f:
        zout.writestr(arc, f.read(), zipfile.ZIP_STORED)
    added.append("%s=%d" % (arc, os.path.getsize(p)))
zout.close(); zin.close()
os.replace(tmp, apk)
print("merged classes.dex", os.path.getsize(dex))
for a in added:
    print("merged so", a)
'@
[System.IO.File]::WriteAllText("$out\merge.py", $pyMerge, (New-Object System.Text.UTF8Encoding($false)))
python "$out\merge.py" "$out\base.apk" "$out\classes.dex" $libs
if ($LASTEXITCODE -ne 0) { throw "dex 合并失败" }

Write-Host "== 6. zipalign ==" -ForegroundColor Cyan
& "$bt\zipalign.exe" -f 4 "$out\base.apk" "$out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "zipalign 失败" }

Write-Host "== 7. sign ==" -ForegroundColor Cyan
& "$bt\apksigner.bat" sign --ks $ks `
    --ks-pass "pass:$ksPass" --key-pass "pass:$ksPass" `
    --min-sdk-version 29 `
    --out "$out\bilimusic.apk" "$out\aligned.apk"
if ($LASTEXITCODE -ne 0) { throw "签名失败" }

& "$bt\apksigner.bat" verify --min-sdk-version 29 "$out\bilimusic.apk"
Write-Host ("OK -> " + $out + "\bilimusic.apk  " + (Get-Item "$out\bilimusic.apk").Length + " bytes") -ForegroundColor Green
