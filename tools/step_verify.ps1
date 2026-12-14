$adb = "D:\AndroidEnv\sdk\platform-tools\adb.exe"
Start-Sleep -Seconds 4
& $adb shell screencap -p /sdcard/z.png 2>&1 | Out-Null
& $adb pull /sdcard/z.png out\T5.png 2>&1 | Out-Null
& $adb shell input tap 941 222 2>&1 | Out-Null
Start-Sleep -Seconds 3
& $adb shell screencap -p /sdcard/z.png 2>&1 | Out-Null
& $adb pull /sdcard/z.png out\T6.png 2>&1 | Out-Null
Write-Output "== notification title =="
& $adb shell dumpsys notification --noredact 2>&1 | Select-String -Pattern "android.title=String \((晴天|【官方)" | Select-Object -First 4
