$adb = "D:\AndroidEnv\sdk\platform-tools\adb.exe"
& $adb shell dumpsys activity activities 2>&1 | Select-String -Pattern "mResumedActivity|mFocusedApp" | Select-Object -First 4
& $adb shell input tap 941 222 2>&1 | Out-Null
Start-Sleep -Seconds 2
& $adb shell screencap -p /sdcard/z.png 2>&1 | Out-Null
& $adb pull /sdcard/z.png out\T7.png 2>&1 | Out-Null
& $adb shell dumpsys notification --noredact 2>&1 | Select-String -SimpleMatch "android.title=String" | Select-Object -First 6
