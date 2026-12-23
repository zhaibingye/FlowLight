<p align="center">
  <img src="docs/design/flow-mark.png" width="76" alt="">
</p>

<h1 align="center">流光 FlowLight</h1>

<p align="center">
  把 Windows 电脑或 Android 手机的画面投到 Android 投影仪、电视或盒子上。
</p>

<p align="center">
  <a href="https://github.com/zhaibingye/FlowLight/releases/tag/v1.0.0-rc.1"><strong>下载流光 RC1</strong></a> ·
  <a href="#快速入门">快速入门</a> ·
  <a href="docs/rc1.md#常见问题">常见问题</a> ·
  <a href="CHANGELOG.md">更新记录</a>
</p>

流光是一款免费、开源的局域网投屏工具。设备之间直接传输画面和声音，无需注册账号，也无需连接互联网。

- **只投课件窗口**，让讲稿和聊天消息留在电脑上。Windows 也支持共享整个屏幕。
- **切换资料时**，点「冻结」让观众继续看当前页，或点「隐藏」让投影黑屏。两种操作都会暂停声音。
- **画质选「自动」**，流光会根据设备和网络情况调整分辨率、帧率和码率。老投影仪可以先试轻量版。

## 界面预览

<p align="center">
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/testing/rc1-windows-dark.png">
    <img src="docs/testing/rc1-windows-light.png" width="71%" alt="Windows 发送端，左侧选择整个屏幕或单个窗口，右侧选择附近的投影仪">
  </picture>
  <picture>
    <source media="(prefers-color-scheme: dark)" srcset="docs/testing/rc1-android-dark.png">
    <img src="docs/testing/rc1-android-light.png" width="25%" alt="Android 发送端，可选择附近设备、扫码或手动连接，并调整共享范围、画质和声音">
  </picture>
</p>

<p align="center"><sub>Windows 与 Android 发送端 · 由 RC1 界面组件渲染，图中设备为示例</sub></p>

## 快速入门

### 1. 给两台设备装上流光

投影仪上装一个接收端，手机或电脑上装一个发送端。点击下表中的链接可直接下载 **1.0.0-rc.1 预发布版**。

| 设备 | 下载 | 安装提示 |
| --- | --- | --- |
| Android 7.0+ 投影仪、电视或盒子 | [轻量版 APK](https://github.com/zhaibingye/FlowLight/releases/download/v1.0.0-rc.1/FlowLight-v1.0.0-rc.1-Receiver-Lite.apk) · [兼容版 APK](https://github.com/zhaibingye/FlowLight/releases/download/v1.0.0-rc.1/FlowLight-v1.0.0-rc.1-Receiver.apk) | 先试轻量版。系统 H.264 解码不可用时换兼容版 |
| Android 8.0+ 手机 | [手机发送端 APK](https://github.com/zhaibingye/FlowLight/releases/download/v1.0.0-rc.1/FlowLight-v1.0.0-rc.1-Android.apk) | 安装后打开「流光」。共享系统声音需 Android 10+，且播放内容的应用允许录音 |
| Windows x64 电脑 | [便携版 ZIP](https://github.com/zhaibingye/FlowLight/releases/download/v1.0.0-rc.1/FlowLight-v1.0.0-rc.1-Windows-x64.zip) | 完整解压到可写目录，双击最外层的 `FlowLight.exe`，无需另装 Java |

### 2. 让两台设备连上同一个网络

让两台设备连上同一个 Wi-Fi。没有路由器时，可以尝试用手机或电脑开热点，再让投影仪连上这个热点。

打开投影仪上的「流光接收端」。按提示允许访问本地网络。看到「等待投屏」后，就可以放下遥控器了。

### 3. 选择投影仪，输入配对码

- **用电脑投屏**时，先选「整个屏幕」或「单个窗口」，再从「附近设备」中选择投影仪。
- **用手机投屏**时，在「附近设备」中点选投影仪，或点「扫码连接」扫描投影上的二维码。

首次连接时，在手机或电脑上输入投影画面显示的 **六位配对码**。手机还需按系统提示允许录屏。需要同时投出声音时，请共享整屏并打开「系统声音」。

演示结束后，点「停止投屏」或按投影仪遥控器的返回键。

<details>
<summary><strong>找不到投影仪，或者投屏后黑屏？</strong></summary>

- **找不到设备**时，点「手动连接」，输入投影画面上的 IP 地址和端口。访客 Wi-Fi 和部分热点会隔离设备，请确认两台设备可以互相访问。
- **画面黑屏或卡顿**时，在接收端选择「本地解码测试」。如果测试片也无法播放，试用兼容版。如果测试片播放正常，先把发送端画质调到 720p 再试。

下面是 Android 模拟器上的接收端测试结果，实际数据因设备而异。

![接收端的本地解码测试结果，包括解码输出、首帧提交和测试用时](docs/testing/receiver-api24.png)

</details>

## 了解更多

[安装与升级](docs/rc1.md) · [已测范围与限制](docs/rc1.md#发布范围和已知限制) · [从源码构建](docs/toolchain.md) · [项目架构](docs/architecture.md) · [参与贡献](CONTRIBUTING.md)

流光采用 [GPLv3](LICENSE) 许可，第三方组件的分发条款见[许可说明](docs/distribution-rc1.md)。
