package io.github.zhaibingye.flowlight.transport

import io.github.zhaibingye.flowlight.core.validDeviceName
import io.github.zhaibingye.flowlight.core.DevicePreferences
import java.io.IOException

/** Keyed by an authenticated SPKI digest. Names and addresses are only hints for the UI. */
class Device(val fingerprint: String, val name: String, val id: String = "", val address: String = "",
             val preferences: DevicePreferences = DevicePreferences()) {
    init {
        require(fingerprint.matches(Regex("[0-9a-f]{64}")) && validDeviceName(name))
        require(id.isEmpty() || id.matches(Regex("[0-9a-f]{32}")))
    }
    internal fun key() = ByteArray(32) { fingerprint.substring(it * 2, it * 2 + 2).toInt(16).toByte() }
}

interface Trust {
    fun list(): List<Device>
    fun save(device: Device)
    fun remove(key: String)
    fun setPreferences(key: String, value: DevicePreferences) {
        val device = list().single { it.fingerprint == key }
        save(Device(key, device.name, device.id, device.address, value))
    }
    fun find(endpoint: Endpoint): Device? {
        val devices = list()
        return if (endpoint.id.isNotEmpty()) devices.singleOrNull { it.id == endpoint.id }
        else devices.singleOrNull { it.address == endpoint.address }
    }
}

class IdentityChanged : IOException()
class SessionGone : IOException()
class UnsupportedCodec : IOException()

class ClientOptions(
    val name: String = "Android", val trust: Trust? = null, val target: Endpoint? = null,
    val remember: () -> Boolean = { false }, val reconnect: Boolean = false,
    val alternatives: List<Endpoint> = emptyList(),
)

class ServerOptions(
    val name: () -> String = { "FlowLight" }, val id: String = discoveryId(), val trust: Trust? = null,
    val hevc: (VideoSpec) -> Boolean = { false },
)
