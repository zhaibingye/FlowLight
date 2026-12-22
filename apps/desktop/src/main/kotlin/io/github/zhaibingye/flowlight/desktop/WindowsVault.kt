package io.github.zhaibingye.flowlight.desktop

import io.github.zhaibingye.flowlight.transport.Device
import io.github.zhaibingye.flowlight.transport.Trust
import io.github.zhaibingye.flowlight.core.DevicePreferences
import org.bouncycastle.asn1.x500.X500Name
import org.bouncycastle.cert.jcajce.JcaX509CertificateConverter
import org.bouncycastle.cert.jcajce.JcaX509v3CertificateBuilder
import org.bouncycastle.operator.jcajce.JcaContentSignerBuilder
import java.io.*
import java.math.BigInteger
import java.nio.file.*
import java.security.*
import java.security.cert.CertificateFactory
import java.security.spec.PKCS8EncodedKeySpec
import java.util.Date

internal fun createIdentity(): KeyStore.PrivateKeyEntry {
    val keys = KeyPairGenerator.getInstance("EC").apply { initialize(256) }.generateKeyPair()
    val subject = X500Name("CN=FlowLight")
    val now = System.currentTimeMillis()
    val cert = JcaX509v3CertificateBuilder(subject, BigInteger(128, SecureRandom()).setBit(0),
        Date(now - 86_400_000L), Date(now + 315_360_000_000L), subject, keys.public)
        .build(JcaContentSignerBuilder("SHA256withECDSA").build(keys.private))
    return KeyStore.PrivateKeyEntry(keys.private, arrayOf(JcaX509CertificateConverter().getCertificate(cert)))
}

/** Never infer trust from a device name, address or an unreadable profile. */
internal class WindowsVault(root: Path) : Trust {
    private val file = PortableFile(root, "security", "identity.dpapi", 16 * 1024 * 1024)
    private val devices = linkedMapOf<String, Device>()
    val identity: KeyStore.PrivateKeyEntry

    init {
        val encrypted = file.contents()
        if (encrypted != null) {
            val plain = WinNative.protect(encrypted, false)
            try {
                identity = DataInputStream(plain.inputStream()).use { input ->
                    val format = input.readInt()
                    require(format in 1..2)
                    fun readPart() = ByteArray(input.readUnsignedShort()).also { input.readFully(it) }
                    val key = readPart()
                    val privateKey = try {
                        KeyFactory.getInstance("EC").generatePrivate(PKCS8EncodedKeySpec(key))
                    } finally { key.fill(0) }
                    val cert = CertificateFactory.getInstance("X.509").generateCertificate(
                        readPart().inputStream())
                    repeat(input.readUnsignedShort()) {
                        val device = Device(input.readUTF(), input.readUTF(), input.readUTF(), input.readUTF(),
                            DevicePreferences.decode(if (format == 2) input.readUTF() else null))
                        require(devices.put(device.fingerprint, device) == null)
                    }
                    require(input.read() == -1)
                    KeyStore.PrivateKeyEntry(privateKey, arrayOf(cert))
                }
            } finally { plain.fill(0) }
        } else {
            identity = createIdentity()
            persist(devices)
        }
    }

    private fun persist(updated: Map<String, Device>) {
        val storage = ByteArrayOutputStream()
        DataOutputStream(storage).use { out ->
            val custom = updated.values.any { it.preferences != DevicePreferences() }
            out.writeInt(if (custom) 2 else 1)
            for (part in listOf(identity.privateKey.encoded, identity.certificate.encoded)) {
                out.writeShort(part.size)
                out.write(part)
                part.fill(0)
            }
            require(updated.size <= 65535)
            out.writeShort(updated.size)
            updated.values.forEach {
                out.writeUTF(it.fingerprint)
                out.writeUTF(it.name)
                out.writeUTF(it.id)
                out.writeUTF(it.address)
                if (custom) out.writeUTF(it.preferences.encode())
            }
        }
        val raw = storage.toByteArray()
        val sealed = try { WinNative.protect(raw, true) } finally { raw.fill(0) }
        try {
            file.replace(sealed)
        } catch (error: IOException) {
            if (error is PortableDataError) throw error
            throw PortableDataError("无法保存本地身份和设备记录。请检查程序目录的写入权限和可用空间。", error)
        }
    }

    @Synchronized fun checkCurrent() {
        try {
            file.checkCurrent()
        } catch (error: IOException) {
            if (error is PortableDataError) throw error
            throw PortableDataError("无法核对本地身份。请检查 data/security 并重新打开流光。", error)
        }
    }

    @Synchronized override fun list() = devices.values.toList()
    @Synchronized override fun save(device: Device) {
        persist(devices + (device.fingerprint to device))
        devices[device.fingerprint] = device
    }
    @Synchronized override fun remove(key: String) {
        persist(devices - key)
        devices.remove(key)
    }
}
