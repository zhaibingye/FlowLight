# M5 第四轮 · 设备诊断和连接恢复

[项目入口](../README.md) · [网络路径](network.md) · [FLP](protocol.md) · [测试矩阵](performance.md)

`0.5.0-alpha.4` 仅供本地试用，Android versionCode 为 8。未增加运行时依赖，未更改配对码、媒体帧、监听端口或信任存储格式。

## 投影仪试用

1. Android 7.0 或以上的投影仪可先装精简版。打开后停在等待页即可被发现，无需遥控器确认。手机或 Windows 开热点时，在投影仪系统设置里加入该热点，回到流光。发送端刷新后点设备，按投影上的提示配对。搜索失败时可手动输入地址，热点需允许设备互访。
2. 需要排查卡顿或黑屏时，打开「设置 → 设备诊断」。第一页给出型号、系统版本、ABI、界面和输出模式、系统可用内存、进程 PSS、版本及本地监听端口。内存数值为打开页面时的快照，未开启后台监控。
3. 「解码能力」分别列出 H.264 和 H.265 在 720p、1080p、1440p 和 2160p 下申报的档位。只在 30、60、120 fps 中取最高可用值。依据 Android 的 [VideoCapabilities](https://developer.android.com/reference/android/media/MediaCodecInfo.VideoCapabilities#areSizeAndRateSupported(int,%20int,%20double)) 检查尺寸和帧率。Android 10 起仅查询系统[标注硬件加速](https://developer.android.com/reference/android/media/MediaCodecInfo#isHardwareAccelerated())的解码器，旧系统单独提示硬件状态未知。实际投屏仍需同时满足显示、编解码、码率和网络限制。
4. 「播放测试片」调用已有本地 H.264 测试，可初步区分本机解码问题和网络问题。系统解码失败时可试兼容版的 H.264 软件解码，留意低配机的负载。两种接收端包名相同，安装一个即可。

## 本轮实测

- 兼容版在 Android 7.0 x86 双核、1 GiB 模拟器显示 1280 × 720、60 Hz。诊断入口播放 8 秒 H.264 片，系统选用 OMX.google.h264.decoder 软件解码。首帧提交 130 ms，播放总计 8019 ms。播放前、播放中、释放后进程 PSS 分别为 19.0、28.9、19.5 MiB。该次在本轮首次构建完成，后续修改了发现及连接逻辑。
- 精简版在 Android 14 x86_64 模拟器可查看两页诊断。共享虚拟 Wi-Fi 测试未使用端口转发。投影端在离线状态启动，联网后自动恢复等待。手机刷新发现、配对并以 720 × 1280、H.264、30 帧上限投屏，关闭系统声音。
- 手机隐藏画面后关闭虚拟 Wi-Fi，约 1.9 秒后发出开启指令。界面从「正在重连」回到「画面已隐藏」，主动恢复后继续投屏。再次断网约 20 秒时，手机已结束共享，投影端已回到等待页。联网刷新再连接保留信任，仍需系统录屏授权。以上时间含系统调度，未逐帧验证。
- Windows 便携包拒绝不可写的配置目录。两次隔离启动均生成两个预览，隔离用户目录未出现应用文件。尚未对实际投屏全过程做文件及注册表追踪。

## 5 分钟持续投屏

Windows x64 合成 1280 × 720 动态画面和测试音频，发送端报告硬件编码。通过独立模拟器的 ADB 回环转发连接 Android 7 兼容版，测试不采集个人桌面和真实声音。前一次运行在 60 秒采样后被中断，下表只取重新启动后完整的一轮。

| 时点 | 接收端进程 PSS（KiB） | 线程数 |
| --- | ---: | ---: |
| 首次待机约 60 秒 | 14,119 | 18 |
| 开始传输 | 26,573 | 29 |
| 30 秒 | 28,012 | 29 |
| 60 秒 | 28,015 | 29 |
| 90 秒 | 28,002 | 29 |
| 120 秒 | 28,050 | 29 |
| 150 秒 | 28,067 | 29 |
| 180 秒 | 28,098 | 30 |
| 210 秒 | 28,070 | 30 |
| 240 秒 | 28,078 | 30 |
| 270 秒 | 28,094 | 30 |
| 300 秒 | 28,070 | 30 |
| 停止后 60 秒 | 17,839 | 24 |

整个过程接收端进程未重启。11 个播放采样点的 SurfaceFlinger 时间戳持续前进，不能据此计算逐帧丢帧率或真实端到端延迟。播放结束后依次验证静音、恢复声音、冻结、隐藏、主动断开测试连接、重连仍隐藏、恢复传输和停止。首次停止后 60 秒，进程 PSS 比初次待机多 3,720 KiB，线程多 6 个。

在同一进程中又执行一次 15 秒短测及相同的暂停、断线和恢复操作。第二次开始前 PSS 为 17,496 KiB，播放 15 秒时为 27,931 KiB，停止 60 秒后为 18,049 KiB、24 个线程。两轮停止后的差值为 +210 KiB，线程数相同。样本不足以确认长时间内存趋势，未对媒体服务占用、图形内存及文件描述符做独立归因。

## 复测方法

在本机准备 JDK 17、Android SDK、已构建的 FFmpeg 兼容库及 Windows 构建环境。仅使用隔离的 API 24 模拟器。测试脚本会检查模拟器和测试包版本后缀，拒绝覆盖现有端口转发。保持接收端在等待页。以下示例的模拟器编号按本地实例替换。

```powershell
.\gradlew.bat :apps:desktop:portableZip :apps:desktop:prepareAndroidProbe :apps:android-receiver:assembleBenchmark
& "$env:ANDROID_HOME\platform-tools\adb.exe" -s emulator-5580 install -r apps/android-receiver/build/outputs/apk/benchmark/android-receiver-benchmark.apk
& "$env:ANDROID_HOME\platform-tools\adb.exe" -s emulator-5580 shell am start -W -n io.github.zhaibingye.flowlight.receiver/.MainActivity
Start-Sleep -Seconds 60
.\tools\Test-ReceiverSoak.ps1 -Serial emulator-5580 -Seconds 300
```

[复测脚本](../tools/Test-ReceiverSoak.ps1)将测试配对码在内存中传入合成流进程，输出状态、PSS、线程数和显示时间戳。检查整个运行的进程号、时间戳是否推进、各阶段状态以及停止后读数。可用 `-Seconds 28800` 进行 8 小时模拟器观察。此脚本按 30 秒采样，不能替代[测试矩阵](performance.md)要求的三轮基准、每秒采样、30 次连接和 8 小时实机验收。

## 产物与边界

Gradle 构建通过。核心 8 项、传输 46 项、Windows 5 项，共 59 项测试，无失败或跳过。三个 Android 模块 Debug Lint 无错误或警告。已校验三个 APK 的签名、版本和最低系统，四个产物的 SHA-256 位于 `build/artifacts/SHA256SUMS-0.5.0-alpha.4.txt`。

| 文件 | 字节数 | 用途 |
| --- | ---: | --- |
| FlowLight-Receiver-0.5.0-alpha.4-lite.apk | 447,468 | Android 7.0 起，仅系统解码，无随包原生库 |
| FlowLight-Receiver-0.5.0-alpha.4-test.apk | 2,570,306 | Android 7.0 起，含 H.264 软件解码库，四个 ABI 目录均已核对 |
| FlowLight-Android-0.5.0-alpha.4-debug.apk | 12,252,500 | Android 8.0 起的手机发送端 |
| FlowLight-Windows-x64-0.5.0-alpha.4-local.zip | 63,312,720 | 本地便携包，解压后从最外层 FlowLight.exe 启动 |

Android 包为开发签名。Windows 使用本机 Oracle JDK 裁剪运行时，仅供本地试用。未验证坚果投影仪、ARM 实机、手机或电脑真实热点、多网卡物理切换、音画偏差、长时间热降频与 8 小时稳定性。
