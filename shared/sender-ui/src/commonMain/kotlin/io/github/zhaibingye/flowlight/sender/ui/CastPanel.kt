package io.github.zhaibingye.flowlight.sender.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.text.*
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldDecorator
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.foundation.text.input.TextObfuscationMode
import androidx.compose.foundation.text.input.clearText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.*
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.zhaibingye.flowlight.core.SenderPreferences
import io.github.zhaibingye.flowlight.core.DevicePreferences

enum class CastStage { Idle, Connecting, Pin, Verifying, Consent, Starting, Reconnecting, Live }

enum class Protection { LIVE, FROZEN, HIDDEN }

@Composable
fun ProtectionButtons(state: Protection?, change: (Protection) -> Unit) {
    if (state == null) return
    Row(Modifier.fillMaxWidth().padding(bottom = 14.dp), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        (when (state) {
            Protection.LIVE -> listOf("冻结" to Protection.FROZEN, "隐藏" to Protection.HIDDEN)
            Protection.FROZEN -> listOf("恢复画面" to Protection.LIVE, "隐藏" to Protection.HIDDEN)
            Protection.HIDDEN -> listOf("恢复画面" to Protection.LIVE)
        }).forEach { (label, next) ->
            Box(Modifier.weight(1f).height(52.dp).clip(RoundedCornerShape(13.dp))
                .background(palette.control).clickable(role = Role.Button) { change(next) },
                contentAlignment = Alignment.Center) { Caption(label, palette.accent, 17, true) }
        }
    }
}

@Composable
fun SessionSoundButton(enabled: Boolean?, change: () -> Unit) {
    if (enabled == null) return
    Box(Modifier.fillMaxWidth().padding(bottom = 14.dp).height(48.dp)
        .clip(RoundedCornerShape(13.dp)).background(palette.control)
        .clickable(role = Role.Button, onClick = change), contentAlignment = Alignment.Center) {
        Caption(if (enabled) "关闭系统声音" else "开启系统声音", palette.accent, 16, true)
    }
}

data class Nearby(val name: String, val address: String, val id: String, val busy: Boolean, val knownKey: String?)
data class Saved(val name: String, val key: String, val preferences: DevicePreferences = DevicePreferences())

class Casting(
    val stage: CastStage, val detail: String,
    val connect: (String, String, SenderPreferences) -> Unit,
    val submit: (CharArray, Boolean) -> Unit, val cancel: () -> Unit,
    val nearby: List<Nearby>, val saved: List<Saved>, val searching: Boolean,
    val refresh: () -> Unit, val scan: (SenderPreferences) -> Unit, val forget: (String) -> Unit, val allowScan: Boolean = true,
    val save: (String, DevicePreferences) -> Unit, val releases: ReleaseActions? = null,
    val destination: String? = null,
)

@Composable
private fun Caption(value: String, color: Color = palette.text, size: Int = 16, bold: Boolean = false,
                    lines: Int = Int.MAX_VALUE) {
    BasicText(value, maxLines = lines, overflow = TextOverflow.Ellipsis, style = TextStyle(color = color, fontSize = size.sp,
        lineHeight = (size + 5).sp, fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal))
}

@Composable
private fun NearbyPanel(state: Casting, prefs: SenderPreferences, audioAvailable: Boolean, manual: () -> Unit) {
    val blue = palette.accent
    val note = palette.muted
    var manage by remember { mutableStateOf(false) }
    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
        Caption("附近设备", size = 25, bold = true)
        Spacer(Modifier.weight(1f))
        Box(Modifier.clickable(role = Role.Button, onClick = state.refresh).padding(12.dp)) {
            Caption(if (state.searching) "重新搜索" else "刷新", blue)
        }
    }
    if (state.detail.isNotEmpty()) {
        Spacer(Modifier.height(8.dp))
        Caption(state.detail, palette.warning)
    }
    Spacer(Modifier.height(14.dp))
    if (state.nearby.isEmpty()) {
        Column(Modifier.fillMaxWidth().padding(vertical = 18.dp), horizontalAlignment = Alignment.CenterHorizontally) {
            Caption(if (state.searching) "正在搜索附近设备…" else "未找到设备", size = 18, bold = true)
            Spacer(Modifier.height(7.dp))
            Caption("投影仪连入同一 Wi-Fi 或热点后，打开流光接收端", note, 14)
            if (!state.searching) Caption("搜索不到时，可手动输入投影上的 IP", note, 14)
        }
    }
    state.nearby.forEach { device ->
        Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(17.dp)).background(palette.card)
            .clickable(enabled = !device.busy, role = Role.Button) {
                state.connect(device.address, device.id, prefs)
            }.padding(horizontal = 14.dp, vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
            Canvas(Modifier.size(36.dp, 30.dp)) {
                val tint = if (device.busy) note else blue
                drawRoundRect(tint, size = androidx.compose.ui.geometry.Size(size.width, size.height * .76f),
                    cornerRadius = androidx.compose.ui.geometry.CornerRadius(4.dp.toPx()), style = androidx.compose.ui.graphics.drawscope.Stroke(2.dp.toPx()))
                drawLine(tint, androidx.compose.ui.geometry.Offset(size.width * .24f, size.height * .98f),
                    androidx.compose.ui.geometry.Offset(size.width * .76f, size.height * .98f), 2.dp.toPx())
            }
            Spacer(Modifier.width(14.dp))
            Column(Modifier.weight(1f)) {
                Caption(device.name, if (device.busy) note else palette.text, 18, true, 2)
                Caption(device.address + if (device.knownKey != null) " · 已记住" else "", note, 13)
                val custom = state.saved.firstOrNull { it.key == device.knownKey }?.preferences
                if (custom != null && custom != DevicePreferences()) {
                    val choices = custom.resolve(prefs)
                    val audio = if (choices.audio && audioAvailable) "声音开启" else "仅画面"
                    Caption("专属 · ${choices.quality.label} · $audio", note, 13)
                }
            }
            Caption(if (device.busy) "使用中" else "连接 ›", if (device.busy) note else blue)
        }
        Spacer(Modifier.height(9.dp))
    }
    Spacer(Modifier.height(10.dp))
    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        (if (state.allowScan) listOf("扫码连接" to { state.scan(prefs) }, "手动连接" to manual)
        else listOf("手动连接" to manual)).forEach { (label, action) ->
            Box(Modifier.weight(1f).height(50.dp).clip(RoundedCornerShape(13.dp))
                .background(palette.control).clickable(role = Role.Button, onClick = action),
                contentAlignment = Alignment.Center) { Caption(label, blue, 16, true) }
        }
    }
    if (state.saved.isNotEmpty()) {
        Box(Modifier.fillMaxWidth().clickable { manage = !manage }.padding(vertical = 14.dp)) {
            Caption("已记住的设备  ·  ${state.saved.size}   " + if (manage) "∧" else "∨", note, 14)
        }
        var editing by remember { mutableStateOf<String?>(null) }
        var removing by remember { mutableStateOf<String?>(null) }
        if (manage) state.saved.forEach { item ->
            key(item.key) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    Column(Modifier.weight(1f)) {
                        Caption(item.name, size = 15, bold = true, lines = 2)
                        Caption(item.key.take(8) + if (item.preferences != DevicePreferences()) " · 专属设置" else " · 跟随全局", note, 13)
                    }
                    Box(Modifier.clickable(role = Role.Button) {
                        editing = if (editing == item.key) null else item.key
                        removing = null
                    }.padding(12.dp)) { Caption("偏好", blue, 15) }
                    Box(Modifier.clickable(role = Role.Button) {
                        editing = null
                        removing = item.key
                    }.padding(12.dp)) { Caption("忘记设备", palette.danger, 14) }
                }
                if (editing == item.key) DeviceEditor(item, prefs, audioAvailable, {
                    state.save(item.key, it)
                    editing = null
                }) { editing = null }
                if (removing == item.key) {
                    Caption("忘记后将清除专属设置，下次连接需要重新配对。", note, 14)
                    Row {
                        Box(Modifier.clickable { removing = null }.padding(12.dp)) { Caption("取消", blue) }
                        Box(Modifier.clickable { removing = null; state.forget(item.key) }.padding(12.dp)) {
                            Caption("确认忘记", palette.danger)
                        }
                    }
                }
            }
        }
    }
}

/** Survives switching between a narrow and a two-column window. No pairing secrets. */
class ConnectionForm {
    var manual by mutableStateOf(false)
        private set
    internal val address = TextFieldState()
    internal fun clear() {
        manual = false
        address.clearText()
    }
    fun showManual() { manual = true }
    fun back(stage: CastStage, cancel: () -> Unit): Boolean = when {
        stage == CastStage.Pin -> { cancel(); true }
        stage == CastStage.Idle && manual -> {
            clear()
            true
        }
        else -> false
    }
}

internal class PairingInput {
    val pin = TextFieldState()
    var rememberDevice by mutableStateOf(true)
    fun clear() = pin.clearText()
}

@Composable
internal fun CastPanel(state: Casting, prefs: SenderPreferences, audioAvailable: Boolean, form: ConnectionForm,
                       entry: PairingInput, controls: (@Composable () -> Unit)? = null) {
    val stage = state.stage
    if (stage == CastStage.Idle && !form.manual) {
        NearbyPanel(state, prefs, audioAvailable, form::showManual)
        return
    }
    val pairing = stage == CastStage.Pin
    val idle = stage == CastStage.Idle
    val live = stage == CastStage.Live
    val address = form.address
    // The PIN belongs only to this pairing attempt. Never put it into saved state.
    val pin = entry.pin
    val focus = LocalFocusManager.current
    val field = remember { FocusRequester() }
    val enabled = when {
        pairing -> pin.text.length == 6
        idle -> address.text.isNotEmpty()
        else -> true
    }
    fun submit() {
        if (!enabled) return
        focus.clearFocus()
        when {
            idle -> state.connect(address.text.toString(), "", prefs)
            pairing -> {
                val digits = pin.text
                if (digits.length != 6) return
                val code = CharArray(digits.length) { digits[it] }
                pin.clearText()
                state.submit(code, entry.rememberDevice)
            }
            else -> state.cancel()
        }
    }

    Column(Modifier.fillMaxWidth()) {
        val title = when (stage) {
            CastStage.Idle -> "手动连接"
            CastStage.Connecting -> "正在连接"
            CastStage.Pin -> "输入配对码"
            CastStage.Verifying -> "正在验证设备"
            CastStage.Consent -> "等待系统授权"
            CastStage.Starting -> "等待第一帧"
            CastStage.Reconnecting -> "正在重连"
            CastStage.Live -> "正在投屏"
        }
        BasicText(title, style = TextStyle(color = palette.text, fontSize = 27.sp, fontWeight = FontWeight.Bold))
        Spacer(Modifier.height(12.dp))
        if (!idle && state.destination != null) {
            Caption("所选设备  ·  " + state.destination, palette.muted, 14, lines = 2)
            Spacer(Modifier.height(8.dp))
        }
        val note = when {
            pairing -> "输入投影上显示的六位数字，60 秒内有效。"
            idle && state.detail.isEmpty() -> "在投影仪上打开流光接收端，输入屏幕上的 IP 地址。"
            else -> state.detail
        }
        BasicText(note, style = TextStyle(color = if (idle && state.detail.isNotEmpty()) palette.warning
            else palette.muted, fontSize = 16.sp, lineHeight = 24.sp))
        Spacer(Modifier.height(24.dp))
        if (idle || pairing) {
            val value = if (pairing) pin else address
            val hint = if (pairing) "六位配对码" else "IP 地址或 IP:端口"
            key(stage) {
                val modifier = Modifier.fillMaxWidth().focusRequester(field).semantics { contentDescription = hint }
                val style = TextStyle(color = palette.text, fontSize = 23.sp, letterSpacing = if (pairing) 6.sp else 1.sp)
                val cursor = SolidColor(palette.accent)
                val decorator = TextFieldDecorator { input ->
                    Box(Modifier.fillMaxWidth().heightIn(min = 64.dp)
                        .background(palette.control, RoundedCornerShape(13.dp)).padding(16.dp),
                        contentAlignment = Alignment.CenterStart) {
                        if (value.text.isEmpty()) BasicText(hint, style = TextStyle(color = palette.muted, fontSize = 17.sp))
                        input()
                    }
                }
                if (pairing) {
                    BasicSecureTextField(pin, modifier, textStyle = style, cursorBrush = cursor, decorator = decorator,
                        textObfuscationMode = TextObfuscationMode.Hidden,
                        inputTransformation = InputTransformation {
                            for (i in length - 1 downTo 0) if (charAt(i) !in '0'..'9') replace(i, i + 1, "")
                            if (length > 6) replace(6, length, "")
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.NumberPassword, imeAction = ImeAction.Done),
                        onKeyboardAction = { submit() })
                } else {
                    BasicTextField(address, modifier, textStyle = style, cursorBrush = cursor, decorator = decorator,
                        lineLimits = TextFieldLineLimits.SingleLine,
                        inputTransformation = InputTransformation {
                            val text = asCharSequence().toString()
                            val trimmed = text.trim().take(32)
                            if (text != trimmed) replace(0, length, trimmed)
                        },
                        keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Ascii, imeAction = ImeAction.Done),
                        onKeyboardAction = { submit() })
                }
                LaunchedEffect(stage) { field.requestFocus() }
            }
            Spacer(Modifier.height(16.dp))
        }
        if (pairing) {
            Row(Modifier.fillMaxWidth().height(48.dp).toggleable(entry.rememberDevice, role = Role.Checkbox) { entry.rememberDevice = it },
                verticalAlignment = Alignment.CenterVertically) {
                Caption(if (entry.rememberDevice) "☑  记住此设备" else "☐  记住此设备", palette.accent)
            }
            Caption(if (entry.rememberDevice) "公共场所可取消勾选，下次连接需重新配对。"
                else "只信任本次投屏和短时重连。", palette.muted, 13)
            Spacer(Modifier.height(12.dp))
        }
        if (live) controls?.invoke()
        val button = when {
            idle -> "连接投影仪"
            pairing -> "验证配对码"
            live -> "停止投屏"
            else -> "取消连接"
        }
        Box(Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(13.dp))
            .background(when {
                !enabled -> palette.line
                live -> Color(0xffcb364e)
                else -> Color(0xff3855f5)
            }).clickable(enabled = enabled, role = Role.Button) { submit() }, contentAlignment = Alignment.Center) {
            BasicText(button, style = TextStyle(color = if (enabled) Color.White else palette.muted, fontSize = 18.sp, fontWeight = FontWeight.Bold))
        }
        if (idle) {
            Box(Modifier.fillMaxWidth().height(52.dp).clickable(role = Role.Button) {
                form.back(stage, state.cancel)
            }, contentAlignment = Alignment.Center) {
                Caption("返回附近设备", palette.accent)
            }
        }
        if (pairing) {
            Box(Modifier.fillMaxWidth().height(54.dp).clickable { state.cancel() }, contentAlignment = Alignment.Center) {
                BasicText("取消", style = TextStyle(color = palette.text, fontSize = 16.sp))
            }
        }
    }
}
