# 流光 Windows x64 本地开发包

Skiko 的 Windows x64 图形库使用 Skia。Skia 版权与许可见 Skia.txt，来源为 https://github.com/google/skia/blob/main/LICENSE 。

图形运行库随附的 `icudtl.dat` 使用 ICU 78 数据。随包提供 [ICU 声明](ICU-78.txt)，取自 [Unicode ICU 78.1](https://github.com/unicode-org/icu/blob/release-78.1/LICENSE)。数据条目中的主版本不能单独确定供应商使用的具体修订版。

`artifacts.txt` 逐行列出 SHA-256、依赖坐标和随包文件名，省略构建工具添加到 JAR 名称末尾的散列。Skiko 分拆为只含清单的 JAR、Windows 图形库、校验文件和 ICU 数据。流光自己的四个模块、启动器、媒体库和随包 Java 运行时另行核对。

本地开发包以构建机的 JDK 25 生成裁剪运行时。运行时模块见 bin/runtime/release，相关条款见 bin/runtime/legal/java.base/LICENSE 和其他模块的 legal 文件。构建时使用的 JDK 发行方、版本和随包组件应在公开分发前一并复核。

本次包仅用于本地测试。完整解压到可写目录后，使用最外层的 FlowLight.exe 启动。
