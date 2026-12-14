$adb = "D:\AndroidEnv\sdk\platform-tools\adb.exe"
$json = '{"index":0,"items":[{"bvid":"BV1GJ411x7h7","title":"Never Gonna Give You Up - Rick Astley","author":"索尼音乐中国","pic":"","duration":213,"cid":0,"addedAt":0},{"bvid":"BV1BZbSzZEGT","title":"晴天","author":"周杰伦","pic":"","duration":269,"cid":0,"addedAt":0}]}'
$bytes = [System.Text.Encoding]::UTF8.GetBytes($json)
[System.IO.File]::WriteAllBytes("C:\Users\ASUS\Documents\deepseek-harness\default-workspace\bilimusic\out\queue_real.json", $bytes)
& $adb shell am force-stop com.local.bilimusic 2>&1 | Out-Null
& $adb push "C:\Users\ASUS\Documents\deepseek-harness\default-workspace\bilimusic\out\queue_real.json" /data/user/0/com.local.bilimusic/files/queue.json 2>&1 | Out-Null
Write-Output "restored"
