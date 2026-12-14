$adb = "D:\AndroidEnv\sdk\platform-tools\adb.exe"
$env:PYTHONIOENCODING = "utf-8"

Write-Output "== start NowPlayingActivity directly (root) =="
& $adb shell am start -n com.local.bilimusic/.NowPlayingActivity 2>&1 | Out-String
Start-Sleep -Seconds 4

& $adb shell screencap -p /sdcard/z.png 2>&1 | Out-Null
& $adb pull /sdcard/z.png out\S2.png 2>&1 | Out-Null
Write-Output "== S2 (player) captured =="

Write-Output "== tap 列表 (941,222) =="
& $adb shell input tap 941 222 2>&1 | Out-Null
Start-Sleep -Seconds 3

& $adb shell screencap -p /sdcard/z.png 2>&1 | Out-Null
& $adb pull /sdcard/z.png out\S3.png 2>&1 | Out-Null
Write-Output "== S3 (panel) captured =="
