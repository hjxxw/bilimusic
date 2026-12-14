$adb = "D:\AndroidEnv\sdk\platform-tools\adb.exe"
$env:PYTHONIOENCODING = "utf-8"

& $adb root 2>&1 | Out-Null
& $adb wait-for-device 2>&1 | Out-Null

Write-Output "== queue.json on disk =="
& $adb shell cat /data/user/0/com.local.bilimusic/files/queue.json 2>&1 | Out-String

Write-Output "== force-stop + cold start =="
& $adb shell am force-stop com.local.bilimusic 2>&1 | Out-Null
Start-Sleep -Milliseconds 600
& $adb shell am start -n com.local.bilimusic/.MainActivity 2>&1 | Out-String
Start-Sleep -Seconds 6

& $adb shell screencap -p /sdcard/z.png 2>&1 | Out-Null
& $adb pull /sdcard/z.png out\S1.png 2>&1 | Out-Null
Write-Output "== S1 (main) captured =="
