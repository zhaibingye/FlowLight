# 流光 FlowLight

**在投影仪上打开流光，在手机或电脑上点选设备，就能开始投屏。**

流光面向课堂、会议和家庭镜像，首要目标是让低配 Android 投影仪流畅显示课件和视频。设备通过局域网或用户已开启的热点直连。日常投屏无需账号、云端中转或互联网。

## 试用 1.0.0-rc.1

[下载 Android 和 Windows 候选版](https://github.com/zhaibingye/FlowLight/releases/tag/v1.0.0-rc.1) · [选包和常见问题](docs/rc1.md) · [源码与构建](docs/toolchain.md) · [更新记录](CHANGELOG.md)

| 设备 | 安装或构建 | 条件 |
| --- | --- | --- |
| 投影仪、电视、盒子 | `Receiver-Lite.apk` | Android 7.0+，优先试用系统 H.264 解码器 |
| 需要兼容解码的投影仪 | `Receiver.apk` | Android 7.0+，含四种架构的 H.264 软件解码库。与 Lite 二选一 |
| 安卓手机 | `Android.apk` | Android 8.0+。系统内音需 Android 10+ 及应用允许 |
| Windows 电脑 | [`Windows-x64.zip`](docs/rc1.md#在-windows-上使用) | 完整解压，使用最外层的 FlowLight.exe 启动 |

首次使用时，让投影仪和手机或电脑连入允许设备互访的同一网络。打开接收端，在发送端点选设备并输入投影上的六位码。公共场所可取消勾选“记住此设备”。共享整屏时可传系统声音，单个应用和单个窗口只传画面。

**从开发测试包迁移请先阅读[升级说明](docs/rc1.md#安装和升级)。** RC1 使用长期签名。Android 开发签名和长期签名不能互相覆盖。投影仪实机、实体热点和 8 小时长测暂未完成。见[验收记录](docs/performance.md#100-rc1-候选版)。同页的 `FlowLight-v1.0.0-rc.1-Source.zip` 附带 FFmpeg 源码，`SHA256SUMS-RC1.txt` 覆盖全部安装包和源码包。

## 本地开发与试用

本机可在 PowerShell 7.4 及以上运行 `.\tools\Use-FlowLight.ps1`，在当前终端使用这套 JDK、Android SDK 与测试工具。日常 Gradle 构建可以直接使用仓库里的 Wrapper。

第一次测试投影仪可先看[两步试机说明](docs/projector-check.txt)。准备了试机包时，先将 `01-U盘/FlowLight-Lite.apk` 拷到 U 盘，在投影仪上安装并运行 8 秒的本地解码测试。电脑或手机上的 60 秒音画测试片用于实际投屏，见[试机包生成与检查](docs/performance.md#投影仪离线试机包)。

用 JDK 25 LTS、Android SDK 37.2 和 Build Tools 37.0.0 在工程根目录运行 `./gradlew.bat :apps:android-receiver:assembleLite :apps:android-sender:assembleDebug`。需要 FFmpeg 软解兜底时，先[构建兼容解码库](platform/ffmpeg/README.md)，再运行 `./gradlew.bat :apps:android-receiver:assembleBenchmark`。三个包均使用测试签名，两种接收端装一个即可。

Windows x64 使用 Visual Studio 2026 Build Tools 与 JDK 25 LTS，运行 `./gradlew.bat :apps:desktop:portableZip`。生成的开发包位于 `build/distribution/windows/`。解压后从最外层的 `FlowLight.exe` 启动。选择显示器或单个窗口，点附近设备或填写投影仪上的 IP，首次按提示输入配对码。整屏可带系统声音，单窗口只传画面。

1. 投影仪与手机接入允许互访的同一网络。也可以先在系统设置里手动连接热点，实体热点仍待验证。
2. 投影仪打开「流光接收端」，留在等待页。手机点附近设备，或点「扫码连接」扫描投影上的二维码，找不到时可填等待页右下角的地址。
3. 首次连接在手机输入投影上新出现的六位码。在公共场所可以取消「记住此设备」。后续录屏仍需系统授权。Android 10 及以上可选系统内音，拒绝声音权限仍可传画面。
4. 点手机上的「停止投屏」或按遥控器返回键结束。接收端设置中可以撤销信任，手机也可在设备列表下方忘记设备。

建议先选「自动」。本版从最高 720p30 起步，连续活动且链路稳定至少 10 秒后，可尝试升至最高 1080p60。「原画」才会尝试 1440p 和 4K。需要高帧率时，固定分辨率档和原画都可按设备能力尝试 60 或 120 帧。旧接收端、Android 7–9 接收端、低内存或强制软解设备仍以 1080p30 为限。各端的「性能统计」默认关闭。

冻结和隐藏需要 0.4 或更高版本的接收端。试用时请避免展示敏感内容。没有手机时可在接收端播放约 8 秒的[本地测试片](docs/first-build.md)。

## 调整设置

- 手机默认投整屏。在提供「共享范围」的手机上，可先点「系统选择」，再在系统授权页选单个应用。若授权页只有整屏且不想展示整个手机，请取消。整个「系统选择」流程只传画面。
- 整屏投屏时，Android 10 及以上手机连接支持重配的接收端后，可在投屏页开关系统声音。只影响本次投屏。连接旧接收端时可能需要重建视频连接，画面会短暂停顿。
- Windows 的编码格式默认「自动」，优先使用 H.264。全局或设备偏好选 H.265 后，发送端会先检查两端能否处理当前规格。投屏页显示实际使用的编码。
- 在 Windows 附近设备页按 F5 可重新搜索。Esc 可以退出手动连接、取消配对或关闭设置。手机在手动连接和配对页可用系统返回键。断线前已冻结的画面在重连后可能显示黑屏，点「恢复画面」才会重新传输。

- 先勾选「记住此设备」完成配对。回到首页展开「已记住的设备」，选择「偏好」。未单独设置的选项始终跟随全局值。选择「恢复全局默认」保留配对，确认「忘记设备」会同时清除专属设置。
- 手机在「高级设置」、Windows 在「设置」中切换外观或检查更新。投影仪通过「设置 → 关于流光」手动检查。没有互联网也能投屏。
- Windows 仍需完整解压到可写目录。升级测试版前请保留旧目录，尤其是需要降级时。0.9 与本轮使用相同配置格式，更早版本可能无法读取带单设备偏好的配置。

## 目标界面

以下为设计稿，设备、连接码及计时均为示例。

![流光 Windows 与 Android 发送端深色首页。电脑左侧选择画面和声音，右侧选择设备。手机首先展示附近设备。](docs/design/01-Senders-Dark.png)

[浅色首页](docs/design/02-Senders-Light.png) · [投影仪待机页](docs/design/03-Receiver-Ready.png) · [查看全部九张界面稿](docs/ui-design.md)

## 投屏流程

1. 投影仪打开接收端，自动出现在附近设备中。无路由器时，先让投影仪连上手机或电脑热点。
2. 发送端选择整屏或受支持的单个窗口，点击目标设备。首次连接时，按投影上的提示在发送端输入六位配对码。Android 还需系统录屏授权。
3. 演示时可以冻结最后一帧，也可以隐藏画面。结束后，投影仪自动回到等待页。

| 客户端 | 首版目标 | 发布形式 |
| --- | --- | --- |
| Android 接收端 | Android 7.0+，ARMv7、ARM64、x86、x86_64 | 独立通用 APK，附各架构精简包 |
| Android 发送端 | 暂定 Android 8.0+，首测 ARM64 | 独立 APK |
| Windows 发送端 | 暂定 Windows 10 1903+，x64 | 自带运行环境的绿色 ZIP |

画质只有自动、480p、720p、1080p、原画五项。帧率和码率自动调节。4K 与 120 FPS 是目标上限，具体组合取决于采集、编码、网络、解码和显示能力。

## 设计与开发

| 想了解什么 | 从这里开始 |
| --- | --- |
| 第一版做什么，异常时如何表现 | [产品需求](docs/requirements.md) · [界面与交互](docs/ui-design.md) |
| 工程如何搭建，依赖版本如何选 | [工具链与依赖](docs/toolchain.md) · [架构与模块](docs/architecture.md) |
| 设备如何发现、配对和传输 | [发现与网络](docs/network.md) · [配对与信任](docs/security.md) · [FLP 1.0 兼容基线](docs/protocol.md) |
| 如何兼顾清晰与低负载 | [媒体管线](docs/media.md) · [性能及验收矩阵](docs/performance.md) |
| 从哪一步开发，哪些选择仍待验证 | [里程碑](docs/roadmap.md) · [决策记录](docs/decisions.md) |
| 如何贡献与复查变更 | [贡献指南](CONTRIBUTING.md) · [变更记录](CHANGELOG.md) |

[RC1](docs/rc1.md)仍有未验项目，详见[逐项验收记录](docs/performance.md#100-rc1-候选版)。原始目标见[原始里程碑](docs/roadmap.md#原始里程碑)。

## 许可

流光采用 [GNU GPL v3.0](LICENSE)，项目标识使用 `GPL-3.0-only`。第三方库和运行时按各自许可证分发。见 [RC1 分发记录](docs/distribution-rc1.md)及[构建要求](docs/toolchain.md)。
