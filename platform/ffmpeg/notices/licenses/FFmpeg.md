# FFmpeg 9.1 · 流光兼容接收端

本包的 libflowavc.so 含 FFmpeg 提供的 libavcodec、libavutil 和 libswscale 代码，使用 GNU LGPL 2.1 或更新版本。许可文本见同目录的 FFmpeg-LGPL-2.1.txt。上游项目为 https://ffmpeg.org/ 。

本版本未修改 FFmpeg 源文件。构建禁用 GPL 专用组件、nonfree、联网、封装和程序入口，仅启用 H.264 解码。JNI 桥接代码随流光源码提供。

同版源码包中的 third-party/ffmpeg-9.1.tar.xz 为上游原始归档，附签名及各架构配置摘要。也可从 https://ffmpeg.org/releases/ffmpeg-9.1.tar.xz 获取。按 platform/ffmpeg/README.md 解压到新目录，设置 FFSRC 和独立的 AVC_BUILD，运行 tools/build-avc.sh 或 Windows 的 tools/build-avc.cmd。可以修改并重新链接库。保持 JNI 接口一致，在 platform/ffmpeg/generated/jniLibs 对应 ABI 目录替换 libflowavc.so，再重新组装 APK 并以自己的测试密钥签名。
