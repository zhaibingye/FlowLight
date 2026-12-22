package io.github.zhaibingye.flowlight.desktop

import io.github.zhaibingye.flowlight.core.Appearance
import io.github.zhaibingye.flowlight.core.Encoding
import io.github.zhaibingye.flowlight.core.SenderPreferences
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.nio.ByteBuffer
import java.nio.channels.FileChannel
import java.nio.file.*
import java.nio.file.LinkOption.NOFOLLOW_LINKS
import java.nio.file.StandardOpenOption.*
import java.nio.file.attribute.BasicFileAttributes
import java.util.Properties

internal class PortableDataError(val hint: String, cause: Exception? = null) : IOException(hint, cause)

internal fun Throwable.portableHint(fallback: String) = (this as? PortableDataError)?.hint ?: fallback

/** The snapshot holds only properties or DPAPI ciphertext, never a decoded identity. */
internal class PortableFile(root: Path, folder: String, name: String, private val limit: Int) {
    private val data = root.resolve("data")
    private val directory = data.resolve(folder)
    private val file = directory.resolve(name)
    private val lock = directory.resolve("$name.lock")
    private var snapshot: ByteArray? = null

    init {
        Files.createDirectories(root)
        for (dir in listOf(data, directory)) {
            try { Files.createDirectory(dir) } catch (_: FileAlreadyExistsException) { /* checked below */ }
            verifyDirectory(dir)
        }
        snapshot = read()
    }

    private fun verifyDirectory(dir: Path) {
        val attrs = Files.readAttributes(dir, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        if (!attrs.isDirectory || attrs.isOther || dir.toRealPath() != dir.parent.toRealPath().resolve(dir.fileName)) {
            throw PortableDataError("数据目录被重定向。请使用便携包内的本地 data 目录。")
        }
    }

    private fun verifyPath() {
        verifyDirectory(data)
        verifyDirectory(directory)
    }

    private fun read(): ByteArray? {
        val attrs = try {
            Files.readAttributes(file, BasicFileAttributes::class.java, NOFOLLOW_LINKS)
        } catch (_: NoSuchFileException) { return null }
        if (!attrs.isRegularFile || attrs.isOther) throw IOException("Expected a local file")
        return Files.newInputStream(file, NOFOLLOW_LINKS).use {
            val bytes = it.readNBytes(limit + 1)
            if (bytes.size !in 1..limit) throw IOException("Invalid data size")
            bytes
        }
    }

    fun contents() = snapshot

    fun checkCurrent() {
        verifyPath()
        if (!snapshot.contentEquals(read())) {
            throw PortableDataError("本地数据已被其他窗口或程序修改。请重新打开流光后再试。")
        }
    }

    fun replace(bytes: ByteArray) {
        if (bytes.size !in 1..limit) throw PortableDataError("数据超出大小限制，未保存。")
        verifyPath()
        // CREATE_NEW serializes Windows processes. DELETE_ON_CLOSE also releases the lock on process exit.
        val handle = try {
            Files.newByteChannel(lock, CREATE_NEW, WRITE, DELETE_ON_CLOSE)
        } catch (error: FileAlreadyExistsException) {
            throw PortableDataError("其他窗口正在保存数据，请稍后重试。", error)
        }
        handle.use {
            checkCurrent()
            val temp = Files.createTempFile(directory, "flowlight-", ".tmp")
            try {
                FileChannel.open(temp, WRITE, NOFOLLOW_LINKS).use { channel ->
                    val buffer = ByteBuffer.wrap(bytes)
                    while (buffer.hasRemaining()) channel.write(buffer)
                    channel.force(true)
                }
                Files.move(temp, file, StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
                snapshot = bytes
            } finally { Files.deleteIfExists(temp) }
        }
    }
}

internal class PortableSettings(root: Path) {
    private val file = PortableFile(root, "config", "settings.properties", 64 * 1024)
    private var values = Properties().apply {
        try {
            file.contents()?.inputStream()?.use { load(it) }
        } catch (error: IllegalArgumentException) {
            throw IOException("Invalid properties", error)
        }
    }
    var warning = ""
        private set

    // An absent legacy key uses its original default. Invalid opt-ins stay off.
    private fun flag(key: String, default: Boolean): Boolean {
        val raw = values.getProperty(key) ?: return default
        return raw.toBooleanStrictOrNull() ?: run {
            warning = "部分设置无效，相关功能已关闭。请检查设置并保存。"
            false
        }
    }

    var preferences = SenderPreferences.from(values.getProperty("quality"), flag("audio", true))
        .copy(encoding = Encoding.entries.firstOrNull { it.name == values.getProperty("encoding") } ?: Encoding.AUTO,
            reconnect = flag("reconnect", true), stats = flag("stats", false),
            appearance = Appearance.from(values.getProperty("appearance")))
        private set

    private var shortcuts = try {
        Hotkeys(values.getProperty("keys", "FBMQ"), flag("enabled", true))
    } catch (_: IllegalArgumentException) {
        warning = "快捷键设置无效，已停用快捷键。请检查设置并保存。"
        Hotkeys(enabled = false)
    }

    fun hotkeys() = shortcuts

    @Synchronized fun write(value: SenderPreferences, keys: Hotkeys) {
        val next = Properties().apply {
            putAll(this@PortableSettings.values)
            setProperty("quality", value.quality.name)
            setProperty("audio", value.audio.toString())
            setProperty("appearance", value.appearance.name)
            setProperty("encoding", value.encoding.name)
            setProperty("reconnect", value.reconnect.toString())
            setProperty("stats", value.stats.toString())
            setProperty("keys", keys.keys)
            setProperty("enabled", keys.enabled.toString())
        }
        val output = ByteArrayOutputStream()
        next.store(output, null)
        file.replace(output.toByteArray())
        values = next
        preferences = value
        shortcuts = keys
        warning = ""
    }
}
