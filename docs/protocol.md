# FLP 1.0 · 流光投屏协议

[产品需求](requirements.md) · [发现与端口](network.md) · [配对与 TLS](security.md) · [媒体约定](media.md) · [互通测试](performance.md)

**RC1 兼容基线已冻结。** 产品协议称为 FLP 1.0，实际协商值为 major 1、minor 1。兼容 minor 0。第 1 至 6 节、S1 配对和下列三个可选扩展共同描述当前行为。按能力逐项启用，既有字段类型不变。0.2 至 alpha.3 各节是版本演进记录，历史限制仅适用于对应版本。冻结范围不包括设备性能、独立安全认证或未来扩展。

| 双方协商 | 生效行为 |
| --- | --- |
| minor 0 | 基本配对、双向 TLS、H.264、可选 AAC 与心跳，不持久记住设备，不恢复会话 |
| minor 1 | 已记住设备、临时信任和短时重连。hold 单独通告，缺少时不显示暂停操作 |
| videoModes | 可返回 display，超出基础规格或 HEVC 都要逐项 CHECK_VIDEO |
| controlEvents | 增加 PRESENTED、STATS、带状态的保护确认、重复请求缓存和 ERROR |
| liveControls | 同时需要 controlEvents、hold 及音轨切换支持。RESUME、AUDIO 和 KEYFRAME 按下节使用 |

本轮不改报文。新配对仍限速，已有会话在旋转、调整规格或断线后的恢复无需等待新会话间隔。媒体连接异常发生在两次控制读取之间时同样按中断处理。验证见[帧头样本](../shared/core/src/commonTest/kotlin/io/github/zhaibingye/flowlight/core/CoreTest.kt)、[互通测试](../shared/transport/src/jvmTest/kotlin/io/github/zhaibingye/flowlight/transport/SessionTest.kt)及[候选版记录](rc1.md)。

## 1.0.0-alpha.3 独立控制消息

仍为 FLP major 1、minor 1。每次 HELLO 或 RECONNECT 由发送端同时请求 `controlEvents=true`、`liveControls=true`。接收端具备暂停及独立切换音轨的能力时，WELCOME 的 receiverCaps 返回同名标记及 hold=true，body 另带 state（LIVE、FROZEN 或 HIDDEN）和 configId。缺少扩展时按此前协商结果继续，不能只看应用版本。见[复测记录](m12.md)。

### 暂停和恢复

1. 首次配置编号为 1。控制连接的 epoch 只随 RECONNECT 增长。配置编号独立计算，控制重连时使用上次保存编号加一，再次恢复画面时也加一。控制重连后保持暂停可能跳过一个未用于媒体的编号。实现以正 Int 表示，不能回绕。首帧、统计、保护确认、BIND 与媒体头使用该配置编号。
2. FREEZE 或 HIDE 确认后只保留控制连接。接收端停止解码、静音并清空播放缓冲，关闭两路媒体。重复操作可从冻结升级到隐藏。新控制连接可以先确认保护并保持心跳，不创建媒体连接。旧播放器迟到的首帧回调不改变新配置的呈现状态。
3. 用户主动恢复后，在当前控制通道按需 CHECK_VIDEO，再走 CAPS、CONFIG → READY、各轨 BIND → BOUND、RESUME → ACK。配置编号须匹配。ACK 的 state 为 STARTING。仍受保护时拒绝以 START 或旧式 RECONFIGURE 解除保护。当前实现始终使用新媒体连接，避免读取暂停前积压的数据。
4. 收到确认才从视频配置和关键帧开始发送。投影端在新播放器提交首帧后撤掉遮罩、按需接入音频。控制端在首个确认已呈现的心跳前仍保留原保护状态。失败可能结束本次会话。切换尺寸、编码格式和实际断网仍走原重配或恢复路径。

### 临时系统声音

- 已呈现且未暂停时，发送 AUDIO，body 含当前 configId 与布尔 enabled。ACK 须回显两字段。关闭前发送端停止送音。接收端让旧音轨失效，静音、排空并关闭音频连接后才确认。旧解码回调不得写入新音轨、覆盖新时钟或报告新通道断开。
- 开启时 ACK 另带仅供 AUDIO 绑定的一次性 audioTicket。绑定沿用同一认证身份、控制 epoch、当前 configId 和固定 AAC-LC 规格。接收端接纳新读线程后才回复 BOUND，拒绝时在绑定连接返回 ERROR 并结束会话。每次新音轨以序号 0 的 AAC 配置开头，视频连接、序号、呈现及统计保持不变。没有引入新的端口。
- 只改变本次投屏。单窗口、手机系统选择共享范围及未获声音权限的手机不采集系统声音。

### 首帧补救

首次启动和显式恢复后，若至少 1 秒仍未确认首帧，在下一次 PONG 前可发 KEYFRAME，含当前 configId 和 reason=startup。该心跳不同时发送 PRESENTED 或 STATS。每次配置最多发送 3 次，间隔至少 1 秒。发送端校验配置和顺序，同一配置最多调用编码器 3 次，两次至少相隔 500 ms。设备可能不接受请求，保留周期关键帧、首帧超时及已有降档策略。暂停期间不请求。

## 1.0.0-alpha.2 控制扩展

本轮不变更媒体头、引导、TLS、端口和应用数据。以下为[本轮实测](m11.md)的扩展约定。第 1 至 6 节仍保留原设计目标。

### 版本与协商

- 继续使用 major 1，最高 minor 1。发送端在 HELLO 和每次 RECONNECT 的 body 携带可选布尔值 `controlEvents=true`。接收端支持且 minor 为 1 时，在 WELCOME 的 receiverCaps 内回传同名布尔值 true。每代独立协商。缺省、false 或 minor 0 沿用原流程，保留 PONG.presented 和原有的 ACK 格式。
- 握手携带扩展请求时，如无法接受版本或授权已失效，接收端可在 WELCOME 之前返回 ERROR。认证失败、非法信封、非法长度或无法解析的消息仍直接关连接，不尝试把未验证的内容作为控制消息答复。

### 重复请求

只有协商扩展的接收端控制连接保留最近 64 个已答复请求的结果。每项记录请求原始 UTF-8 字节的 SHA-256 摘要、响应类型和响应 body。缓存不保留媒体或请求全文，不写磁盘。每个控制连接只属于一个认证身份和代次，媒体 BIND 不参与缓存。

同连接重发需使用完全相同的请求字节与 id。命中后使用新响应 id、原 replyTo 和原结果，不再执行操作，不更新票据有效期，不重复发送统计。改变字段、错代、跳号、已淘汰的请求或一次读取中超过 64 次连续重复都终止该连接。重发 HELLO 也必须与最初不含 sid 的原文完全相同。处理发生在控制线程下一次读请求时，等待媒体绑定期间不并行读取。STOP 和重配结束连接后不保留结果。发送端仍串行请求，不主动超时重发。

### 呈现与采样

1. 双方协商成功后，接收端在首帧提交后的下次 PING 上，先发送一条不含 replyTo 的 PRESENTED，再回复 PONG。stream 为 VIDEO，configId 为当前代次。ptsUs 是硬解输出的媒体时间戳，软解没有可靠输出时间戳时为 null。该值不能当作实际投影亮起时刻。
2. 仅有实际播放计数时，在 PING 上最多每秒发送一条独立 STATS。intervalMs 为采样窗口，rendered、lateDrops 均是窗口内增量，configId 与当前代次相等。未测量的 decoded、decodeUs、queueMs、audioUnderruns 为 null。第一窗口从 START 处理时开始。没有额外定时线程。发送端开关只决定是否展示统计。
3. 同一心跳最多接收一次 PRESENTED 和一次 STATS，按此顺序出现在 PONG 之前，共用正常响应方向的递增 id。PONG 仍回显 originUs 和 presented。首次呈现只确认一次，拒绝错轨、错代和次序冲突。保护中的重连不会创建播放器，也不产生新的呈现事件。

### 保护确认和错误

- FREEZE 和 HIDE 的 ACK 在原有静音与遮蔽确认后附上本代 configId 及 state，取 FROZEN 或 HIDDEN。发送端只有在两项一致后才更新确认状态。
- 可定位到请求的结构化错误使用 ERROR，含 replyTo，body 为 code 和布尔 retryable。当前支持 VERSION、UNSUPPORTED、BAD_STATE、BAD_FRAME、CODEC、EXPIRED、REVOKED。此轮明确拒绝都以 retryable=false 结束本次连接。两端不回显请求、设备身份或异常原文。忙碌和未授权引导仍使用原有状态字节。
- 该版本通过 RECONFIGURE 和新代次处理恢复、声音开关与关键帧。第 3 节中的独立 RESUME、AUDIO 和 KEYFRAME 指令仍是目标。协议尚未冻结。

## 1.0.0-alpha.1 兼容性复查

本轮沿用现有 FLP major 1、minor 1。应用版本独立于线协议版本，继续兼容 minor 0 的基础路径。以下为[实现和跨版本复测](m10.md)中已执行的约束。

- 请求不得携带 replyTo。响应按同连接、同方向递增的 id 接收，replyTo 必须对应当前未完成的请求。WELCOME 信封的 sid 和 epoch 必须分别等于 body 中对应字段。本轮未协商控制扩展时，遇到乱序或重复请求会结束该连接，避免重复执行。第二轮评估已为协商后的连接补充 64 条结果缓存。
- remember、reconnect、videoModes、remembered、hold、hardware、supported 和 presented 按 JSON 布尔值读取。适用的可选能力缺省时仍按旧流程处理。PING 和 PONG 的 originUs 为整数。额外可选字段可跳过。
- 普通规格的 AVC 仍支持 CAPS → CONFIG。HEVC 和扩展规格均须在本代通过 CHECK_VIDEO，CONFIG.video 须与最近一次肯定回复的组合及 CAPS 一致，绑定媒体前重新核验。
- 已记住的设备通过双向认证后，接收端再次确认本地授权仍在。依赖持久信任的预留在恢复引导和控制握手时复查授权，撤销后失效。临时配对保留原有的短时恢复能力。无需修改引导消息、票据格式或媒体记录。

## 0.8.0-alpha.1 保护状态跨代次保留

沿用 major 1、minor 1 的现有消息和媒体头。接收端随待恢复会话保存已接受的 FREEZE 或 HIDE。重连后即使收到新的音视频 BIND 和 START，也不会把保护中的媒体轨交给播放器。冻结状态可以升级为隐藏，隐藏不能直接降为冻结。新代次可以再确认保护。普通断线、旋转和码率调整都不能解除保护。处理显式 RECONFIGURE 且 reason 为 resume 后，才允许下一代次重新出画。STOP、取消和预留超时仍结束会话。

旧画面所在的 Surface 在断线后会释放，冻结状态恢复连接时保持黑屏等待。既有发送端仍须主动停送媒体、等待 ACK，并在恢复后重发配置和关键帧。见[控制与重连回环测试](../shared/transport/src/jvmTest/kotlin/io/github/zhaibingye/flowlight/transport/SessionTest.kt)。

## 0.6.0-alpha.1 共享范围、声音与编码

沿用 major 1、minor 1。共享范围与应用身份留在手机本地，不增加发现字段、控制指令或媒体头。系统选择共享范围时不建立音轨。所选应用不可见时保留 PING，推迟画幅切换。系统撤销投屏授权后结束会话。

- 整屏投屏的临时声音切换复用 RECONFIGURE，reason=adapt。具备恢复票据时才提供开关。沿用同一次系统投屏授权，在新代次重新声明有无音轨，视频从新配置和关键帧开始。静音、冻结和隐藏期间不补发旧音频。
- Windows 选择 H.265 时沿用逐项规格确认，依次发送 Annex B 的 VPS、SPS、PPS 配置和 IDR。硬编启动失败或首帧超时且可重配时，改用 H.264 重新协商。已出画后的临时断线保留原编码偏好，恢复隐藏会话前仍需显式解除隐藏。见[兼容测试](m6.md)。

## 0.5.0-alpha.4 连接与恢复

沿用原有发现报文、FLP 版本、认证和媒体帧格式。附近设备可在建连时选择同一发现标识的另一条路径。完成 TCP 连接后，本次尝试的配对、控制与媒体均使用选中的地址。对端返回忙碌或身份校验失败时不切换到另一地址继续配对。重连优先上次成功的路径，原有身份、会话和票据校验保持不变。重连期间的握手受剩余时间限制。见[实现范围](network.md)及[回归测试](../shared/transport/src/jvmTest/kotlin/io/github/zhaibingye/flowlight/transport/RoutesTest.kt)。

## 0.5.0-alpha.3 设置与首帧重试

不改变线格式。设备偏好仅在本机存储。发送端按双向 TLS 验证的身份解析本次偏好，沿用 HELLO.reconnect、CONFIG 中的画质与媒体参数。对端不会收到外观、性能面板开关或已记住设备列表。

Android 发送端普通规格首次投屏，控制通道仍可用且有恢复票据时，约 5 秒未确认首帧，最多执行一次已有的 RECONFIGURE（reason=adapt）流程，重新建立媒体轨道。仍使用原 VirtualDisplay，待机超时与主动停止不触发该操作。第二次尝试约 7 秒仍无首帧即结束。见[受控延迟记录](m5-settings.md)。

## 0.5.0-alpha.2 显示模式与逐项确认

沿用 FLP major 1、minor 1，媒体帧头、发现、身份验证和票据格式不变。新增字段只影响认证后的控制通道。

1. 新发送端在 HELLO 和 RECONNECT 的 body 中加入可选布尔值 `videoModes`。仅在值为 true、minor 为 1 且接收端能给出显示信息时，WELCOME 的 `receiverCaps.display` 才包含整数 width、height、hz 和布尔值 hardware。宽高是当前显示模式的像素数，范围 64–16384。hz 是当前刷新率取整，范围 1–1000。hardware 表示允许尝试扩展硬件路径，具体规格仍需确认。
2. 双方有显示信息时，发送端用 CHECK_VIDEO 逐项询问，body 中含 codec（avc 或 hevc）、width、height、fpsNum、fpsDen、bitrateBps、rotation。本版 fpsDen 固定为 1，rotation 为 0，竖屏直接交换画布方向。接收端回 SUPPORT，布尔值 supported 只针对本次完整组合。拒绝某一项后可继续尝试下一项。不能从 4K60 和 1080p120 推出 4K120。
3. 短边 64–2160，长边 64–3840，均须为偶数。帧率 1–120，初始目标码率 100,000–80,000,000 bit/s。长边超过 1920、总像素超过 1920 × 1080、帧率超过 30 或码率超过 10,000,000 bit/s 任一成立即为扩展规格。每个组合还须适配当前显示长短边和刷新率。
4. 扩展规格要求 display.hardware 为 true，双方均通过对应硬件检查。接收端仅记住本代最后一次肯定应答的组合。CONFIG.video 必须与 CAPS.senderCaps 相同，扩展规格还须与该应答一致，并在发放媒体票据前重新验证。新连接重新获取显示信息和授权。
5. 缺少 videoModes 或 display 时，双方只用原范围。AVC 走旧 CAPS 与 CONFIG 流程，HEVC 仍须 minor 1 和 CHECK_VIDEO。性能统计利用本地计数与已有 PING/PONG，音画控制利用已有 PTS，不新增媒体流。

见[完整规格与旧端兼容用例](../shared/transport/src/jvmTest/kotlin/io/github/zhaibingye/flowlight/transport/SessionTest.kt)、[候选组合测试](../shared/transport/src/jvmTest/kotlin/io/github/zhaibingye/flowlight/transport/VideoModesTest.kt)和[本轮实测](m5-modes.md)。

## 0.5 动态参数与手机保护

仍为 major 1、minor 1。S1、媒体帧头、端口和首配均不变。

- 两个发送端按视频轨写入耗时、阻塞时长、有效吞吐与 PING 往返耗时独立判断拥堵。沿用已有 PING/PONG，不要求低配接收端新增周期统计。CONFIG 中的 bitrateBps 为本代初始目标。编码器接受运行时码率调整时，保持配置编号和媒体序列连续。
- 切换帧率、尺寸、硬编回退或编码器拒绝更新时，在支持恢复票据的会话发送 RECONFIGURE，reason=adapt。使用原有 ACK 与预留流程，以新 epoch、配置、轨道和 IDR 开始。主动调整与异常断线的重连开关独立。没有票据时保留初始参数。0.3 与 0.4 的接收端不按 reason 分派，仍按重配处理。
- Android 发送端按 0.4 的 hold 标记开放冻结和隐藏。点击后停止提交媒体，解绑虚拟显示表面并停止内音采集。收到 ACK 才显示已冻结或已隐藏。隐藏状态下断线，新代次只绑定视频轨且不送配置样本或画面，重新确认隐藏，用户显式恢复后重建编码。不会在旧代次重新开启发送。此前的冻结画面在网络中断后可能变黑。
- 接收端解码回调必须结束，才允许释放回调借用的 MediaCodec 输出缓冲区及 AudioTrack。中断读线程不代表输出回调已经退出。

见[共享调节测试](../shared/transport/src/jvmTest/kotlin/io/github/zhaibingye/flowlight/transport/AdaptiveVideoTest.kt)和 [M5 首轮记录](m5.md)。

## 0.4 Windows 互通子集

沿用 major 1、minor 1 和 S1。Windows 目前发送 H.264 Baseline、可选 AAC-LC，兼容 0.3 的端口和分轨方式。视频统一四字节 Annex B 起始码，配置按 SPS、PPS 排列，第一张图必须是 IDR。单窗口永远只绑定 VIDEO。整屏允许会话中切换声音，静音时保留 AUDIO 连接，关闭环回采集并停止发送音频帧。

| 条件 | 约定 |
| --- | --- |
| 能力 | 0.4 接收端在 minor 1 的 WELCOME.receiverCaps 中加入布尔 hold。缺省或 false 表示不支持，发送端不发相关命令。minor 0 不增加字段 |
| 暂停 | START 之后，控制连接发送 FREEZE 或 HIDE，body 为 {}。发送端先暂停提交媒体。接收端关闭输出、暂停并清空声音，FREEZE 保留最后画面，HIDE 额外覆盖黑色 View。界面线程应用后才 ACK。未确认不能宣称成功 |
| 升级保护 | 冻结时可以隐藏。隐藏时不能直接切回冻结。用户显式恢复后才允许显示新内容 |
| 恢复 | 发送 RECONFIGURE，reason=resume。与旋转重配复用相同的预留、票据和新 epoch。重新发配置与 IDR，丢弃旧代次排队数据。STOP 仍结束整个会话 |
| 异常断开 | 若允许重连，发送端保留用户的冻结或隐藏选择。新代次先阻止媒体提交，重新申请保护并等 ACK，继续保持暂停。跨断线时原帧不保证留存，接收端重建 Surface 时可能黑屏。没有确认时保持停止，不降级为直播 |

本段的 ACK 只确认应用已处理指令。显示面板的实际出光、声音设备的尾音和遥控器操作仍需实测。见 [M4](m4.md)。

## 0.3 内部测试子集

首次配对继续使用 0.2 的 S1。HELLO 使用 major 1、minor 1，接收端选择共同次版本。minor 0 仅使用下文的 0.2 路径，关闭新功能。应用版本与协议版本各自独立，草案未冻结。

| 阶段 | 行为 |
| --- | --- |
| 首次配对 | 双方验证身份后才按 remember 保存。HELLO 增加布尔 reconnect。WELCOME 增加接收端 name、id、remembered 和 32 字节随机 resumeTicket，票据以无填充 Base64url 表示 |
| 已记住设备 | 新 TCP 连接先发 ASCII `FLK!` 和发送端 SPKI 摘要 32 字节。接收端查找已保存的公钥摘要，回单字节 1 后在原连接做双向 TLS，再发 HELLO。忙碌回 0，未授信回 2。摘要公开，身份仍需双方固定公钥的 TLS 握手证明。身份不符时要求显式忘记设备，再用新 PIN 重配 |
| 视频协商 | HEVC 请求先发 CHECK_VIDEO，body 为拟用 video，SUPPORT 回布尔 supported。检查尺寸和帧率，两端硬件可用时才用 codec `hevc`。CONFIG 时接收端再次验证。自动和 AVC 路径使用 H.264 |
| 旋转 | 发送端用 RECONFIGURE 发送 reason=rotation。接收端回 ACK，为这次会话预留恢复权。沿用同一系统投屏授权，按新画幅调整已有 VirtualDisplay，重建编码器及传输通道 |
| 故障恢复 | 开始投屏且允许自动重连时，异常中断后接收端清屏并保留会话 15 秒。新连接先发 ASCII `FLR!`。无有效预留回 2，忙碌回 0，可恢复回 1。随后在原连接建立全新双向 TLS，由 RECONNECT 在加密通道内提交旧 sid、epoch、resumeTicket、major 1 和 minor 1 |
| 隔离 | 双向 TLS 身份、sid、epoch、有效期和票据全部通过才消费预留。WELCOME 保留 sid，epoch 加一并轮换恢复票据。重做 CAPS、CONFIG、BIND、START。每代仅一个配置，configId 与 epoch 同步。每条新轨从序号 0 的配置和新的首帧开始，旧票据、旧配置不可复用 |

仅恢复至原目标地址。关闭自动重连仍允许旋转后的重配置。未实现跨地址迁移、冻结、隐藏及这些状态的恢复。扫码内容与 UDP 格式详见[网络约定](network.md)。

## 0.2 内部测试子集

### S1 首次配对

1. TCP 54682。发送端写 `FLP!`，接收端忙时发单字节 0 并关闭。接纳时显示限时 60 秒的一次性 PIN，发送单字节 1 和 16 字节随机事务标识。超时、取消或验证失败关闭连接，下一次重新生成。
2. 两端各先写本机证书公钥 SPKI 的 SHA-256 摘要 32 字节，再读对端摘要。二者不能相同。参与者标识为 `FLP1-S1/<事务>/<发送端摘要>/<接收端摘要>/send` 或同一前缀加 `/receive`，三段二进制均按原序使用小写十六进制。每端自行构造两方标识。
3. 按 [Pairing.kt](../shared/transport/src/jvmAndroid/kotlin/io/github/zhaibingye/flowlight/transport/Pairing.kt) 使用 BC 1.87 默认 JPAKEParticipant 配置和六个十进制字符。每轮双方先发后读，必须先验证再进入下一轮。第一轮按序为 gx1、gx2、proofX1 的两个整数、proofX2 的两个整数。第二轮为 A 和 proofX2s 的两个整数。第三轮为库生成的 macTag。每个整数以大端 uint16 字节数开头，后接 Java BigInteger.toByteArray 的最短有符号大端表示，限 1–385 字节。双方密钥确认完成后，接收端回单字节 1。关闭引导连接。
4. 控制、视频、可选音频依次另建双向 TLS 连接。每路必须匹配这次配对的对端公钥。只接受当前来源地址，身份仍由证书验证。每次会话独立建立 TLS 上下文。公钥摘要仅用于本次信任，配对引导不提供设备标识保密性。

### 会话限制

- 采用第 2 节的长度前缀和第 3 节的信封，JSON 只用对象、字符串、布尔、带符号 64 位整数和 null。双方同一连接内的请求按序处理，重复或跳号关闭连接，不重试。同一时刻只有一个会话。业务版本 1.0，epoch 和 configId 均为 1。
- HELLO 中 remember 为 false，不发 features。WELCOME 的 body 与信封均含 sid、epoch，receiverCaps 只报告 avc 与 aac，无恢复票据。CAPS 的 senderCaps 只含本次视频配置。CONFIG.video 与其相同，字段为 codec、width、height、fpsNum、fpsDen、bitrateBps、rotation。仅 AVC，分母为 1，rotation 为 0，长边最多 1920，总像素最多 1920×1080，帧率上限 30。
- 收到 READY 后用独立的五秒单次票据先绑定 VIDEO，再按需绑定 AUDIO。BIND 的 sid 和 epoch 在信封中，body 携带 configId、stream、ticket。BOUND 之后等 START → ACK，再按第 4 节传配置与数据。实际解码器在 Surface 可用时创建，READY 仅表示配置获准。
- 授权与启动合计限时 60 秒。发送端用 PING 查询接收状态。PONG 额外返回布尔字段 presented，在解码器首次向有效 Surface 提交画面后置真，不能据此推断屏幕实际亮起时刻。连接稳定后心跳周期 2 秒，控制读取超时 6 秒。媒体等待期间由控制通道判断连接存活。
- 发送端主动停止时尝试 STOP → ACK。接收端返回键、取消、错误或意外断开可直接关闭连接。未实现结构化 ERROR、独立 PRESENTED、暂停、隐藏、重配置、统计及恢复。后续新增这些消息前须补充兼容用例。

## 1　连接与状态

接收端在同一 TCP 端口接受多个连接。普通投屏使用一条双向控制连接、一条单向视频连接及可选的一条单向音频连接。每条都需通过身份和会话校验。首版的 UDP 仅作设备发现。

| 阶段 | 发送端 | 接收端 |
| --- | --- | --- |
| Discoverable | 从列表、二维码或地址选择设备 | 通告服务，空闲时无媒体资源 |
| Pairing | 无信任时请求 PIN 并执行 S1 | 显示六位码，完成双方确认。已信任设备跳过此阶段 |
| Negotiating | 双向 TLS 后 HELLO，声明版本与特性。收到 WELCOME 并取得系统授权后通过 CAPS 报告实际能力 | 预留唯一投屏槽位，成功返回 WELCOME。被占用时在引导阶段返回字节 0 |
| Configuring | 完成必要系统授权，提交 CONFIG，收到 READY 后绑定媒体连接 | 验证能力，准备解码器，发放一次性分通道票据 |
| Streaming | 各路 BOUND 后请求 START，获 ACK 才发配置和媒体 | 首个可显示帧后报告 PRESENTED，开始反馈 |
| Frozen / Hidden | 暂停提交新媒体，保持心跳 | 分别保留最后画面或纯黑，均清空待播声音并静音 |
| Recovering | 新控制连接经双向认证后发 RECONNECT | 只保留原身份的短时恢复权，不接纳其他发送端 |
| Ended | STOP、主动取消或权限失效，停止捕获 | 清屏、关闭旧代次、销毁票据并释放槽位，回到 Discoverable |

控制连接超时与用户授权时间分开。引导读取初始超时 5 秒，控制读取与等待媒体连接各 6 秒，媒体绑定票据有效 5 秒，系统授权预留最多 60 秒，期间继续心跳。配对限时按 [S1](security.md)。明确拒绝或取消不占用完整超时窗口。

## 2　帧边界

- 未配对引导连接以前四个 ASCII 字节 `FLP!` 标识，限定在 S1 配对状态。已知设备先发 `FLK!` 加 32 字节公钥摘要，恢复先发 `FLR!`。获单字节 1 后在原连接进入双向 TLS。首配后的新控制连接及媒体连接直接做双向 TLS。监听器只做有界协议分流，绝不把失败的 TLS 连接重新解释为首配。
- TLS 成功后，每条连接都以一条定长 4 字节无符号大端长度加 JSON 记录开始。控制首条只接受 HELLO 或 RECONNECT，媒体首条只接受 BIND。响应 WELCOME、BOUND 或 ERROR 同样有长度前缀。控制通道继续用 JSON，媒体在 BOUND 后只用第 4 节二进制帧。
- 长度为后续 UTF-8 字节数，不含自身。合法范围 1–65,536。只接受一个顶层对象，禁止重复键、无效 UTF-8、数组、非整数数值和深度超过 16 的嵌套。先验边界再分配内存。TCP 没有包边界，短读继续读，粘连时保留余下字节。记录中途关闭即丢弃残片。
- 业务版本由 HELLO 的 `major`、`minor` 协商。主版本必须相同，次版本取较低且双方支持的值。初版为 1、0，现有实现最高为 1、1。新增可选字段可跳过，未知必需特性或未协商媒体格式返回 UNSUPPORTED。不能靠应用版本猜协议。

## 3　控制记录

键区分大小写。每条带字符串 `type`、正整数 `id` 和对象 `body`。响应带 `replyTo` 指向请求 id。每方向每控制连接 id 从 1 递增，范围 1–2³¹−1，用尽前换连接。WELCOME 后的每条记录还带 `sid` 和 `epoch`。sid 为接收端随机生成的 128 位小写十六进制会话标识，epoch 为从 1 开始的正整数代次，最大为 2³¹−1。所有票据由安全随机源独立生成 32 字节，以无填充 Base64url 表示，禁止记录。

| 请求 → 结果 | 方向 | body 中的主要字段与约束 |
| --- | --- | --- |
| HELLO → WELCOME | 发 → 收 | major、minor、name、remember、reconnect，以及逐项协商的布尔扩展。回复协商版本、sid、epoch、resumeTicket、receiverCaps。身份来自双向 TLS，不能信任 name |
| CAPS → ACK | 发 → 收 | senderCaps 必须与稍后 CONFIG 的 video 相同。receiverCaps 在 WELCOME 返回。可选 display 内含 width、height、hz 和 hardware |
| CONFIG → READY | 发 → 收 | configId、video、audio、quality。回复确认的 configId、videoTicket 与可选 audioTicket，均仅用于对应通道，有效 5 秒 |
| BIND → BOUND | 发 → 收，媒体首条 | sid、epoch、configId、stream 和 ticket。验证同一双向认证身份，原子消费票据，仅允许一路对应流。BOUND 后该连接不再收控制 JSON |
| START → ACK | 发 → 收 | configId 必须匹配已就绪的所有必需通道。随后先传解码配置，再传关键帧 |
| PRESENTED | 收 → 发 | stream、configId、ptsUs，首帧提交显示时发一次。此事件不等同于光学端到端延迟 |
| FREEZE / HIDE → ACK | 发 → 收 | 接收端在实际静音并完成保帧或遮蔽后，返回 state 和 configId。旧数据不得穿透遮蔽 |
| RESUME → ACK | 发 → 收 | 用户主动恢复。保留控制连接，媒体轨道重新绑定。提交 READY 确认的新 configId。收到 ACK 后先发配置和 IDR |
| AUDIO → ACK | 发 → 收 | enabled 布尔值。关闭立即静音、排空并停采音。协商 liveControls 后开启时使用音轨票据，旧端仍使用原流程 |
| KEYFRAME | 收 → 发 | configId、reason。在 PONG 前最多每秒一次，同配置最多 3 次 |
| STATS | 收 → 发 | 每秒一次摘要，含 intervalMs、decoded、rendered、lateDrops、decodeUs、queueMs、audioUnderruns。无数据用 null。无须用户开启面板 |
| PING → PONG | 发 → 收 | 回显 originUs，发起方用本机单调时钟计算 RTT。不得直接相减两端系统时间 |
| RECONNECT → WELCOME | 发 → 收 | 旧 sid、epoch、resumeTicket、major、minor。成功后 epoch 加一，发新票据并返回原保护状态，再次协商与绑定 |
| STOP → ACK | 发 → 收 | reason。任一方可终止，不等待 ACK 才停止本地采集或清屏。重复停止无副作用 |
| ERROR | 收 → 发 | code、retryable，信封中带 replyTo。错误只含公开原因，界面在本地翻译 |

接收端主动结束时关闭连接。只有协商 controlEvents 的控制通道按前述规则缓存最近 64 个响应。每次重连重新协商。保护期间双方支持 liveControls 时只恢复控制通道并确认保护，主动恢复才重新 CONFIG、BIND 和 RESUME。旧版按对应的 RECONFIGURE 流程处理。无法保留冻结帧时用黑屏，恢复后首帧提交才解除遮蔽。

### 参数约定

| 字段 | 值 |
| --- | --- |
| quality | `auto`、`480p`、`720p`、`1080p`、`source`。表示用户偏好，和当前 video 参数分开 |
| configId | 控制层为正整数，首次 1。支持 liveControls 时，重连和显式恢复均递增。旧版随 epoch 递增。独立切换音轨保持编号。到上限前结束会话，禁止绕回 |
| video | codec 取 `avc` 或 `hevc`，另给 width、height、fpsNum、fpsDen、bitrateBps 和 rotation。fpsDen 固定为 1，码率单位为 bit/s，发送端旋正后 rotation 固定为 0 |
| audio | 关闭时 null。启用时 codec 为 `aac-lc`，sampleRate 为 48000，channels 为 2，bitrateBps 初值 128000 |
| 能力组合 | 发 CHECK_VIDEO 携带完整 video 对象，收 SUPPORT 的布尔 supported。只有通过的实际组合才可选用 |

## 4　音视频二进制记录

固定 32 字节头，所有多字节数采用网络字节序。以下偏移从 0 开始。单条记录只含同一轨的一份压缩访问单元或一份解码配置，不含容器、JSON 或 Base64。

| 偏移 | 字节 | 字段 | 1.0 约定 |
| --- | ---: | --- | --- |
| 0–3 | 4 | magic | ASCII `FLP1` |
| 4 | 1 | stream | 1 视频，2 音频，必须和连接用途一致 |
| 5 | 1 | flags | 位 0 为配置，位 1 为视频随机访问帧，位 2 为时间线不连续。其余必须为零。配置与关键帧互斥 |
| 6–7 | 2 | headerBytes | 固定 32 |
| 8–11 | 4 | configId | 无符号，与已确认配置一致 |
| 12–15 | 4 | sequence | 每次绑定的轨道从 0 递增，配置也计数，按 2³² 回绕 |
| 16–23 | 8 | ptsUs | 无符号微秒，同一会话共用采集起点。配置用 0。首版不启用帧重排 |
| 24–27 | 4 | payloadBytes | 无符号，不含帧头。视频上限 16 MiB，音频和配置上限 64 KiB，禁止零长度 |
| 28–31 | 4 | reserved | 1.0 全零 |

视频为 Annex B，每个 NAL 以四字节起始码分隔，每条画面记录是一个完整访问单元。AVC 配置含 SPS、PPS，HEVC 含 VPS、SPS、PPS。每次新配置第一张图为 IDR。音频先送 AudioSpecificConfig，再逐个传原始 AAC-LC 访问单元，不带 ADTS。首版按 `ptsUs` 呈现，配置记录不拿来计算时钟。

按票据约定的 epoch 解释媒体数据。只按有效长度读取，不预分配 16 MiB 常驻缓冲。超限或边界不可信则关闭该流并请求降级。配置过期的合法记录不得进入解码器。CONFIG 切换时关闭旧媒体连接并重新 BIND，避免旧 TCP 积压拖住新画面。仅帧率或码率在已协商范围内变化时无需重建连接。

## 5　超时与故障

发送端串行发送 PING，控制套接字读取超时 6 秒。断开后接收端释放播放器并清屏，普通断网约 3 秒后提示重连。保留窗口 15 秒，发送端约在第 0、1、3、7、12 秒尝试。主动停止不保留恢复权。双方支持时可单独关闭音频，否则重建媒体连接。

ERROR 仅使用 VERSION、UNSUPPORTED、BAD_FRAME、BAD_STATE、CODEC、EXPIRED 和 REVOKED，当前 retryable=false。忙碌、未记住和无预留使用引导状态字节。授权取消、超时与 EOF 为本地事件，不构造额外错误码。

## 6　最小互通样本

已测帧头固定样本和长度边界。首个视频配置若含 24 字节有效参数集，头长 32，flags 为 1，configId 为 1，sequence 与 ptsUs 为 0，记录应共 56 字节。将 payloadBytes 改为 16 MiB 加 1，应在分配前拒绝。

已测首个关键帧的 sequence 为 1，flags 为 2。两条连续记录在逐字节拆读时可复原，截断、错序、错配置和超出目标缓冲区的记录被拒绝。共享传输测试已验证旧 epoch 的配置被拒绝。音频每 1024 样本一帧时，48 kHz 的 3 帧合计 64,000 微秒，按总样本数换算，避免逐帧取整漂移。
