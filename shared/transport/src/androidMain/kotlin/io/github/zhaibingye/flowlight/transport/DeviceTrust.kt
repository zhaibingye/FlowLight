package io.github.zhaibingye.flowlight.transport

import android.content.Context
import io.github.zhaibingye.flowlight.core.DevicePreferences

/** Only public fingerprints and display metadata. App backups are disabled in both manifests. */
class DeviceTrust(context: Context) : Trust {
    private val storage = context.getSharedPreferences("trusted-v1", Context.MODE_PRIVATE)
    override fun list() = storage.all.mapNotNull { (key, value) ->
        runCatching {
            val fields = (value as String).split('\n')
            Device(key, fields[0], fields[1], fields[2], DevicePreferences.decode(fields.getOrNull(3)))
        }.getOrNull()
    }

    @Synchronized
    override fun save(device: Device) {
        val editor = storage.edit()
        if (device.id.isNotEmpty()) list().filter { it.id == device.id }.forEach { editor.remove(it.fingerprint) }
        val fields = listOf(device.name, device.id, device.address, device.preferences.encode())
        check(editor.putString(device.fingerprint, fields.joinToString("\n")).commit())
    }

    override fun remove(key: String) { storage.edit().remove(key).apply() }
}
