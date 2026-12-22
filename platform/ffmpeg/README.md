# H.264 兼容解码库

[返回构建记录](../../docs/m3.md) · [编译脚本](../../tools/build-avc.sh) · [JNI](avc.c)

本目录的桥接代码遵循项目 GPLv3。独立的 `libflowavc.so` 包含由 [FFmpeg](https://ffmpeg.org/) 项目提供的 libavcodec、libavutil 和 libswscale 代码。本轮没有改动 FFmpeg 源文件。启用静态组件仅用于链接这一个可替换的 JNI 动态库。构建关闭 FFmpeg 的 GPL 专用组件、nonfree、联网、容器、音频解码和程序入口。各架构配置报告为 LGPL 2.1 或后续版本，参见[上游说明](https://ffmpeg.org/legal.html)。该构建仅开启 H.264 解码器。

## 本地重建

取 [FFmpeg 9.1 源码](https://ffmpeg.org/releases/ffmpeg-9.1.tar.xz) 和[分离签名](https://ffmpeg.org/releases/ffmpeg-9.1.tar.xz.asc)，按[官方签名说明](https://ffmpeg.org/download.html)核对发布者指纹和签名。本轮源码包 SHA-256 为 `1a4d394ae63d190a526cd052eb4415c156b5c5e2df37efab41a7de0b8fde2433`。解压到独立目录，首次构建或变更源码、NDK、编译参数后使用新的工作目录。

### Windows

准备[项目工具链](../../docs/toolchain.md)、Git for Windows 和 [MSYS2 GNU Make](https://packages.msys2.org/packages/make)。已有 MSYS2 环境可用 `pacman -S make`。本机在用户开发目录使用 MSYS2 官方 4.4.1-3 包内的 make.exe 和 Git Bash。用仓库根目录下的 [Windows 入口](../../tools/build-avc.cmd) 初始化 MSVC，再调用 [Bash 构建脚本](../../tools/build-avc.sh)。NDK Clang 使用 MSVC 和 Windows SDK 构建本机辅助程序，Android 动态库按各自目标架构交叉编译。

```powershell
.\tools\build-avc.cmd
.\gradlew.bat :apps:android-receiver:assembleBenchmark
```

入口默认使用 `%USERPROFILE%\develop\FlowLight` 下的 `ffmpeg-9.1`、`avc-91-r30` 和 `make-4.4.1-3\usr\bin\make.exe`。可在本次终端分别用 `FFSRC`、`AVC_BUILD` 和 `MAKE` 覆盖。Git 安装在自定义位置时用 `GIT_BASH` 指定 bash.exe。脚本优先读取指定的 `NDK`，否则根据 `local.properties` 或 `ANDROID_HOME` 定位 NDK r30 LTS。

### Linux

```bash
export NDK="$ANDROID_HOME/ndk/30.0.16248370"
export FFSRC="$PWD/.local/ffmpeg-9.1"
export AVC_BUILD="$PWD/.local/avc-91-r30"
bash tools/build-avc.sh
./gradlew :apps:android-receiver:assembleBenchmark
```

脚本生成 `generated/jniLibs/<ABI>/libflowavc.so` 和 `generated/assets/licenses/FFmpeg-LGPL-2.1.txt`，均不提交。指定 `ABIS=x86_64` 可只构建单一目标。改用自编译库时保留 JNI 方法及参数约定，替换生成目录内对应 ABI 的动态库，再重新组装并用本人测试签名安装。精简包使用 `assembleLite`，无需执行原生构建。正式分发前需同步提供对应的应用源码、上游源文件、构建脚本、修改说明和许可声明。

从 0.9 起，Make 的 `ECFLAGS` 将编译期源路径映射为 `ffmpeg`，避免错误信息带出开发机路径。切换旧构建目录时请使用空目录重编四种架构。Gradle 打包前可以按[验证说明](../../docs/m9.md)复查生成库。

## 运行范围

兼容包默认使用系统 MediaCodec。H.264 解码器无法创建或初始化时才加载 FFmpeg，设置也允许强制使用。要求 8 位 4:2:0，按协商的画面尺寸输出到 ANativeWindow。软件解码可能耗电或掉帧，请从 480p 试起。JNI 每次接收一份访问单元，解码线程与 Surface 生命周期绑定，不提供文件和网络入口。
