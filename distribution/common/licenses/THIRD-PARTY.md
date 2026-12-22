# 流光 FlowLight · 第三方声明

流光项目使用 GNU GPL 第 3 版。Windows 便携目录附有 LICENSE，Android 包在 assets/licenses 下附有 GPL-3.0.txt。项目主页为 https://github.com/zhaibingye/FlowLight 。

本目录的 modules.txt 记录当前客户端的运行时依赖图，包含传递依赖、版本约束以及 Android 端裁剪前的二维码库坐标。构建工具、平台系统组件与实际随包原生库需单独核对。R8 可能移除未使用的代码。

## Apache License 2.0

下列项目按本客户端 modules.txt 所列范围使用，许可全文见 Apache-2.0.txt。

- Android Open Source Project 的 AndroidX 组件，https://android.googlesource.com/platform/frameworks/support/
- JetBrains 的 Kotlin、kotlinx、Annotations、Compose Multiplatform、AndroidX 多平台组件、JBR API、Skiko，https://github.com/JetBrains 和 https://github.com/Kotlin
- Google Gson、Error Prone 注解与 Guava ListenableFuture，https://github.com/google
- JSpecify，https://github.com/jspecify/jspecify
- ZXing，https://github.com/zxing/zxing 。Android 构建仅打包基础类型、通用组件与二维码部分，详见工程根目录的 qrCodeJar 任务。

## Bouncy Castle

bcprov 以及 Windows 使用的 bcpkix、bcutil 由 The Legion of the Bouncy Castle Inc. 提供。随附的 BouncyCastle.md 来自当前版本的 META-INF/LICENSE.md，保留版权声明及许可全文。https://www.bouncycastle.org/about/license/

## 平台组件

兼容接收端另附 FFmpeg 说明和许可。Windows 便携目录另附 Skia 声明，实际 Java 运行时的许可与第三方声明位于 bin/runtime/legal。
