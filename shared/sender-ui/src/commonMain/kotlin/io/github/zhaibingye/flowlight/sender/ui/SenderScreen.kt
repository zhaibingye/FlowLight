package io.github.zhaibingye.flowlight.sender.ui

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.zhaibingye.flowlight.core.Quality
import io.github.zhaibingye.flowlight.core.Encoding
import io.github.zhaibingye.flowlight.core.SenderPreferences

private val Blue = Color(0xff3855f5)

@Composable
private fun Label(text: String, size: Int, color: Color = palette.text, bold: Boolean = false) {
    BasicText(text, style = TextStyle(color = color, fontSize = size.sp, lineHeight = (size + 7).sp,
        fontWeight = if (bold) FontWeight.Bold else FontWeight.Normal))
}

@Composable
fun SenderScreen(
    prefs: SenderPreferences, audioAvailable: Boolean, casting: Casting,
    source: (@Composable () -> Unit)? = null, controls: (@Composable () -> Unit)? = null,
    systemPicker: Boolean? = null, onPickerChange: (Boolean) -> Unit = {},
    form: ConnectionForm = remember { ConnectionForm() },
    onChange: (SenderPreferences) -> Unit,
) {
    BoxWithConstraints(Modifier.fillMaxSize().background(palette.background).safeDrawingPadding().imePadding()) {
        // Keep the opt-out across resizes. The input exists only in this composition and stage.
        val entry = remember(casting.stage) { PairingInput() }
        DisposableEffect(entry) { onDispose { entry.clear() } }
        val wide = maxWidth >= 690.dp && source != null
        val compactPadding = if (maxWidth < 380.dp) 14.dp else 22.dp
        val scroll = rememberScrollState()
        LaunchedEffect(casting.stage) {
            if (casting.stage == CastStage.Live) form.clear()
            if (casting.stage == CastStage.Live || casting.stage == CastStage.Reconnecting) scroll.scrollTo(0)
        }
        Column(Modifier.fillMaxWidth().verticalScroll(scroll)) {
            Row(Modifier.fillMaxWidth().padding(horizontal = 24.dp, vertical = 19.dp),
                verticalAlignment = Alignment.CenterVertically) {
                Mark()
                Spacer(Modifier.width(10.dp))
                Label(if (wide) "流光 FlowLight" else "流光", 24, bold = true)
                Spacer(Modifier.weight(1f))
                Label("局域网投屏", 14, palette.accent)
            }
            Divider()
            if (wide) {
                Row(Modifier.fillMaxWidth().height(IntrinsicSize.Min)) {
                    Column(Modifier.weight(.44f).padding(26.dp)) {
                        source.invoke()
                        Spacer(Modifier.height(20.dp))
                        if (casting.stage == CastStage.Idle) Preferences(prefs, audioAvailable, onChange)
                    }
                    Spacer(Modifier.fillMaxHeight().width(1.dp).background(palette.line))
                    Column(Modifier.weight(.56f).padding(30.dp)) { CastPanel(casting, prefs, audioAvailable, form, entry, controls) }
                }
            } else {
                Column(Modifier.widthIn(max = 560.dp).align(Alignment.CenterHorizontally)
                    .padding(compactPadding)) {
                    val sourceFirst = casting.stage == CastStage.Idle && !form.manual
                    if (source != null && sourceFirst) {
                        source()
                        Spacer(Modifier.height(22.dp))
                    }
                    CastPanel(casting, prefs, audioAvailable, form, entry, controls)
                    if (source != null && !sourceFirst) {
                        Spacer(Modifier.height(22.dp))
                        source()
                    }
                    Spacer(Modifier.height(36.dp))
                    if (casting.stage == CastStage.Idle) {
                        if (systemPicker != null) ScopePicker(systemPicker, onPickerChange)
                        Preferences(prefs, audioAvailable, onChange, source == null, casting.releases, systemPicker == true)
                    }
                }
            }
        }
    }
}

@Composable
private fun ScopePicker(systemPicker: Boolean, onChange: (Boolean) -> Unit) {
    Label("共享范围", 18, bold = true)
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        listOf("整屏", "系统选择").forEachIndexed { index, name ->
            val selected = (index == 1) == systemPicker
            Box(Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                .background(if (selected) Blue else palette.line)
                .selectable(selected, role = Role.RadioButton) { onChange(index == 1) }
                .padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                Label((if (selected) "✓ " else "") + name, 16, if (selected) Color.White else palette.text)
            }
        }
    }
    Label(if (systemPicker) "仅传画面。请在授权页选单个应用，若只提供整屏且不想共享，请取消。"
        else "想只投一个应用？切换到系统选择。", 13, palette.muted)
    Spacer(Modifier.height(14.dp))
}

@Composable
fun EncodingPicker(selectedEncoding: Encoding, change: (Encoding) -> Unit) {
    Label("视频编码", 14, palette.muted)
    Row(Modifier.fillMaxWidth().padding(vertical = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
        Encoding.entries.forEach { item ->
            val selected = selectedEncoding == item
            Box(Modifier.weight(1f).clip(RoundedCornerShape(10.dp))
                .background(if (selected) Blue else palette.line)
                .selectable(selected, role = Role.RadioButton) { change(item) }
                .padding(vertical = 12.dp), contentAlignment = Alignment.Center) {
                Label((if (selected) "✓ " else "") + item.label, 14, if (selected) Color.White else palette.text)
            }
        }
    }
}

@Composable
private fun Preferences(prefs: SenderPreferences, audioAvailable: Boolean, change: (SenderPreferences) -> Unit, android: Boolean = false, releases: ReleaseActions? = null, systemPicker: Boolean = false) {
    var dropdown by remember { mutableStateOf(false) }
    Divider()
    Row(Modifier.fillMaxWidth().clickable { dropdown = !dropdown }.padding(vertical = 18.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Label("画质", 18, bold = true)
        Spacer(Modifier.weight(1f))
        Label(prefs.quality.label + if (dropdown) "   ∧" else "   ∨", 16, palette.muted)
    }
    if (dropdown) {
        Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(palette.card)) {
            Quality.entries.forEach { quality ->
                val selected = prefs.quality == quality
                Row(Modifier.fillMaxWidth().selectable(selected, role = Role.RadioButton, onClick = {
                    change(prefs.copy(quality = quality))
                    dropdown = false
                }).padding(horizontal = 18.dp, vertical = 13.dp)) {
                    Label(quality.label, 16, if (selected) palette.accent else palette.text)
                    Spacer(Modifier.weight(1f))
                    if (selected) Label("✓", 16, palette.accent)
                }
            }
        }
    }
    Divider()
    val audio = prefs.audio && audioAvailable
    Row(Modifier.fillMaxWidth().toggleable(audio, enabled = audioAvailable, role = Role.Switch) {
        change(prefs.copy(audio = it))
    }.padding(vertical = 18.dp), verticalAlignment = Alignment.CenterVertically) {
        Label("系统声音", 18, bold = true)
        Spacer(Modifier.weight(1f))
        Box(Modifier.size(46.dp, 26.dp).background(if (audio) Blue else palette.line, CircleShape).padding(3.dp),
            contentAlignment = if (audio) Alignment.CenterEnd else Alignment.CenterStart) {
            Box(Modifier.size(20.dp).background(Color.White, CircleShape))
        }
    }
    Divider()
    if (android) {
        var advanced by remember { mutableStateOf(false) }
        Row(Modifier.fillMaxWidth().clickable { advanced = !advanced }.padding(vertical = 16.dp)) {
            Label("高级设置", 17, bold = true)
            Spacer(Modifier.weight(1f))
            Label(prefs.encoding.label + if (advanced) "   ∧" else "   ∨", 16, palette.muted)
        }
        if (advanced) {
            ThemePicker(prefs.appearance) { change(prefs.copy(appearance = it)) }
            Spacer(Modifier.height(18.dp))
            EncodingPicker(prefs.encoding) { change(prefs.copy(encoding = it)) }
            Label("自动优先使用 H.264。H.265 需要两端都支持硬件编解码。", 13, palette.muted)
            Box(Modifier.fillMaxWidth().toggleable(prefs.reconnect, role = Role.Checkbox) {
                change(prefs.copy(reconnect = it))
            }.padding(vertical = 16.dp)) {
                Label(if (prefs.reconnect) "☑  断线后自动重连" else "☐  断线后自动重连", 16)
            }
            Box(Modifier.fillMaxWidth().toggleable(prefs.stats, role = Role.Checkbox) {
                change(prefs.copy(stats = it))
            }.padding(vertical = 15.dp)) {
                Label(if (prefs.stats) "☑  性能统计" else "☐  性能统计", 16)
            }
            if (releases != null) {
                Divider()
                Spacer(Modifier.height(16.dp))
                UpdatePanel(releases)
                Spacer(Modifier.height(16.dp))
            }
        }
        Divider()
    }
    Spacer(Modifier.height(15.dp))
    Label(if (!android && audioAvailable) "自动首试 720p，网络拥堵时自动降低画质。"
        else if (!android && !audioAvailable) "仅共享所选窗口。无法单独采集窗口声音，已关闭系统混音。" else if (systemPicker) "系统选择模式仅共享画面。需要声音时请改用整屏。" else if (audioAvailable) "原画根据设备能力选择分辨率。网络拥堵时自动降低画质。" else "此系统版本仅支持画面，采集内音需要 Android 10 或更高版本。", 13, palette.muted)
}

@Composable
private fun Divider() = Spacer(Modifier.fillMaxWidth().height(1.dp).background(palette.line))

@Composable
private fun Mark() {
    Canvas(Modifier.size(42.dp)) { drawFlowMark() }
}

fun DrawScope.drawFlowMark() {
    scale(size.width / 100, size.height / 100, Offset.Zero) {
        drawPath(Path().apply {
            moveTo(14f,71f); lineTo(22f,51f); cubicTo(39f,35f,66f,46f,89f,36f)
            quadraticTo(81f,58f,58f,58f); lineTo(27f,61f); close()
        }, Brush.horizontalGradient(listOf(Color.Cyan, Blue), endX = 90f))
        drawPath(Path().apply {
            moveTo(4f,95f); lineTo(15f,49f); cubicTo(22f,23f,32f,17f,58f,20f)
            cubicTo(39f,34f,40f,62f,29f,77f); cubicTo(24f,84f,12f,88f,4f,95f); close()
        }, Brush.verticalGradient(listOf(Blue, Color(0xffbe22ff)), startY = 28f, endY = 95f))
        drawPath(Path().apply {
            moveTo(12f,60f); lineTo(19f,30f); cubicTo(29f,1f,71f,19f,97f,5f)
            cubicTo(87f,38f,63f,27f,36f,37f); quadraticTo(20f,43f,12f,60f); close()
        }, Brush.horizontalGradient(listOf(Color.Cyan, Color(0xff0051ff)), endX = 96f))
    }
}
