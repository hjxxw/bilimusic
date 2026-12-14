$adb = "D:\AndroidEnv\sdk\platform-tools\adb.exe"
& $adb logcat -c 2>&1 | Out-Null
& $adb shell input tap 400 2000 2>&1 | Out-Null
Start-Sleep -Seconds 3
& $adb shell screencap -p /sdcard/z.png 2>&1 | Out-Null
& $adb pull /sdcard/z.png out\T8.png 2>&1 | Out-Null
Write-Output "== crash since tap =="
& $adb logcat -d -b crash 2>&1 | Select-String -SimpleMatch "com.local.bilimusic" | Select-Object -First 5
Write-Output "== queue.json index =="
& $adb shell cat /data/user/0/com.local.bilimusic/files/queue.json 2>&1 | Out-String | ForEach-Object { $_.Substring(0, [Math]::Min(40, $_.Length())) }
Write-Output "== notif =="
& $adb shell dumpsys notification --noredact 2>&1 | Select-String -SimpleMatch "shiyin_play" -Context 0,3 | Select-Object -First 1
