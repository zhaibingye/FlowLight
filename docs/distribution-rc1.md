# RC1 分发记录

[下载页](https://github.com/zhaibingye/FlowLight/releases/tag/v1.0.0-rc.1) · [安装说明](rc1.md) · [验证范围](performance.md#100-rc1-候选版)

本次免费预发布保留 [v1.0.0-rc.1](https://github.com/zhaibingye/FlowLight/tree/v1.0.0-rc.1) 标签和首批三个附件。标签固定应用代码。补充的源码包同步更新许可说明、文档、声明的换行规则和便携包检查。应用、协议、依赖版本及 Android 签名均未更改。

## 下载和复核

- `SHA256SUMS-RC1.txt` 覆盖手机端、Lite、兼容通用包、四个单架构包、Windows x64 便携包和源码包。原 `SHA256SUMS.txt` 仍可验证首批两个 APK。
- Android 使用[两份长期签名](../distribution/signers.txt)。六种接收端共用签名和包名。Windows ZIP 使用 SHA-256 校验，没有 Windows 发布者签名。
- 应用代码遵循 [GPLv3](../LICENSE)。对应源码以 [FlowLight-v1.0.0-rc.1-Source.zip](https://github.com/zhaibingye/FlowLight/releases/download/v1.0.0-rc.1/FlowLight-v1.0.0-rc.1-Source.zip) 在同页免费提供。保留源码与二进制的共同下载入口。GitHub 自动生成的仓库快照不包含上游 FFmpeg 归档。
- 三端的公共说明见[第三方声明](../distribution/common/licenses/THIRD-PARTY.md)。分发时保留对应许可、版权及适用的上游 NOTICE。构建和签名参见[工具链](toolchain.md#rc1-发布构建)。

## 兼容接收端

兼容版使用 [FFmpeg](https://ffmpeg.org/legal.html) 9.1 的 libavcodec、libavutil、libswscale，按 LGPL 2.1 或更新版本提供。四架构均关闭 GPL 专用组件、nonfree 和联网，仅启用 H.264 解码。Lite 不含 FFmpeg。签名 APK 内的 `assets/licenses` 保留[组件说明](../platform/ffmpeg/notices/licenses/FFmpeg.md)与 LGPL 全文。

这三个静态库与流光 JNI 桥接代码链接为可替换的 `libflowavc.so`。按 [LGPL 2.1 第 6 条](https://www.gnu.org/licenses/old-licenses/lgpl-2.1.html)提供可重链接的材料。源码包中 `third-party` 目录包含未修改的 FFmpeg 原始归档、[上游签名](https://ffmpeg.org/download.html)和四份配置摘要。完整参数见 [build-avc.sh](../tools/build-avc.sh)。按[重建说明](../platform/ffmpeg/README.md)可修改、重新链接、组装 APK 并用自己的密钥签名。安装自签包时注意签名不同会影响覆盖升级。

软件许可与编解码专利各有适用范围。此次核对涵盖软件版权许可和源码供应。未取得或承诺全球 H.264 专利许可，也未以免费发布推定免责。分发地区、用途及规模改变时，应另查 [AVC/H.264 许可计划](https://www.via-la.com/licensing-programs/avc-h-264/)及当地适用要求。

## Windows x64

便携包只增补 `licenses/Skiko-NOTICES.txt` 和更新 `licenses/Windows.md`。压缩包内程序及运行时文件与本地 RC1 包逐字节一致。保留完整目录，不带用户数据。

- [制品表](../distribution/desktop/licenses/artifacts.txt)核对 48 个外部 JAR 及 3 个 Skiko 文件。[Skiko 构建参数](https://github.com/JetBrains/skiko/blob/v0.156.1/skiko/gradle.properties)指定 Skia m156-6416302ae5。对照 [Skia 构建脚本](https://github.com/JetBrains/skia/blob/m156-6416302ae5/tools/skia_release/build.py)和 [DEPS](https://github.com/JetBrains/skia/blob/m156-6416302ae5/DEPS)补齐[图形组件声明](../distribution/desktop/licenses/Skiko-NOTICES.txt)，包含部分可选组件。锁定的 ICU 78.2 许可和原包文件相同。
- Oracle JDK 25.0.5.1 生成 11 模块的 jlink 运行时。运行时原样随包免费分发，保留模块许可。按 [Oracle NFTC](https://www.oracle.com/downloads/licenses/no-fee-license.html)及 [JDK FAQ](https://www.oracle.com/java/technologies/javase/jdk-faqs.html)执行，包括随附该运行时的产品及相关服务的收费限制。应用自身仍按 GPLv3 提供。见[随包说明](../distribution/desktop/licenses/Windows.md)。
- 运行时内 49 个 Microsoft DLL 与 Oracle JDK 自带文件一致。启动器和媒体桥使用 MSVC 发布配置静态链接 CRT，未另附调试库或开发工具。参见[构建命令](../tools/build-windows.cmd)和 [Visual Studio 分发清单](https://learn.microsoft.com/en-us/visualstudio/releases/2026/redistribution)。
