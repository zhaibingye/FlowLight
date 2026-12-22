package io.github.zhaibingye.flowlight.sender.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.zhaibingye.flowlight.core.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class FlowColors(val dark: Boolean) {
    val background = if (dark) Color(0xff101520) else Color(0xfff6f8fc)
    val text = if (dark) Color.White else Color(0xff13203a)
    val muted = if (dark) Color(0xffb0c0d9) else Color(0xff51617a)
    val accent = if (dark) Color(0xff87dfff) else Color(0xff174bc6)
    val card = if (dark) Color(0xff1a253a) else Color.White
    val control = if (dark) Color(0xff23314b) else Color(0xffe5edff)
    val line = if (dark) Color(0xff344259) else Color(0xffced9ec)
    val warning = if (dark) Color(0xffffc682) else Color(0xff984506)
    val danger = if (dark) Color(0xffffaeae) else Color(0xffb01c3b)
    val gradient = if (dark) listOf(Color(0xff143754), Color(0xff14244f), Color(0xff281b54))
        else listOf(Color(0xffd9f4ff), Color(0xffe3edff), Color(0xffede6ff))
}

val LocalFlowColors = staticCompositionLocalOf { FlowColors(true) }
val palette: FlowColors @Composable get() = LocalFlowColors.current

@Composable
fun FlowTheme(appearance: Appearance, content: @Composable () -> Unit) {
    val dark = when (appearance) {
        Appearance.SYSTEM -> isSystemInDarkTheme()
        Appearance.DARK -> true
        Appearance.LIGHT -> false
    }
    CompositionLocalProvider(LocalFlowColors provides remember(dark) { FlowColors(dark) }, content = content)
}

@Composable private fun Note(text: String, tint: Color = palette.text, bold: Boolean = false) {
    BasicText(text, style = TextStyle(color = tint, fontSize = 14.sp, lineHeight = 21.sp,
        fontWeight = if (bold) FontWeight.SemiBold else FontWeight.Normal))
}

@Composable private fun Action(label: String, modifier: Modifier = Modifier, primary: Boolean = false,
                               onClick: () -> Unit) {
    Box(modifier.clip(RoundedCornerShape(11.dp)).background(if (primary) Color(0xff3855f5) else palette.control)
        .clickable(role = Role.Button, onClick = onClick).heightIn(min = 44.dp).padding(8.dp),
        contentAlignment = Alignment.Center) { Note(label, if (primary) Color.White else palette.accent, true) }
}

@Composable fun ThemePicker(value: Appearance, select: (Appearance) -> Unit) {
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Note("外观", bold = true)
        Row(horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            Appearance.entries.forEach {
                val chosen = value == it
                Box(Modifier.weight(if (it == Appearance.SYSTEM) 1.45f else 1f)
                    .clip(RoundedCornerShape(10.dp)).background(if (chosen) Color(0xff3855f5) else palette.control)
                    .selectable(chosen, role = Role.RadioButton) { select(it) }
                    .heightIn(min = 44.dp).padding(5.dp), contentAlignment = Alignment.Center) {
                    Note((if (chosen) "✓ " else "") + it.label, if (chosen) Color.White else palette.text)
                }
            }
        }
    }
}

class ReleaseActions(val version: String, val check: () -> ReleaseResult, val open: () -> Boolean)

@Composable fun UpdatePanel(actions: ReleaseActions) {
    val scope = rememberCoroutineScope()
    var busy by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf<ReleaseResult?>(null) }
    var showUrl by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(9.dp)) {
        Note("流光  " + actions.version + "  ·  GPLv3", bold = true)
        Note("仅在点击后访问 GitHub，检查正式版。不会自动下载或安装。", palette.muted)
        if (busy) Note("正在检查更新…", palette.accent) else {
            result?.let { Note(it.message, if (it.status == ReleaseStatus.AVAILABLE) palette.accent else palette.muted) }
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Action("检查更新", Modifier.weight(1f)) {
                    busy = true
                    showUrl = false
                    scope.launch {
                        try { result = withContext(Dispatchers.Default) { actions.check() } }
                        finally { busy = false }
                    }
                }
                if (result != null) Action("查看发布页", Modifier.weight(1f)) { showUrl = !actions.open() }
            }
        }
        if (showUrl) Note("请在浏览器中打开 $RELEASES_URL", palette.muted)
    }
}

@Composable private fun <T : Any> Choice(title: String, selected: T?, global: T, options: List<T>,
                                       label: (T) -> String, change: (T?) -> Unit) {
    var open by remember { mutableStateOf(false) }
    fun text(value: T?) = value?.let(label) ?: "跟随全局 · " + label(global)
    Column {
        Row(Modifier.fillMaxWidth().clickable(role = Role.Button) { open = !open }
            .heightIn(min = 46.dp), verticalAlignment = Alignment.CenterVertically) {
            Note(title)
            Spacer(Modifier.weight(1f))
            Note(text(selected) + if (open) "  ∧" else "  ∨", palette.accent)
        }
        if (open) (listOf(null) + options).forEach { item ->
            val active = item == selected
            Box(Modifier.fillMaxWidth().selectable(active, role = Role.RadioButton) {
                change(item)
                open = false
            }.padding(horizontal = 12.dp, vertical = 11.dp)) {
                Note((if (active) "✓  " else "") + text(item), if (active) palette.accent else palette.text)
            }
        }
    }
}

@Composable internal fun DeviceEditor(device: Saved, prefs: SenderPreferences, audioAvailable: Boolean,
                                      save: (DevicePreferences) -> Unit, close: () -> Unit) {
    var value by remember(device.key, device.preferences) { mutableStateOf(device.preferences) }
    val switches = listOf(true, false)
    val enabled = { on: Boolean -> if (on) "开启" else "关闭" }
    Column(Modifier.fillMaxWidth().background(palette.card, RoundedCornerShape(14.dp)).padding(14.dp)) {
        Note(device.name + "  ·  " + device.key.take(8), bold = true)
        Note("仅对这台设备生效，下次连接时使用。", palette.muted)
        Choice("画质", value.quality, prefs.quality, Quality.entries, { it.label }) { value = value.copy(quality = it) }
        Choice("系统声音", value.audio, prefs.audio, switches, enabled) { value = value.copy(audio = it) }
        if (!audioAvailable) Note("当前仅传画面。声音偏好会保留，投送整屏且系统支持时生效。", palette.muted)
        Choice("视频编码", value.encoding, prefs.encoding, Encoding.entries, { it.label }) {
            value = value.copy(encoding = it)
        }
        Choice("自动重连", value.reconnect, prefs.reconnect, switches, enabled) { value = value.copy(reconnect = it) }
        Choice("性能统计", value.stats, prefs.stats, switches, enabled) { value = value.copy(stats = it) }
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            Action("取消", Modifier.weight(1f), onClick = close)
            Action("保存", Modifier.weight(1f), true) { save(value) }
        }
        Box(Modifier.fillMaxWidth().clickable(role = Role.Button) { save(DevicePreferences()) }
            .padding(top = 15.dp, bottom = 5.dp), contentAlignment = Alignment.Center) {
            Note("恢复全局默认", palette.accent)
        }
    }
}
