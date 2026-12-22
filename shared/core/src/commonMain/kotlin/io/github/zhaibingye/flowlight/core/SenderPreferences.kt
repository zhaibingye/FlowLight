package io.github.zhaibingye.flowlight.core

enum class Encoding(val label: String) { AUTO("自动"), AVC("H.264"), HEVC("H.265") }

enum class Appearance(val label: String) {
    SYSTEM("跟随系统"), LIGHT("浅色"), DARK("深色");
    companion object {
        fun from(key: String?) = entries.firstOrNull { it.name == key } ?: SYSTEM
    }
}

data class SenderPreferences(
    val quality: Quality = Quality.AUTO, val audio: Boolean = true,
    val encoding: Encoding = Encoding.AUTO, val reconnect: Boolean = true, val stats: Boolean = false,
    val appearance: Appearance = Appearance.SYSTEM,
) {
    companion object {
        fun from(qualityKey: String?, audio: Boolean) =
            SenderPreferences(Quality.entries.firstOrNull { it.name == qualityKey } ?: Quality.AUTO, audio)
    }
}

/** Null inherits the global value at the time of connection. No session measurements are saved. */
data class DevicePreferences(
    val quality: Quality? = null, val audio: Boolean? = null, val encoding: Encoding? = null,
    val reconnect: Boolean? = null, val stats: Boolean? = null,
) {
    fun resolve(global: SenderPreferences) = global.copy(
        quality = quality ?: global.quality, audio = audio ?: global.audio,
        encoding = encoding ?: global.encoding, reconnect = reconnect ?: global.reconnect,
        stats = stats ?: global.stats,
    )

    fun encode() = listOf(quality?.name, audio, encoding?.name, reconnect, stats)
        .joinToString("|") { it?.toString().orEmpty() }

    companion object {
        fun decode(value: String?): DevicePreferences {
            val fields = value?.split('|')?.takeIf { it.size == 5 } ?: return DevicePreferences()
            return DevicePreferences(
                Quality.entries.firstOrNull { it.name == fields[0] }, fields[1].toBooleanStrictOrNull(),
                Encoding.entries.firstOrNull { it.name == fields[2] }, fields[3].toBooleanStrictOrNull(),
                fields[4].toBooleanStrictOrNull(),
            )
        }
    }
}
