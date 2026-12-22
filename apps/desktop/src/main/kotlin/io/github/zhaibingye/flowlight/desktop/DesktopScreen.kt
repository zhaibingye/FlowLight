package io.github.zhaibingye.flowlight.desktop

import androidx.compose.foundation.*
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.input.InputTransformation
import androidx.compose.foundation.text.input.TextFieldLineLimits
import androidx.compose.foundation.text.input.TextFieldState
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.input.key.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.*
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import io.github.zhaibingye.flowlight.sender.ui.*
import io.github.zhaibingye.flowlight.core.RELEASES_URL
import io.github.zhaibingye.flowlight.transport.ReleaseCheck
import java.awt.image.BufferedImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext


@Composable private fun Text(value: String, color: Color = palette.text, size: Int = 15, strong: Boolean = false, lines: Int = 3) {
    BasicText(value, style = TextStyle(color = color, fontSize = size.sp, lineHeight = (size+6).sp,
        fontWeight = if (strong) FontWeight.Bold else FontWeight.Normal),
        maxLines = lines, overflow = TextOverflow.Ellipsis)
}

@Composable private fun Button(label: String, modifier: Modifier = Modifier, selected: Boolean = false, action: () -> Unit) {
    Box(modifier.heightIn(min = 42.dp).clip(RoundedCornerShape(11.dp))
        .background(if (selected) Color(0xff3855f5) else palette.control)
        .clickable(role = Role.Button, onClick = action).padding(horizontal = 12.dp, vertical = 10.dp),
        contentAlignment = Alignment.Center) {
        Text(label, if (selected) Color.White else palette.accent, strong = true)
    }
}

@Composable internal fun DesktopScreen(model: DesktopModel) {
    FlowTheme(model.preferences.appearance) {
        SenderScreen(model.preferences, !model.windows, model.casting(), source = { Sources(model) },
            controls = { Controls(model) }, form = model.form, onChange = { model.persist(it) })
    }
}

@Composable private fun Sources(model: DesktopModel) {
    val selected = model.source
    var choosing by remember { mutableStateOf(false) }
    Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
        Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("投屏来源", size = 21, strong = true)
            Spacer(Modifier.weight(1f))
            if (!model.active) KeySettings(model)
        }
        if (!model.active) {
            Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                for (windows in listOf(false, true)) {
                    val current = windows == model.windows
                    Button((if (current) "✓  " else "") + (if (windows) "单个窗口" else "整个屏幕"),
                        Modifier.weight(1f), current) {
                        model.refreshSources(windows)
                        choosing = true
                    }
                }
            }
        }
        val card = Modifier.fillMaxWidth().clip(RoundedCornerShape(15.dp))
            .background(Brush.linearGradient(palette.gradient))
        Column(card.clickable(enabled = !model.active, role = Role.Button) {
            model.refreshSources(model.windows)
            choosing = !choosing
        }.padding(18.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(selected?.name ?: "选择要投屏的窗口", size = 18, strong = true, lines = 2)
            Text(listOfNotNull(selected?.let { "${it.width} × ${it.height}" },
                if (model.active) "当前来源" else "更换来源  ∨").joinToString("   ·   "), palette.accent, 14)
        }
        if (choosing && !model.active) {
            Column(Modifier.heightIn(max = 205.dp).verticalScroll(rememberScrollState())
                .fillMaxWidth().background(palette.card, RoundedCornerShape(12.dp)).padding(6.dp)) {
                if (model.sources.isEmpty()) Text("暂无可共享的窗口，请先恢复目标窗口。", palette.muted)
                model.sources.forEach { item ->
                    Box(Modifier.fillMaxWidth().clickable { model.source = item; choosing = false }.padding(9.dp)) {
                        Text((if (selected == item) "✓  " else "") + item.name, if (selected == item) palette.accent else palette.text)
                    }
                }
                Box(Modifier.clickable { model.refreshSources(model.windows) }.padding(9.dp)) { Text("刷新来源", palette.accent) }
            }
        }
        if (selected != null && !model.active) key(selected) { Preview(selected) }
        if (model.active && model.keys.enabled) {
            Text("全局快捷键  ·  Ctrl + Alt", palette.muted, 14)
            val names = listOf("冻结", "隐藏", "声音", "停止")
            Text(model.keys.keys.mapIndexedNotNull { i, c ->
                if (c == '-') null else "${names[i]}  $c"
            }.joinToString("     "), palette.muted, 14)
        }
        if (model.shortcutNote.isNotEmpty() && model.active) Text(model.shortcutNote, palette.warning)
        if (model.warning.isNotEmpty()) Text(model.warning, palette.warning)
    }
}

@Composable private fun Preview(source: Source) {
    var state by remember { mutableStateOf(0) }
    var frame by remember { mutableStateOf<ImageBitmap?>(null) }
    if (state == 1) LaunchedEffect(source) {
        frame = withContext(Dispatchers.IO) {
            runCatching { WinNative.preview(source.handle, source.pid, source.tid)?.toImage() }.getOrNull()
        }
        state = if (frame == null) 3 else 2
    }
    frame?.let { Image(it, "所选来源的本地预览", Modifier.fillMaxWidth().aspectRatio(16f/9f)) }
    Box(Modifier.clickable(enabled = state != 1) {
        frame = null
        state = if (state == 2) 0 else 1
    }.padding(vertical = 4.dp)) {
        Text(listOf("查看本地预览", "正在采集预览…", "关闭预览", "预览失败，点击重试")[state],
            if (state == 3) palette.warning else palette.accent, 14)
    }
}

private fun ByteArray.toImage(): ImageBitmap {
    val image = BufferedImage(480, 270, BufferedImage.TYPE_INT_RGB)
    fun component(n: Int) = ((n + 128) shr 8).coerceIn(0, 255)
    for (y in 0 until 270) for (x in 0 until 480) {
        val l = 298 * ((this[y*480+x].toInt() and 255) - 16)
        val index = 480*270 + (y/2)*480 + (x and -2)
        val u = (this[index].toInt() and 255) - 128
        val v = (this[index+1].toInt() and 255) - 128
        image.setRGB(x, y, (component(l+409*v) shl 16) or (component(l-100*u-208*v) shl 8) or component(l+516*u))
    }
    return image.toComposeImageBitmap()
}

@Composable private fun KeySettings(model: DesktopModel) {
    var open by remember { mutableStateOf(false) }
    Box(Modifier.clickable { open = true }.padding(5.dp)) { Text("设置", palette.accent) }
    if (!open) return
    val keys = remember { model.keys.keys.map { TextFieldState(it.toString()) } }
    var enabled by remember { mutableStateOf(model.keys.enabled) }
    var stats by remember { mutableStateOf(model.preferences.stats) }
    var reconnect by remember { mutableStateOf(model.preferences.reconnect) }
    var encoding by remember { mutableStateOf(model.preferences.encoding) }
    var appearance by remember { mutableStateOf(model.preferences.appearance) }
    val version = System.getProperty("flowlight.version", "开发版")
    val releases = remember { ReleaseActions(version, { ReleaseCheck.check(version) }) {
        runCatching { java.awt.Desktop.getDesktop().browse(java.net.URI(RELEASES_URL)) }.isSuccess
    } }
    androidx.compose.ui.window.DialogWindow(onCloseRequest = { open = false }, title = "流光设置",
        onPreviewKeyEvent = { event ->
            if (event.type == KeyEventType.KeyUp && event.key == Key.Escape) {
                open = false
                true
            } else false
        },
        state = androidx.compose.ui.window.rememberDialogState(width = 460.dp, height = 665.dp)) {
        FlowTheme(appearance) {
            Column(Modifier.fillMaxSize().background(palette.background).verticalScroll(rememberScrollState())
                .padding(22.dp), verticalArrangement = Arrangement.spacedBy(14.dp)) {
                ThemePicker(appearance) { appearance = it }
                EncodingPicker(encoding) { encoding = it }
                Text("自动优先 H.264。选择 H.265 时，若任一端不支持硬件编解码，将回退到 H.264。", palette.muted, 14)
                Button(if (reconnect) "✓  断线后自动重连" else "自动重连已关闭") { reconnect = !reconnect }
                Button(if (stats) "✓  性能统计已开启" else "性能统计已关闭") { stats = !stats }
                Button(if (enabled) "✓  投屏时启用快捷键" else "全局快捷键已关闭") { enabled = !enabled }
                Text("Ctrl + Alt 加下列字母，用 - 禁用单项。", palette.muted)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    listOf("冻结", "隐藏", "声音", "停止").forEachIndexed { index, action ->
                        Column(Modifier.weight(1f)) {
                            Text(action, palette.muted)
                            BasicTextField(keys[index],
                                Modifier.fillMaxWidth().background(palette.control, RoundedCornerShape(8.dp)).padding(12.dp),
                                inputTransformation = InputTransformation {
                                    val c = asCharSequence().lastOrNull()?.uppercaseChar() ?: '-'
                                    if (c == '-' || c in 'A'..'Z') replace(0, length, c.toString())
                                    else revertAllChanges()
                                },
                                textStyle = TextStyle(color = palette.text, fontSize = 20.sp),
                                cursorBrush = SolidColor(palette.accent), lineLimits = TextFieldLineLimits.SingleLine)
                        }
                    }
                }
                val value = runCatching { Hotkeys(keys.joinToString("") { it.text }, enabled) }.getOrNull()
                if (value == null) Text("快捷键不能重复。", palette.warning)
                else Button("保存", Modifier.fillMaxWidth(), true) {
                    if (model.persist(model.preferences.copy(reconnect = reconnect, stats = stats,
                            encoding = encoding, appearance = appearance), value)) open = false
                }
                if (model.warning.isNotEmpty()) Text(model.warning, palette.warning)
                Spacer(Modifier.fillMaxWidth().height(1.dp).background(palette.line))
                UpdatePanel(releases)
            }
        }
    }
}

@Composable private fun Controls(model: DesktopModel) {
    val status = model.progress
    val cast = model.session ?: return
    Column(Modifier.fillMaxWidth().padding(bottom = 16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        if (status.controls) {
            Row(horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                if (status.mode != Mode.HIDDEN) Button(if (status.mode == Mode.FROZEN) "恢复画面" else "冻结",
                    Modifier.weight(1f)) { cast.toggle(Mode.FROZEN) }
                Button(if (status.mode == Mode.HIDDEN) "恢复画面" else "隐藏",
                    Modifier.weight(1f)) { cast.toggle(Mode.HIDDEN) }
            }
        } else if (status.canMute || model.windows) Text("接收端未启用冻结和隐藏。", palette.muted, 14)
        if (status.canMute) Button(if (status.muted) "开启系统声音" else "关闭系统声音",
            Modifier.fillMaxWidth()) { cast.mute() }
    }
}
