# 0.1.0-alpha.1 首轮构建与实测

[项目入口](../README.md) · [验收矩阵](performance.md) · [开发顺序](roadmap.md)

本文只记录 0.1 本地测试版。后续权限变化和跨设备投屏见 [0.2 记录](m2.md)。0.1 接收端没有申请互联网、相机、麦克风或录屏权限。它只读网络状态以显示本机地址。发送端提供可保存的偏好。

## 重新构建

准备 JDK 17、Android SDK Platform 37.0、Build Tools 36.0.0 和 Platform Tools。将 SDK 路径写入仓库根目录下的 `local.properties`，例如 `sdk.dir=C:/Android/Sdk`，也可使用已有的 ANDROID_HOME。命令在仓库根目录执行。

| 工作 | Windows PowerShell 命令 |
| --- | --- |
| 共享模块测试 | `.\gradlew.bat :shared:core:jvmTest` |
| 两个 Android 应用及静态检查 | `.\gradlew.bat :apps:android-receiver:assembleBenchmark :apps:android-sender:assembleDebug :apps:android-receiver:lintDebug :apps:android-sender:lintDebug` |
| Windows x64 自带运行时目录 | `.\gradlew.bat :apps:desktop:preparePortable` |
| 便携目录离屏自检 | `.\build\portable\FlowLight\FlowLight.exe --check-ui` |

- 接收端输出为 `apps/android-receiver/build/outputs/apk/benchmark/android-receiver-benchmark.apk`。benchmark 使用 R8 及资源收缩，并用本地调试密钥签名。正式 release 不使用该密钥。发送端输出为 `apps/android-sender/build/outputs/apk/debug/android-sender-debug.apk`。
- Windows 需要保留 `build/portable/FlowLight` 整个目录。测试用 JDK 17 生成的本机开发镜像只供本机验证，正式分发需要按[发布清单](toolchain.md)更换和核对运行时、许可证。设置位于程序旁的 `data/config/settings.properties`。自检使用模拟 UI 数据，向 `data/temp` 写入两张渲染图。它不会采集桌面。
- Windows 上包含中文的工作路径会影响 JDK 17 工具读取参数文件。桌面构建在这种情况下使用 Gradle 用户缓存的独立子目录暂存中间产物，最后将程序复制到本工程的 `build/portable`。JVM 测试使用系统默认参数文件编码。未改系统编码或全局环境变量。
- 可通过 [New-DecoderSample.ps1](../tools/New-DecoderSample.ps1) 重建 [测试片](../apps/android-receiver/src/main/res/raw/calibration.mp4)。使用支持 libx264 和 drawtext 的 FFmpeg，以 `-FFmpeg` 指定可执行文件，以 `-Font` 指定含中文的字体。现成片段为 1280×720、30 FPS、AVC Constrained Baseline、无 B 帧、无音频。FFmpeg 只用于制作素材，应用没有携带 FFmpeg。

## 投影仪怎么复测

1. 安装接收端测试 APK，打开后按确认键。默认选中“播放测试片”。前两秒观察文字、细线和彩条，接下来六秒看圆点能否连续往返。播放时按返回可中止。
2. 完整播放后记录解码器、输出帧数、首帧提交、总用时和三次进程 PSS。再测两轮，区分首次与重复启动。只有系统能确认时才标记硬件解码，旧系统可能显示硬件加速状态未知。
3. 按上键、确认进入设置。选择“设备诊断”可查看系统 API、ABI、显示大小和内存。屏保可选 1、5、10、30 分钟或关闭。设置中的性能统计开关控制测试画面的规格提示，结束报告始终可见。
4. 首帧计时从工作线程准备本地素材开始，到第一个解码输出交给 Surface 为止。输出帧数不等于光学显示帧数。PSS 在解码前、第 120 个输出后和媒体资源释放后立即采样，未包含独立媒体服务。长时指标按 T14 另测。

## 已运行的检查

| 覆盖范围 | 结果 |
| --- | --- |
| 共享 JVM 测试 | 6 项通过。覆盖协议样本、无符号边界、截断与非法帧、等比例适配、中文设备名、五档偏好和旧值回退 |
| Android 构建 | 两端 debug Lint 无问题。接收端 benchmark APK 为 344,546 字节，通过 v2 签名验证。minSdk 24、targetSdk 37，无 JNI 库。运行时依赖图不含 Compose、CameraX 或扫码库 |
| T01、T13 部分 | API 24 x86 模拟器验证首页、默认焦点、遥控器上下与确认、返回、六项设置入口和诊断。debug 版验证中途停止、1 分钟屏保及按键唤醒。唤醒和返回后的截图与原首页一致 |
| T02、T14 部分 | API 24 x86 模拟器，约 1 GiB 内存，1280×720。系统软件解码器 OMX.google.h264.decoder。debug 连续两次完整播放，benchmark 单次结果见下表。未测 FFmpeg、硬件解码或 8 小时运行 |
| T08、T13 部分 | API 26 x86 模拟器启动发送端，展开五档画质并选择 720p，强制停止后重新打开仍为 720p，系统声音不可选 |
| T12、T13 部分 | Windows x64 打包并从不同工作目录启动自带运行时的离屏自检，退出码 0，渲染 860×560 和 375×730。检查了用户目录与 JVM 临时目录指向应用内。尚未完成干净机器、托盘、权限受限及 Process Monitor 写入验证 |

| 接收端 | 输出帧 | 首帧提交 | 用时 | 播放前 / 中 / 释放后 PSS |
| --- | ---: | ---: | ---: | --- |
| benchmark | 240 / 240 | 101 ms | 8020 ms | 11.6 / 22.1 / 12.7 MiB |
| debug 第一次完整测试 | 240 / 240 | 91 ms | 8008 ms | 14.3 / 23.8 / 14.5 MiB |
| debug 紧接重测 | 240 / 240 | 76 ms | 8006 ms | 15.2 / 24.7 / 15.2 MiB |

[接收端测试结果](testing/receiver-api24.png) · [手机重启后](testing/sender-api26.png) · [Windows 离屏渲染](testing/sender-windows.png)

## 待验证

- 坚果投影仪型号及硬解能力未知，ARMv7、ARM64 和 x86_64 仍缺安装测试。当前接收 APK 只含平台无关字节码及资源，引入原生软解后再做四 ABI 的动态库验证。
- 首次构建出现了 SDK 仓库 XML 版本兼容提示。发送端 debug 包保留了 AndroidX 的 graphics.path 原生库符号。未影响本次构建和两台模拟器启动，后续引入 NDK 时复查。接收端未包含该库。
- 下一步在 API 24 与桌面 JVM 验证 S1 配对候选，实现控制记录与媒体流分帧测试。设备发现、PIN、采集、加密通道、网络恢复和实时自适应均未实测。
