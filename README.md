# 拾音

从 B 站链接直接拿到**标准 MP3** 的本地音乐播放器。粘贴一条 B 站视频链接（或搜歌名）→ 自动匹配 QQ 音乐元数据 → 下载音频 → 本地转码成标准 MPEG-1 Layer III → 存进手机公共音乐目录。

界面为黑胶唱片 + 滚动歌词，包名 `com.local.bilimusic`，可与官方客户端共存。

## 下载

- **Android 安装包（APK）**：[bilimusic.apk v1.0](https://github.com/hjxxw/bilimusic/releases/download/v1.0/bilimusic.apk)（1.17 MB）
- **全部发布版本**：[Releases](https://github.com/hjxxw/bilimusic/releases)

## 特性

- **B 站搜索与解析**：搜索 / 粘贴 `bilibili.com/video/BV...`、`b23.tv` 短链均可。
- **原生 LAME 转码**：`libandroidlame.so` 四 ABI（arm64-v8a / armeabi-v7a / x86_64 / x86）真机直接出 MP3；缺失时自动退回纯 Java 的 jump3r 编码器。
- **标准 MP3 输出**：192 kbps、48 kHz、joint stereo，带 ID3v2 标签。不是 m4a/AAC 改后缀。
- **QQ 音乐元数据**：曲名、歌手、专辑、封面、歌词；匹配不到时回退 LRCLIB。
- **不间断播放**：音频焦点被抢走时暂停但不放弃会话，焦点回来自动续播；MediaSession 注册完整，支持耳机/锁屏/车载按键。
- **单一副本**：一首歌只存在一个位置——设置里记录的公共目录（默认 `Music/拾音`），不会在私有目录再留一份。

## 构建

不需要 Gradle。整条链路由 `build.ps1` 驱动：`aapt2 compile` → `aapt2 link` → `javac` → `d8` → 合并 dex 与 `.so` → `zipalign` → `apksigner`。

依赖（均已随仓库提供，无需联网下载）：

| 依赖 | 位置 |
| --- | --- |
| Android SDK 34 / build-tools 34.0.0 | 外部，见下方环境变量 |
| JDK 17 | 外部，见下方环境变量 |
| jump3r 1.0.5（纯 Java LAME 兜底） | `libs/jump3r-1.0.5.jar` |
| AndroidLame JNI 桥接源码 | `libs/androidlame-src/` |
| 原生 LAME 库（四 ABI） | `jniLibs/<abi>/libandroidlame.so` |

```powershell
$env:SHIYIN_SDK   = "D:\AndroidEnv\sdk"                   # Android SDK 根目录
$env:SHIYIN_JDK   = "D:\AndroidEnv\jdk\jdk-17.0.21.1+2"   # JDK 17 根目录
$env:SHIYIN_KS    = "D:\apk-build\sign.keystore"          # 签名密钥（不在仓库内）
$env:SHIYIN_KSPASS= "videodl123"                          # 密钥库与 key 口令

powershell -ExecutionPolicy Bypass -File .\build.ps1
```

成功后输出 `OK -> <路径>\out\bilimusic.apk` 及字节数。

> `build.ps1` 始终以退出码 1 结束（`apksigner verify` 之后的尾行导致的 PowerShell 行为），这是已知现象，以 `OK ->` 行为准。
>
> 签名密钥不在仓库里。要自己出包，用 `keytool` 生成一个即可：`keytool -genkeypair -keystore sign.keystore -alias shiyin -keyalg RSA -keysize 2048 -validity 10000`，然后把 `SHIYIN_KS` / `SHIYIN_KSPASS` 指过去。

## 安装

```powershell
adb install -r out\bilimusic.apk
```

升级请用 `-r`，不要卸载——卸载会一并清掉收藏、歌单、听歌历史和播放记录。

## 目录结构

```
apk/                 AndroidManifest.xml 与 res/（无 Gradle 工程结构）
src/                 Java 源码，com.local.bilimusic 共 23 个类
libs/                第三方 jar 与 JNI 桥接源码
jniLibs/             四 ABI 的 libandroidlame.so
tools/               开发期辅助脚本（截图裁剪、MP3 帧校验、APK 解析等）
screenshots/         界面截图
build.ps1            完整构建脚本
```

## 截图

![搜索](screenshots/01_search.png)
![下载进度](screenshots/02_progress.png)
![播放器](screenshots/06_player.png)
![歌词](screenshots/07_lyrics.png)
![收藏](screenshots/05_favorites.png)
![设置](screenshots/12_settings.png)

## 说明

仅供个人学习与技术研究使用。音频版权归原作者与平台所有，请勿用于分发或商业用途。
