# 工具链与依赖基线

[项目入口](../README.md) · [模块边界](architecture.md) · [首次构建检查](roadmap.md)

**三端开发构建已通过。** 当前采用的插件和直接依赖见[版本目录](../gradle/libs.versions.toml)，首次验证范围见[构建记录](first-build.md)。[本地打包与复查](m9.md)已接入运行时依赖清单和产物校验。本次免费预发布的范围见[RC1 分发记录](distribution-rc1.md)。正式版需按实际依赖重新核对。

## 构建基线

| 用途 | 项目选择 | 依据 |
| --- | --- | --- |
| JVM 与打包 | JDK 25 LTS x64。Gradle、Kotlin 工具链、JNI 头文件、jlink 和 jpackage 全程使用同一 JDK | [Gradle 兼容表](https://docs.gradle.org/current/userguide/compatibility.html) · [Android JDK 指南](https://developer.android.com/build/jdks) |
| Kotlin、KMP 与 Compose 编译器 | 2.5.0 | [KMP 兼容表](https://kotlinlang.org/docs/multiplatform/multiplatform-compatibility-guide.html)列出的最高完整支持组合为 Gradle 9.8.1 和 AGP 9.4.1 |
| Gradle Wrapper | 9.8.1，使用精简的 bin 发行包，已设置 SHA-256 | 使用[官方 Wrapper 任务](https://docs.gradle.org/current/userguide/gradle_wrapper.html)生成并核对发行包和 Wrapper JAR |
| AGP | 9.4.1，应用和 KMP Android 库插件保持同版 | [AGP 9.4 兼容表](https://developer.android.com/build/releases/agp-9-4-0-release-notes) · [Android KMP 插件](https://developer.android.com/kotlin/multiplatform/plugin) |
| Android SDK | compileSdk 37.2、targetSdk 37、Build Tools 37.0.0、Platform Tools 37.0.3 | 接收 minSdk 24，发送 minSdk 26，保留现有[本地网络权限](https://developer.android.com/privacy-and-security/local-network-permission)处理 |
| Android 原生库 | [NDK r30 LTS](https://developer.android.com/ndk/downloads) 30.0.16248370 | 使用 NDK Clang 编译四种 ABI，目标 API 24，检查[16 KB 页面对齐](https://developer.android.com/guide/practices/page-sizes) |
| UI | Compose Multiplatform 1.13.0，只有发送端依赖 Compose | [JetBrains 发布记录](https://github.com/JetBrains/compose-multiplatform/releases/tag/v1.13.0) · [Compose 分发](https://kotlinlang.org/docs/multiplatform/compose-native-distribution.html) |
| Windows 原生 | Visual Studio 2026 Build Tools、MSVC x64、Windows 11 SDK | 使用微软 [vswhere](https://github.com/microsoft/vswhere/wiki/Find-VC) 查询含 C++ 工具的最新正式版，不依赖固定安装位置。直接运行 cl.exe，不要求 CMake 或 Ninja |
| IDE | 可选 [Android Studio 稳定版](https://developer.android.com/studio/releases) | 将 Gradle JVM 指向 JDK 25，命令行使用仓库内 Wrapper |

桌面与共享 JVM 分支输出 Java 25 字节码。Android 分支保留 Java 17 目标级别供 D8 和 R8 处理，打包后是 DEX 文件。构建不需要安装另一个 JDK。禁止 Gradle 自动下载工具链，旧终端继承的 JAVA_HOME 若已失效，Windows 启动脚本会在本次调用中改用 PATH 中的 Java。

## Windows 首次配置

1. 使用已安装的 JDK 25 LTS x64。新机器从 [Oracle](https://www.oracle.com/java/technologies/downloads/#java25) 或 [Eclipse Temurin](https://adoptium.net/temurin/releases/?version=25) 的官方渠道安装当前补丁。运行 `java -version`、`javac -version` 和 `.\gradlew.bat --version`，检查启动器与守护进程。
2. 安装 [Microsoft Build Tools](https://learn.microsoft.com/en-us/visualstudio/install/use-command-line-parameters-to-install-visual-studio)。下面的 WinGet 命令选择微软的稳定通道、最新 x64/x86 工具集及推荐的 Windows SDK。已安装对应组件的机器跳过这一步。
3. 从 [Android 官方下载页](https://developer.android.com/studio#command-tools) 取得 Windows 命令行工具，按[官方目录布局](https://developer.android.com/tools/sdkmanager)把 bin、lib 等放在 SDK 的 `cmdline-tools/latest/` 内。使用 [Android CLI](https://developer.android.com/tools/agents/android-cli/commands/sdk_install) 安装稳定组件，按提示阅读并确认 SDK 许可。下例仅为当前进程设置路径。

```powershell
winget install --id Microsoft.VisualStudio.BuildTools --exact --source winget --override "--wait --passive --norestart --add Microsoft.VisualStudio.Workload.VCTools --add Microsoft.VisualStudio.Component.VC.Tools.x86.x64 --add Microsoft.VisualStudio.Component.Windows11SDK.26100"
$sdk = Join-Path $HOME 'develop/Android/Sdk'
& "$sdk/cmdline-tools/latest/bin/android.exe" --no-metrics "--sdk=$sdk" sdk install platform-tools "platforms;android-37.2" "build-tools;37.0.0" "ndk;30.0.16248370"
```

仓库根目录的 `local.properties` 用 `sdk.dir=` 指向实际 SDK 目录。建议使用正斜杠，此文件不提交。无需持久修改机器级环境变量。生成兼容接收端前先按[原生库说明](../platform/ffmpeg/README.md)准备源码和 GNU Make。普通构建与自检命令见[当前验证记录](jdk25.md)。

### 构建开发包

完成上述配置后，在仓库根目录用 PowerShell 运行所需的命令。开发用 APK 采用测试签名，安装前请注意与[发布版的签名区别](rc1.md#安装和升级)。

| 开发包 | 命令 |
| --- | --- |
| 轻量接收端与手机发送端 | `./gradlew.bat :apps:android-receiver:assembleLite :apps:android-sender:assembleDebug` |
| 兼容接收端 | 先[构建 FFmpeg 解码库](../platform/ffmpeg/README.md)，再运行 `./gradlew.bat :apps:android-receiver:assembleBenchmark` |
| Windows x64 便携包 | `./gradlew.bat :apps:desktop:portableZip`，ZIP 在 `build/distribution/windows/` |

### 本机终端

在项目根目录执行 [Use-FlowLight.ps1](../tools/Use-FlowLight.ps1) 可为本次 PowerShell 会话配置命令行工具。该脚本读取本机 JDK 和 `sdk.dir`，检查版本并把对应的命令加入本次会话的 PATH。无需管理员权限，关闭终端后失效。Gradle 构建不依赖这个额外步骤。

Windows 测试片生成和解码分析可选用 [FFmpeg 官网列出的 Windows 发行包](https://ffmpeg.org/download.html)。本机取 [Gyan 的 9.1 稳定版 Essentials](https://www.gyan.dev/ffmpeg/builds/)，按发行方 SHA-256 核验，放在用户开发目录的 `FlowLight/ffmpeg-9.1-essentials_build`。这套命令行工具仅供开发测试，不随客户端分发。Android 兼容解码库单独从签名源码编译。

## 直接依赖与边界

| 候选坐标或组件 | 版本 | 角色和约束 |
| --- | --- | --- |
| `org.jetbrains.kotlinx:kotlinx-coroutines-core` | [1.11.0](https://github.com/Kotlin/kotlinx.coroutines/releases) | 会话任务和状态流。按平台需要加同版 Android 或 Swing 分发器 |
| `org.jetbrains.kotlinx:kotlinx-serialization-json` | [1.13.0](https://github.com/Kotlin/kotlinx.serialization/releases) | 控制消息和配置。二进制媒体不走 JSON |
| `com.google.zxing:core` | [3.5.4](https://github.com/zxing/zxing/releases) | [Apache-2.0](https://github.com/zxing/zxing/blob/master/LICENSE)。Gradle 的 qrCodeJar 仅保留基础类型、公共组件和二维码，无额外 ABI 库。接收端本地生成，手机用平台 Camera2，在用户点扫码时申请权限 |
| `org.bouncycastle` 的 bcprov-jdk18on、bcpkix-jdk18on | [1.87](https://www.bouncycastle.org/download/bouncy-castle-java/) | M2 使用 bcprov 的 JPAKEParticipant，M4 增加 bcpkix 为 Windows 本地身份签发自签名证书。沿用系统 TLS 提供方。按 [Bouncy Castle 许可](https://www.bouncycastle.org/about/license/)保留声明 |
| `com.google.code.gson:gson` | [2.13.2](https://github.com/google/gson) | M2 在 Android/JVM 共用层使用严格的 JsonReader 读取有限的控制对象，不使用反射映射业务类。[Apache-2.0](https://github.com/google/gson/blob/main/LICENSE) |
| `androidx.annotation:annotation` | 1.9.1 | 仅 android-media 编译期的 API 约束，Apache-2.0。M2 新引入的直接依赖均无需增加原生 ABI 库，R8 包大小与实测平台见[双端记录](m2.md) |
| FFmpeg | [9.1](https://ffmpeg.org/download.html)，9.1 稳定分支 | 接收端 H.264 软解与必要的像素转换，动态库按需加载。首发前复核该分支安全更新 |

首轮不引入数据库、WebRTC、网络服务框架、云 SDK 或额外 UI 框架。版本入口使用 Gradle version catalog。平台库按 Android SDK、Windows SDK 和 JDK 提供。Android 应用采用 AGP 内置 Kotlin，发送端还使用 AndroidX Activity Compose 1.12.2 和 Core KTX 1.16.0。两者均仅用于手机端，按 Apache-2.0 清点。

## 环境核查快照

本机使用 Oracle JDK 25.0.5.1、命令行工具 24.0、Android CLI 1.1.17205650、VS Build Tools 18.13.2、MSVC 14.52.37025、Windows SDK 10.0.26100.0。见[迁移与验证结果](jdk25.md)。RC1 的 Windows 便携包使用 Oracle JDK 生成的运行时。更换构建机、发行版或分发方式时应重新核对随包条款。

## 反复投屏和资源采样

在 Windows 上执行 `./gradlew.bat :apps:desktop:prepareAndroidProbe` 后，可使用 [Test-Lifecycle.ps1](../tools/Test-Lifecycle.ps1) 做合成发送与 JVM 接收回环。脚本使用当前开发包的运行库、测试类和本机 JDK 25，输出位于 `build/verification/lifecycle/`。不需要投影仪、录屏权限或麦克风。详见[复测命令和计数含义](m13.md)。Windows CI 配置了 3 轮短测。

## Windows 便携包核对

[第五轮评估](m14.md)增加了对随包文件的独立检查。改动桌面依赖时，先刷新并审查依赖图，再按以下步骤核对。

1. 运行 `./gradlew.bat :apps:desktop:portableZip :verifyRuntimeInventory`，用 `build/portable/FlowLight/bin/app/FlowLight.cfg` 核对实际加载的 JAR。对照 Gradle 已解析制品的原始文件和 SHA-256，同名文件用内容和组名区分。
2. 从上游 Skiko 制品逐个比对 DLL、校验文件及 ICU 数据，核对重打包后的 JAR 仅保留上游清单。检查许可和第三方声明，人工审查后更新 [artifacts.txt](../distribution/desktop/licenses/artifacts.txt)。清单中的文件名省略构建生成的散列后缀。禁止直接从未知来源的 ZIP 重建信任基准。
3. 运行 [Test-Portable.ps1](../tools/Test-Portable.ps1)，传入 `-Package` 和 `-ExpectedVersion`。CI 的 `-InspectOnly` 只解压检查。完整自检在本地临时副本验证启动、写入失败和错误包，结束后清理。独立核对已解压的本地包可执行 `./tools/Test-WindowsInventory.ps1 -Install build/portable/FlowLight`。

## 本地测试包

在已准备好四架构 FFmpeg 及其原始压缩包、签名文件的 Windows Git 工作树中运行 `.\tools\Build-Distribution.ps1`。输出放在 `build/artifacts/`。单独执行 `:apps:desktop:portableZip` 时只写入 `build/distribution/windows/`。详见[构建参数、CI 与复测步骤](m9.md)。

用 `.\gradlew.bat :runtimeInventory` 查看 `build/inventory/` 下的依赖变化。升级前对照 `distribution/<客户端>/licenses/modules.txt` 复查新增坐标、对应 POM、随包声明和原生依赖。更新清单后运行 `:verifyRuntimeInventory`。此任务也核对接收端没有引入 Compose、CameraX 或 Skiko。

RC1 同时检查 release 和 liteRelease，合计 7 个未签名包。运行各 Android 模块 Release Lint 及 Lite Release Lint。CI 不获取私钥，不上传制品。

## RC1 发布构建

检出 `v1.0.0-rc.1`。按本文准备 JDK 25 与 SDK，在工程根目录运行以下命令。Lite 和手机端不需要 FFmpeg。Linux 使用 `./gradlew`。

```powershell
./gradlew.bat '-Pflowlight.abiSplits=true' :apps:android-receiver:assembleLiteRelease :apps:android-sender:assembleRelease
```

输出分别位于 `apps/android-receiver/build/outputs/apk/liteRelease/` 和 `apps/android-sender/build/outputs/apk/release/`。使用自己的证书按 [Android 签名说明](https://developer.android.com/tools/apksigner)签名。自建应用不继承项目的发布身份。

维护者在 Windows 上准备好[兼容解码库](../platform/ffmpeg/README.md)后运行 `./tools/Build-Distribution.ps1`，再运行 `./tools/Sign-AndroidRelease.ps1`。后者只签刚通过检查的 7 个未签名输出，并复核 [公开证书 SHA-256](../distribution/signers.txt)。签名包位于 `build/signed/<版本>/`，现有输出不会被覆盖。只发布[本次说明](rc1.md)列出的文件。签名、校验与 GitHub 上传分开执行。

### 签名材料管理

- 首次建立身份时使用 `tools/New-AndroidSigningKeys.ps1`。已有证书时沿用原身份。接收端和发送端使用独立的 PKCS12 文件，别名依次为 `flowlight-receiver`、`flowlight-sender`。存储目录为当前用户开发目录的 `FlowLight/signing`。
- 与证书库配套的密码文件由当前 Windows 账户保护。仅复制这几个文件到新电脑无法保证能恢复签名。更换设备或重装系统前，应在原账户下将密钥库重新导出为使用独立备份口令保护的副本，并验证其证书指纹。密钥、口令和任何私有备份均不得加入仓库、日志或 Release。
- 参考 [Android 签名与升级](https://developer.android.com/studio/publish/app-signing)。验签成功只表示对应证书签署的包通过检查，设备安装升级需单独验证。

## 首次构建与发布要求

1. 在独立的本地环境设置 SDK 路径，保留开发者现有工具。首次同步核对实际 Gradle JVM、AGP、KGP、R8、依赖图及目标 SDK。对 API 24 和 26 分别做 Release 安装验证。
2. 接收端默认生成通用 APK，另发 `armeabi-v7a`、`arm64-v8a`、`x86`、`x86_64` 四个包。检查每个包的动态库与 JNI 匹配，检查 ELF 和 APK 16 KB 对齐。统一签名和版本策略。Android 发送端独立包名和签名管理。
3. Windows 经 `createDistributable` 生成应用目录，附自带运行时、依赖声明与 x64 原生库，封装 ZIP。只在干净机器验证通过后发布。详见[便携版约束](architecture.md)。
4. 每版随包提供 GPLv3 文本、第三方许可清单和与二进制对应的可重建源码及脚本。FFmpeg 关闭 GPL 与 nonfree 可选组件，保留 LGPL 许可、原始源码、补丁、实际配置与替换或重链接说明。按[官方许可清单](https://ffmpeg.org/legal.html)复核并单独评估媒体专利。运行时和原生依赖分别清点分发条件。签名材料、真实配对凭据和个人路径不进仓库。
5. 拟用文件名 `FlowLight-v1.0.0-Android.apk`、`FlowLight-v1.0.0-Receiver.apk`、`FlowLight-v1.0.0-Receiver-arm64-v8a.apk` 等及 `FlowLight-v1.0.0-Windows-x64.zip`。同一 Release 给出校验摘要、兼容表与已知问题。
