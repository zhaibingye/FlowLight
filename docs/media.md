# 音视频管线与自动画质

[协议](protocol.md) · [验收用例](performance.md) · [需求](requirements.md)

**1.0 第三轮评估**　双方协商后，静音与重新开声只替换音轨，显式恢复沿用控制连接并更换媒体连接。首帧迟到时，Android 使用 [MediaCodec 请求同步帧](https://developer.android.com/reference/android/media/MediaCodec#PARAMETER_KEY_REQUEST_SYNC_FRAME)，Windows 在编码线程使用 [CODECAPI_AVEncVideoForceKeyFrame](https://learn.microsoft.com/en-us/windows/win32/medfound/codecapi-avencvideoforcekeyframe)。接收端不因静止画面长期不变而索要关键帧。见[协商与时序](protocol.md)及[验证范围](m12.md)。

**0.7 首轮**　Windows 在读回之前用 [D3D11 视频处理器](https://learn.microsoft.com/en-us/windows/win32/api/d3d11/nf-d3d11-id3d11videocontext-videoprocessorblt)缩放和转换画面。保留 CPU 回退及 NV12 系统内存输入。Windows 用 48 kHz 的累计样本数生成 AAC 时间戳。接收端按已写帧数与播放头的 32 位模差估计队列。见[合成输入、窗口采集与限速回环](m7.md)。

**0.6 首轮**　手机可交由系统选择单个应用，整屏投屏可临时开关系统内音。Windows 可优先使用 [Media Foundation H.265 编码](https://learn.microsoft.com/en-us/windows/win32/medfound/h-265---hevc-video-encoder)，仅启用硬件 MFT，当前仍使用 NV12 系统内存输入。参见[实测与回退条件](m6.md)。

**M5 第二轮**　已加入高规格协商、性能统计与音频播放时钟。见[当前实现及工程门限](m5-modes.md)。下列各轮记录保留当时的限制。

**M5 首轮**　Windows 使用 [MFTEnumEx](https://learn.microsoft.com/en-us/windows/win32/api/mfapi/nf-mfapi-mftenumex) 枚举硬件 H.264 编码器，遵循[异步 MFT 的输入与输出事件](https://learn.microsoft.com/en-us/windows/win32/medfound/asynchronous-mfts)。设备不可用时回退系统同步编码。仍用 D3D11 回读与 CPU 缩放。静态窗口无新采集帧时约每 500 ms 刷新一次。Windows 使用 [AVEncCommonMeanBitRate](https://learn.microsoft.com/en-us/windows/win32/codecapi/avenccommonmeanbitrate-property)，Android 使用 [MediaCodec.setParameters](https://developer.android.com/reference/android/media/MediaCodec#setParameters(android.os.Bundle)) 请求在线调码。两端共用[调节逻辑](../shared/transport/src/jvmAndroid/kotlin/io/github/zhaibingye/flowlight/transport/AdaptiveVideo.kt)。详见 [M5](m5.md)。

**M4 实现范围**　Windows 使用 [WGC 选择显示器和窗口](https://learn.microsoft.com/en-us/windows/win32/api/windows.graphics.capture.interop/nn-windows-graphics-capture-interop-igraphicscaptureiteminterop)。当前采用 D3D11 回读、CPU 缩放与 NV12 转换、系统同步 [H.264 编码器](https://learn.microsoft.com/en-us/windows/win32/medfound/h-264-video-encoder) 和 [AAC 编码器](https://learn.microsoft.com/en-us/windows/win32/medfound/aac-encoder)。整屏允许默认播放设备环回，单窗口仅画面。GPU 视频处理、硬件 MFT 和动态调节仍是目标，详见 [M4 实测](m4.md)。

**M3 实现范围**　画幅变化时沿用同一份授权，[调整 VirtualDisplay 的输出尺寸并更换 Surface](https://developer.android.com/reference/android/hardware/display/VirtualDisplay)，重建编码器、连接及解码器。自动档仍优先 AVC。显式 HEVC 要求双方 API 29 及以上均报告硬件编解码器和相应尺寸、帧率支持。兼容包按需载入 [FFmpeg H.264](../platform/ffmpeg/README.md)，初始解码器配置失败时可在读入首帧前退回软解。运行中解码故障不会在半个预测帧序列里切换实现。当前数值和未测范围见[M3](m3.md)。

**M2 实现范围**　Android 通过 [MediaProjection](https://developer.android.com/media/grow/media-projection) 将整屏送给 AVC 编码器的输入 Surface。接收端用 MediaCodec 异步解码到 SurfaceView，每路复用 16 KiB 读缓冲。Android 10 起按 [AudioPlaybackCapture](https://developer.android.com/media/platform/av-capture) 的允许范围尝试采集系统播放音频，编码为 AAC-LC，接收端解码到 AudioTrack。未调用麦克风采集。每次会话按初始画幅与偏好固定编码参数，详见[当前限制](m2.md)。下文的自适应、旋转重配置、音画同步控制和软解回退仍属目标。

## 画面从哪里来

| 路径 | 首选实现 | 边界处理 |
| --- | --- | --- |
| Android 发送 | [MediaProjection](https://developer.android.com/media/grow/media-projection) → VirtualDisplay → MediaCodec 编码输入 Surface。按系统版本管理授权、前台服务和停止回调 | Android 14 起提供系统选择入口，[单应用共享](https://developer.android.com/about/versions/14/features/app-screen-sharing)取决于具体系统。按[窗口可见性和尺寸回调](https://developer.android.com/reference/android/media/projection/MediaProjection.Callback)调整原有虚拟显示及 Surface。系统停止后释放资源，重新投屏需再次授权 |
| Windows 发送 | [Windows Graphics Capture](https://learn.microsoft.com/en-us/windows/apps/develop/media-authoring-processing/screen-capture) → D3D11 裁切缩放及色彩转换 → [硬件 MFT](https://learn.microsoft.com/en-us/windows/win32/api/mfapi/nf-mfapi-mftenumex) | 检查支持的捕获源和设备移除，优先 GPU 表面传递。无合适硬编时测试低档 H.264 系统编码，仍不足则提示。捕获目标消失绝不切换桌面 |
| Android 接收 | 有界压缩缓冲 → [MediaCodec](https://developer.android.com/reference/android/media/MediaCodec) → [SurfaceView](https://developer.android.com/media/media3/ui/surface) | 直接输出至显示 Surface，避免逐帧 Bitmap、CPU 读回 RGBA 与二次绘制。仅投屏时保有解码器 |
| H.264 软件兜底 | 动态加载 FFmpeg，必要时像素转换后经原生窗口显示。首测 480p 15 FPS | 低档仍吃紧则退至内部 360p 15 FPS。无法持续显示时提示设备诊断，严禁循环重启。HEVC 失败先协商 H.264 |

## 0.5.0-alpha.2 实现边界

Android 从 [Display.Mode](https://developer.android.com/reference/android/view/Display.Mode) 读取当前显示宽高和刷新率。扩展规格限定 API 29 起可确认的硬件编解码器，按 [VideoCapabilities](https://developer.android.com/reference/android/media/MediaCodecInfo.VideoCapabilities) 的尺寸与帧率组合筛选。Android 编码端还检查目标码率并尝试实际配置。Android 7–9、低内存或强制软解接收端继续走保守范围，FFmpeg 只兜底普通 AVC。Windows 从 [EnumDisplaySettingsExW](https://learn.microsoft.com/en-us/windows/win32/api/winuser/nf-winuser-enumdisplaysettingsexw) 获取源显示器的刷新率，窗口按所在显示器判断。发送扩展规格前尝试配置对应的硬件 MFT。驱动接受配置后仍需测试持续性能。

Android 发送端用 [AudioRecord](https://developer.android.com/reference/android/media/AudioRecord) 的单调时钟时间戳校正采集锚点，读不到合理值时按已读样本量和读完时刻估计。接收端用已写入的双声道 48 kHz PCM 帧数与 [AudioTrack 播放头](https://developer.android.com/reference/android/media/AudioTrack#getPlaybackHeadPosition()) 之差估计队列长度，按无符号 32 位处理回绕。每次媒体重配重新建立[时钟](../shared/transport/src/jvmAndroid/kotlin/io/github/zhaibingye/flowlight/transport/PlaybackClock.kt)。

视频领先超过 8 ms，单帧最多等待 45 ms。落后超过 100 ms 且连续帧间隔不超过 100 ms、有新画面已进入解码器时，MediaCodec 可以跳过显示，最多连续四帧。保留压缩数据和解码参考帧。第一帧、间隔较长后的第一张课件、最后一帧和 FFmpeg 输出均不做此类跳过。没有声音、播放头超过 180 ms 未更新或偏差超过 500 ms 时停止等待，重新寻找锚点。面板的正值表示画面时间戳领先音频，负值表示落后，数值取自调度前，不包含显示面板和扬声器产生的延迟。

以上门限均为试值，详见[本轮记录](m5-modes.md)。以下规范包含尚未实现的目标。

## 编码与能力协商

1. 发送端列出真实采集区域、内容方向、可用刷新率、各编码器能接受的输入和输出组合。接收端报告显示模式、解码器、对齐限制、低内存标志与已知稳定组合。Android TV 的 UI 分辨率可能低于视频输出能力。
2. [VideoCapabilities](https://developer.android.com/reference/android/media/MediaCodecInfo.VideoCapabilities) 的尺寸和帧率查询用于过滤。API 29 起参考 [PerformancePoint](https://developer.android.com/reference/android/media/MediaCodecInfo.VideoCapabilities.PerformancePoint) 与硬件声明，API 24–28 以试配、短试播及运行反馈为准。缺少性能数据属于未知。低延迟解码只在 [Android 11+ 且芯片支持](https://source.android.com/docs/core/media/low-latency-media)时尝试，失败退回普通模式。
3. 首版 SDR、8 位 4:2:0。采用无 B 帧、低延迟模式和可请求的 IDR，建议关键帧间隔不超过 2 秒的活动画面。静态时不强做持续刷新，恢复、重配和加入时单独触发关键帧。AVC 从双方兼容的 Baseline、Main 或 High 组合中选，老机优先兼容。HEVC Main 只在两端硬件试配通过时可选。HDR 源需先确认系统提供 SDR 或具备可信的 SDR 转换，否则提示色彩限制。
4. 优先取双方与显示链真正共同支持的组合。4K60 与 1080p120 同时可用，不推出 4K120。自动模式默认不高于采集分辨率、有效显示尺寸和可用刷新率。原画优先保留源尺寸，但不能越过编解码硬上限。横竖屏保留比例和黑边，不强裁。尺寸按编码器要求对齐，必要时在编码画布内补边。
5. 明确选择的编码器不可用时提示用户并提供自动选项，不静默切换到高负载软解。默认自动时直接降至可用 H.264，不要求用户操作。最高传输目标为 UHD 3840×2160 或旋转等价尺寸、120 FPS，非标屏按比例装入可用画布。

### 自动控制初值

以下为调参起点。默认首次遇到未知低配设备先试 720p30，已知更弱的从可用低档开始。记住的稳定记录只影响初值。协议允许原始尺寸和 1440p 等内部档位。

| 场景 | 起始建议或动作 |
| --- | --- |
| AVC 动态内容 | 480p24 约 1 Mbps、720p30 约 3 Mbps、1080p30 约 6 Mbps、1080p60 约 12 Mbps。更高规格需稳定样本，不把参考值当保底带宽 |
| 静态文档 | 观察采集更新、时间戳与队列，不做 CPU 全屏逐像素比较。无新内容时降低重复编码，保留最后画面，心跳独立运行。翻页立即响应 |
| 带宽受限 | 按一秒窗口看写入阻塞、吞吐、发送帧率和 RTT。连续两次严重拥堵或持续部分受阻约 3 秒后降档。先降到初值的 80%、60%，再降低帧率并按比例减少码率。静态低吞吐不能单独触发降档 |
| 编解码跟不上 | 活动画面连续两个窗口中，处理耗时 P95 超过帧预算或迟到丢帧超过 5% 时先限帧，持续超载再降尺寸。帧预算约为 1000 ÷ 目标 FPS 毫秒 |
| 负载恢复 | 连续 10 秒稳定且有动态内容再试升一档。每次降档后至少等 30 秒再试该档。若 10 秒内再次降档，最近一次退出的档位等待 60 秒。手动档位不得自动升越 |
| 严重积压 | 超过 250 ms 的视频排队触发追赶评估。丢弃未编码旧采集，必要时关闭旧媒体路、更新配置代次、请求 IDR。绝不在预测帧链中间随机丢字节 |

用户只配置分辨率偏好。帧率上限和实际码率随设备调整。优先通过采集限速、编码器输入和运行时码率控制调节，减少重建。遇到编码器拒绝更新则在受控切换点重配。对手动降级在界面短暂解释原因，不弹出新选项。

## 声音与同步

- Android 10 起用 [AudioPlaybackCapture](https://developer.android.com/media/platform/av-capture) 和 AudioRecord。仅在授权、同用户、允许采集的用途及源应用策略均满足时传输。不能承诺每个应用有声。受保护画面遵循系统限制。
- Windows 整屏用 [WASAPI Loopback](https://learn.microsoft.com/en-us/windows/win32/coreaudio/loopback-recording)。[进程回环](https://learn.microsoft.com/en-us/samples/microsoft/windows-classic-samples/applicationloopbackaudio-sample/) 需要相应系统支持，按进程树隔离，不能保证区分同进程的两个窗口。单窗口默认关声，无法确定边界时保持关闭，明确告知用户。
- 采用 AAC-LC，48 kHz 双声道，128 kbps 起。AudioTrack 播放。分轨前把发送端捕获时间映射到同一单调微秒时间线，记录音频样本位置。不能用两台机器的墙上时钟决定播放次序。
- 有声时用实际音频播放头及其时间戳作为主时钟。视频过早则等到目标时间呈现，迟到则跳过旧帧的显示，仍按依赖关系解码。静音、无声或音频中断时切换本地单调时钟，不等待空音轨。恢复声音时重新锚定。
- 初始预算为仅保留最新 1–2 张采集表面、应用层收发视频各约 1–3 帧、音频 40–100 ms。视频同时按时间和总字节限额约束。低配设备按需扩容，超限低于单帧需求时重新协商较低规格，不能按 16 MiB 乘以队列深度预分配。
- 冻结、隐藏、窗口暂停与断线均停音并清空待播数据。隐藏额外用不透明黑色遮蔽层覆盖画面，不依赖 Surface 自动清空。重连或恢复以新配置和关键帧重新锚定。
