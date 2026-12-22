# 架构与模块边界

[项目入口](../README.md) · [工具链](toolchain.md) · [会话协议](protocol.md) · [媒体管线](media.md)

## 一次投屏如何穿过系统

1. 发现服务提供可选设备。界面提交“选择此设备”意图，附捕获范围和偏好。设备列表不直接操作套接字。
2. 会话层完成身份校验、独占、能力协商。用户拒绝录屏授权、投影仪忙或设备不可达时，在启动编码器前结束。
3. 采集适配器把原始画面交给同平台编码器。只有压缩帧、配置和时间戳越过媒体接口。
4. 传输层分通道写入。接收端在限额内组装帧，交给解码适配器，由系统直接输出到显示表面。声音单独解码和调度。
5. 发送端根据本地统计与接收反馈调节。结束时先阻止新数据进入，再停止管线、关闭通道、销毁会话密钥和队列，接收端保留发现服务直到退出。

## 首次建工程的目录

下表是目标架构。已建的七个模块见 [settings.gradle.kts](../settings.gradle.kts)。M2 将 FLP 头放在 core，配对、TLS、消息边界和单会话状态机放在 shared/transport 的 Android 与 JVM 共用源码中。Android 密钥存储由 androidMain 适配。M3 接收端使用原生 View 和 ZXing 的二维码子集，兼容包按需载入 platform/ffmpeg 生成的 libflowavc.so，精简包不带该库。发送端捕获代码与播放代码共用 android-media，接收端用 R8 裁剪未引用路径。

| 计划路径 | 构建类型与依赖 | 负责什么 |
| --- | --- | --- |
| `apps/android-receiver` | Android application → receiver、transport、android-media、ffmpeg | 原生 Activity、SurfaceView、遥控器、屏保、Android NSD。禁止传递引入 CMP 和 CameraX |
| `apps/android-sender` | Android application → sender-ui、transport、android-media | MediaProjection 授权、前台服务、系统声音权限、扫码 |
| `apps/desktop` | JVM x64 → sender-ui、transport、windows-media | Windows 窗口、托盘、快捷键、便携路径、原生桥接 |
| `shared/core` | KMP，Android 与 JVM | 时间、能力模型、可释放帧句柄、错误码及抽象接口，不引用平台 UI |
| `shared/session` | KMP → core | protocol 包定义 FLP 编解码，session 包管理状态、占用及恢复。只依赖安全、时钟和网络接口 |
| `shared/transport` | KMP → core、session | 发现、TCP、TLS、身份与配对实现。平台实现适配网络接口、系统密钥与权限 |
| `shared/sender` | KMP → core、session | 采集调度、流量控制、设备偏好和发送端状态 |
| `shared/receiver` | KMP → core、session | 受限队列、解码调度、音画同步、投屏遮蔽与反馈 |
| `shared/sender-ui` | CMP → sender | 手机与桌面共享界面状态和控件。根据可用空间排版 |
| `platform/android-media` | Android library → core | 编解码器和音频适配。录屏授权在发送应用中，按需分离收发实现 |
| `platform/windows-media` | JVM 桥接 → core，加 C++ 动态库 | D3D11、WGC、Media Foundation、WASAPI。JNI 仅交换句柄、压缩数据与状态 |
| `platform/ffmpeg` | Android library → core，加 NDK 产物 | H.264 软解兜底和 Surface 输出，延迟加载。包内无网络输入或命令行工具 |

Android 入口使用独立 `com.android.application`。共享库的 Android 目标使用 `com.android.kotlin.multiplatform.library`。涉及 NDK 的 Android library 单独处理 CMake 和 ABI。公共源码只定义平台无关契约，Android/JVM 共享的流式 I/O 可放在二者都依赖的中间源码集。未来新增原生平台时重新提供适配器，不要求该平台具备 JVM。

## 所有权与并发

| 资源 | 唯一所有者 | 不可破坏的约束 |
| --- | --- | --- |
| 连接、定时器、会话代次 | 单会话串行处理器 | 同时到达的连接原子仲裁。过期回调只清理自身资源，不能改变新会话 |
| UI | 主线程与只读状态流 | 仅订阅状态摘要。帧与密钥均不进入 StateFlow，统计关闭时不高频刷新 |
| 编码与解码 | 每条媒体管线的专用执行器 | 每个输入、输出缓冲恰好归还一次。跨线程使用前明确复制压缩数据或转移所有权 |
| TCP | 每通道一个串行写入者和一个读取者 | 有界队列。阻塞媒体写入不妨碍 STOP、HIDE、心跳。关闭连接解除阻塞，禁止无限重试 |
| 可见画面 | 接收应用及其 Surface 生命周期 | 隐藏优先于重连。Surface 销毁时停止提交并清理旧引用，重建后等待配置与关键帧 |
| 身份、偏好 | 平台存储适配器 | 原子替换，按已验证设备身份读取。断开临时配对必须清理凭据 |

## Windows 便携版

[M4](m4.md) 由 Gradle 调用 MSVC 构建 `platform/windows-media`，不新增 Gradle 子模块。根目录启动器先准备数据目录，内层 `bin/` 放置 JVM、Compose 和应用文件。偏好写入 `data/config/settings.properties`，设备信任当前随身份一起由 DPAPI 保护。单次本地预览允许 JNI 返回 480×270 的 NV12 缩略图，投屏媒体只跨 JNI 传输压缩样本。下表为长期布局。

以实际 `FlowLight.exe` 所在目录为根，不能使用调用者的工作目录。`app/`、`runtime/`、`native/`、`licenses/` 存程序。所有应用可控的写入集中在以下子目录。

| 相对路径 | 用途 |
| --- | --- |
| `data/config/` | 全局设置与版本迁移记录 |
| `data/devices/` | 规划预留。0.5.0-alpha.3 将专属偏好与信任一同加密，避免另一份明文设备索引 |
| `data/security/` | [当前用户 DPAPI](https://learn.microsoft.com/en-us/windows/win32/api/dpapi/nf-dpapi-cryptprotectdata) 保护的凭据、已记住设备与偏好，跨机器或账户失效则重配。详见[格式迁移](m5-settings.md) |
| `data/cache/`、`data/temp/` | JVM、Skiko、动态库和应用临时文件。退出后清理可删项 |
| `data/logs/` | 受大小限制的脱敏日志与应用可控的崩溃报告 |

启动器先检查可写性，再初始化 JVM 和图形库。预设当前进程的临时目录、JVM 临时路径、错误日志与缓存路径，优先随包提供原生库，避免自动解包到用户目录。禁止以注册表、AppData、用户主目录或系统临时目录作为应用数据回退。只读目录需说明原因并退出，不自动提权。应用退出后可直接删除文件夹。系统自身的预读取、诊断记录与用户主动导出的文件单列说明。验证见 [T12](performance.md)。
