# 流光 Windows x64 便携版

完整解压到可写目录，使用最外层的 `FlowLight.exe` 启动。应用程序按 GNU GPLv3（便携包根目录的 `LICENSE`） 发布。[项目发布页](https://github.com/zhaibingye/FlowLight/releases)提供同版源码包和校验清单。第三方软件各自保留原许可，参见同目录的 `THIRD-PARTY.md`。

## 图形和字体

[Skiko 0.156.1](https://github.com/JetBrains/skiko/blob/v0.156.1/skiko/gradle.properties) 使用 [Skia m156-6416302ae5](https://github.com/JetBrains/skia/tree/m156-6416302ae5)。随包提供 [Skia 许可](Skia.txt)、[Skiko NOTICE 和图形组件声明](Skiko-NOTICES.txt)。声明包含上游可选组件，具体启用范围取决于平台和链接配置。

This software is based in part on the work of the Independent JPEG Group.

`icudtl.dat` 使用 ICU 78 数据。Skia 的[依赖清单](https://github.com/JetBrains/skia/blob/m156-6416302ae5/DEPS)锁定 Chromium 的 [ICU 78.2](https://chromium.googlesource.com/chromium/deps/icu/+/d578f2e8b7bd5938e21cfb6bf15c079e0aa5b738/README.chromium)。见[随包 ICU 许可](ICU-78.txt)。

[制品清单](artifacts.txt)逐行列出 SHA-256、依赖坐标和随包文件名，省略构建工具添加到 JAR 名称末尾的散列。Skiko 运行库分拆为只含清单的 JAR、Windows 图形库、校验文件和 ICU 数据。流光四个模块、启动器、媒体库和 Java 运行时另行核对。

## Java 运行时

RC1 免费便携包的 `bin/runtime` 由 Oracle JDK 25.0.5.1 的 jlink 生成，保留原样。模块见 `bin/runtime/release`，适用条款见 `bin/runtime/legal/java.base/LICENSE`（Oracle NFTC） 和各模块的 `legal` 文件。随运行时一起保留其 Microsoft VC 和 UCRT 组件。

按此许可再分发 Oracle 运行时须保留原样及适用条款，对分发或使用不得收费，含捆绑产品或涉及使用该分发运行时的服务收费。参见 [Oracle 许可说明](https://www.oracle.com/java/technologies/javase/jdk-faqs.html)。这些条件只针对随附的 Oracle 软件。自行构建时可选择其他兼容的 JDK 并核对其许可。
