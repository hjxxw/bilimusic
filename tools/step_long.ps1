$adb = "D:\AndroidEnv\sdk\platform-tools\adb.exe"

# 造一个 8 首的队列，验证 62% 上限 + 滚动
$items = @()
for ($i = 1; $i -le 8; $i++) {
    $items += "{`"bvid`":`"BVtest0000$i`",`"title`":`"测试曲目 $i 这是一个比较长的标题用来测试省略号`",`"author`":`"测试歌手`",`"pic`":`"`",`"duration`":240,`"cid`":0,`"addedAt`":0}"
}
$json = "{`"index`":3,`"items`":[" + ($items -join ",") + "]}"
$bytes = [System.Text.Encoding]::UTF8.GetBytes($json)
[System.IO.File]::WriteAllBytes("C:\Users\ASUS\Documents\deepseek-harness\default-workspace\bilimusic\out\queue8.json", $bytes)

& $adb shell am force-stop com.local.bilimusic 2>&1 | Out-Null
& $adb push "C:\Users\ASUS\Documents\deepseek-harness\default-workspace\bilimusic\out\queue8.json" /data/user/0/com.local.bilimusic/files/queue.json 2>&1 | Out-Null
& $adb shell am start -n com.local.bilimusic/.NowPlayingActivity 2>&1 | Out-Null
Start-Sleep -Seconds 4
& $adb shell input tap 941 222 2>&1 | Out-Null
Start-Sleep -Seconds 3
& $adb shell screencap -p /sdcard/z.png 2>&1 | Out-Null
& $adb pull /sdcard/z.png out\TB.png 2>&1 | Out-Null
Write-Output "ok"
