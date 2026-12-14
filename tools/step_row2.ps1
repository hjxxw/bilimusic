$adb = "D:\AndroidEnv\sdk\platform-tools\adb.exe"

Write-Output "== tap row2 (400,2160) =="
& $adb shell input tap 400 2160 2>&1 | Out-Null
Start-Sleep -Seconds 2
& $adb shell screencap -p /sdcard/z.png 2>&1 | Out-Null
& $adb pull /sdcard/z.png out\T4.png 2>&1 | Out-Null

Write-Output "== notif =="
& $adb shell dumpsys notification --noredact 2>&1 | Select-String -Pattern "com.local.bilimusic|android.title|android.text" | Select-Object -First 12

Write-Output "== queue.json =="
& $adb shell cat /data/user/0/com.local.bilimusic/files/queue.json 2>&1 | Out-String | ForEach-Object { $_.Substring(0, [Math]::Min(160, $_.Length)) }
