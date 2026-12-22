# 0.6.0-alpha.2 · JDK 25 开发环境与本地验证

[项目入口](../README.md) · [安装与版本选择](toolchain.md) · [四种 ABI 解码库](../platform/ffmpeg/README.md) · [测试矩阵](performance.md)

本地开发版，Android versionCode 10。沿用现有投屏协议、应用包名与系统最低版本。本轮适配开发工具和打包方式，没有把 0.7 的性能目标计入完成范围。

## 在本机工作

Windows 开发目录位于当前用户的 `develop` 下，SDK 在 `Android/Sdk`，解码库源码和工具在 `FlowLight`。开发者路径只写在本机忽略的 `local.properties`，源码无个人路径。构建和测试使用系统已安装的 JDK 25 LTS，不需要安装全局 Gradle。

```powershell
.\tools\Use-FlowLight.ps1
.\gradlew.bat --version
.\tools\build-avc.cmd
.\gradlew.bat :shared:core:allTests :shared:transport:jvmTest :apps:desktop:test :apps:desktop:prepareAndroidProbe :apps:desktop:portableZip :apps:android-receiver:assembleLite :apps:android-receiver:assembleBenchmark :apps:android-sender:assembleDebug :apps:android-receiver:lintDebug :apps:android-sender:lintDebug :platform:android-media:lintDebug
.\tools\Test-Portable.ps1 -Package build/artifacts/FlowLight-Windows-x64-0.6.0-alpha.2-local.zip
```

首次解析依赖需要网络。缓存齐备后在 Gradle 命令末尾加 `--offline --rerun-tasks` 可强制离线重编。只构建精简接收端时无需 NDK、FFmpeg 或 Windows C++ 工具。

## 适配细节

- Gradle 启动器与守护进程均使用 Oracle JDK 25.0.5.1。Windows 脚本会跳过指向已删除目录的 JAVA_HOME，优先保留有效的显式配置。Gradle 禁止自动下载额外 JDK。KMP 的 JVM 字节码主版本号为 69，Android 分支为 61。后者只描述 D8、R8 的输入格式。
- 组合版本按 [KMP 兼容矩阵](https://kotlinlang.org/docs/multiplatform/multiplatform-compatibility-guide.html)选取。版本目录在 [libs.versions.toml](../gradle/libs.versions.toml)。Gradle 9.8.1 官方 bin 发行包和 Wrapper JAR 均核对过 SHA-256。Windows 脚本和 Kotlin 源码已适配新版工具的返回值检查与输入框接口。
- Windows JNI 头文件取自运行 Gradle 的 JDK。两个 C++ 编译入口都经 vswhere 查找 C++ 工具集。便携包只构建 app-image，禁用 Compose 额外下载的 WiX。JDK 工具目录供 jpackage 使用，便携运行时显式允许 JNI。
- Android 兼容包使用独立编译的 H.264 解码器。NDK Clang 配合 MSVC 环境处理构建时的本机程序，不再依赖旧环境的 GCC。FFmpeg 源码签名、许可证和配置见[重建说明](../platform/ffmpeg/README.md)。

## 验证记录

清理临时 Gradle 发行包并停止引导阶段的守护进程后，用仓库 Wrapper 强制离线重编全部 340 个任务，全部通过。逐个比对兼容 APK 内的四个原生库，哈希与本次 FFmpeg 9.1 编译结果一致。四个测试包均已生成 SHA-256 清单，上一版四个产物的哈希保持不变。

| 项目 | 本机结果 |
| --- | --- |
| 开发终端 | 用失效的旧 JAVA_HOME 和有效的 Java 25 PATH 验证 Wrapper 启动及开发脚本。重复加载脚本后 PATH 不变 |
| JVM 与 Android 主机测试 | 共享核心分别在 JVM 和 Android 主机任务各运行 8 项，传输模块 JVM 46 项，Windows 9 项，共 71 次测试执行。Android 主机测试在开发机运行 |
| 静态检查 | Android 接收端、发送端和媒体模块的 Debug Lint 均无错误及警告 |
| 原生库 | ARMv7、ARM64、x86、x86_64 均以 FFmpeg 9.1 编译，仅启用 H.264 解码器。四组配置报告均为 LGPL 2.1 或更新版本。每个 ELF 的三个 LOAD 段均按 16 KiB 对齐，命令行入口再次链接后的哈希一致 |
| Android 包 | 三个测试 APK 均验证签名和对齐，确认最低 API 24 / 24 / 26。Lite 不打包 JNI。兼容接收端包含四 ABI 和 FFmpeg 许可 |
| Windows x64 | JNI、原生启动器和窗口测试程序编译通过。便携 ZIP 隔离验证覆盖配置目录不可写、两轮启动、两张合成预览及临时目录清理。测试进程无 JAVA_HOME，PATH 仅含系统目录 |
| 测试素材 | Windows FFmpeg 9.1 解码 60 秒校准片，得到 1800 帧、27 个白帧和 9 次提示音。Windows 合成 HEVC 样本解出 62 帧。上述数字仅用于验证本机样本 |

**已知提示**　Windows 工程目录含中文，保留 AGP 实验选项 `android.overridePathCheck`。Gradle 还报告 Android 插件调用了计划在 Gradle 11 移除的 `Configuration.setVisible`。两条提示均保留可见。

**未测范围**　本轮没有启动 Android 设备或模拟器，未复测手机配对输入、遥控器、实际画面、系统声音、实体热点、ARM 设备和长时间投屏。Windows 包为使用本机 Oracle JDK 的开发版本，Android 包为测试签名。没有发布正式版本。
