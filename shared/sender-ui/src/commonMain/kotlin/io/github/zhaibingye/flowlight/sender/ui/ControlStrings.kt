package io.github.zhaibingye.flowlight.sender.ui

import io.github.zhaibingye.flowlight.core.ControlError

fun controlErrorText(code: ControlError) = when (code) {
    ControlError.VERSION -> "投屏协议版本不兼容，请检查两端版本。"
    ControlError.UNSUPPORTED -> "接收端不支持这项设置，请改用自动画质和 H.264。"
    ControlError.BAD_STATE, ControlError.BAD_FRAME -> "投屏状态不一致，请重新连接。"
    ControlError.CODEC -> "接收端无法解码当前规格，请降低画质或改用 H.264。"
    ControlError.EXPIRED -> "重连已超时，请重新选择设备。"
    ControlError.REVOKED -> "配对已撤销，请忘记设备后重新配对。"
}

fun playbackText(fps: Long, lateDrops: Long) = "接收端 ${fps} 帧/秒 · 本次采样迟到丢帧 $lateDrops"
