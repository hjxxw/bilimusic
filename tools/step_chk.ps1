$adb = "D:\AndroidEnv\sdk\platform-tools\adb.exe"
Write-Output "== queue.json =="
$q = (& $adb shell cat /data/user/0/com.local.bilimusic/files/queue.json 2>&1 | Out-String)
Write-Output $q.Substring(0, [Math]::Min(30, $q.Length))
Write-Output "== notif title =="
& $adb shell dumpsys notification --noredact 2>&1 | Select-String -SimpleMatch "android.title=String" | Select-Object -First 4
Write-Output "== foreground =="
& $adb shell dumpsys activity activities 2>&1 | Select-String -SimpleMatch "mResumedActivity" | Select-Object -First 2
