$adb = "D:\AndroidEnv\sdk\platform-tools\adb.exe"
& $adb root 2>&1 | Out-Null
& $adb wait-for-device 2>&1 | Out-Null
& $adb shell am force-stop com.local.bilimusic 2>&1 | Out-Null
& $adb install -r "C:\Users\ASUS\Documents\deepseek-harness\default-workspace\bilimusic\out\bilimusic.apk" 2>&1 | Out-String
& $adb shell cmd package compile -m speed -f com.local.bilimusic 2>&1 | Out-String
& $adb shell am force-stop com.local.bilimusic 2>&1 | Out-Null
Start-Sleep -Milliseconds 500
& $adb shell am start -n com.local.bilimusic/.NowPlayingActivity 2>&1 | Out-String
Start-Sleep -Seconds 5
& $adb shell screencap -p /sdcard/z.png 2>&1 | Out-Null
& $adb pull /sdcard/z.png out\T2.png 2>&1 | Out-Null
& $adb shell input tap 941 222 2>&1 | Out-Null
Start-Sleep -Seconds 3
& $adb shell screencap -p /sdcard/z.png 2>&1 | Out-Null
& $adb pull /sdcard/z.png out\T3.png 2>&1 | Out-Null
Write-Output "done"
