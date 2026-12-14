$adbadb = "D:\AndroidEnv\sdk\platform-tools\adb.exe"

function Q-Index {
  & $adbadb shell cat /data/user/0/com.local.bilimusic/files/queue.json 2>$null | Out-String
}

function Shot($name) {
  & $adbadb shell screencap -p /sdcard/z.png 2>&1 | Out-Null
  & $adbadb pull /sdcard/z.png "out\$name.png" 2>&1 | Out-Null
}

function Analyze($name) {
  python tools\qruns.py "out\$name.png:1990:2045" 2>&1 | Select-Object -First 2
}

Write-Output "== file =="
Q-Index
Shot "P0"
Write-Output "== P0 =="
Analyze "P0"
