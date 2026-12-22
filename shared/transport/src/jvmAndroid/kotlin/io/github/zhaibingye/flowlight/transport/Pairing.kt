package io.github.zhaibingye.flowlight.transport

import org.bouncycastle.crypto.agreement.jpake.*
import java.io.*
import java.math.BigInteger
import java.net.Socket
import java.security.*
import java.security.cert.CertificateException
import java.security.cert.X509Certificate
import javax.net.ssl.*

internal val random = SecureRandom()
internal const val MAGIC = 0x464c5021
internal fun secret(size: Int) = ByteArray(size).also(random::nextBytes)
internal fun ByteArray.hex() = joinToString("") { (it.toInt() and 255).toString(16).padStart(2, '0') }

internal fun fingerprint(cert: X509Certificate): ByteArray =
    MessageDigest.getInstance("SHA-256").digest(cert.publicKey.encoded)

/** J-PAKE exchanges only public payloads. A transaction binds both TLS identities and roles. */
internal fun pair(
    socket: Socket, identity: KeyStore.PrivateKeyEntry, sender: Boolean, transaction: ByteArray, pin: CharArray,
): SecurePeer {
    val input = DataInputStream(socket.getInputStream())
    val output = DataOutputStream(BufferedOutputStream(socket.getOutputStream()))
    val own = fingerprint(identity.certificate as X509Certificate)
    val other = ByteArray(32)
    output.write(own)
    output.flush()
    input.readFully(other)
    require(!own.contentEquals(other))
    val context = "FLP1-S1/${transaction.hex()}/" +
        if (sender) "${own.hex()}/${other.hex()}" else "${other.hex()}/${own.hex()}"
    val us = if (sender) "$context/send" else "$context/receive"
    val them = if (sender) "$context/receive" else "$context/send"
    val participant = JPAKEParticipant(us, pin)
    pin.fill('\u0000')

    fun write(vararg values: BigInteger) {
        values.forEach {
            val bytes = it.toByteArray()
            output.writeShort(bytes.size)
            output.write(bytes)
        }
        output.flush()
    }
    fun read(): BigInteger {
        val length = input.readUnsignedShort()
        require(length in 1..385)
        val bytes = ByteArray(length).also(input::readFully)
        return BigInteger(bytes).also { require(it.toByteArray().contentEquals(bytes)) }
    }
    fun proof() = arrayOf(read(), read())

    val first = participant.createRound1PayloadToSend()
    write(first.gx1, first.gx2, *first.knowledgeProofForX1, *first.knowledgeProofForX2)
    participant.validateRound1PayloadReceived(JPAKERound1Payload(them, read(), read(), proof(), proof()))
    val second = participant.createRound2PayloadToSend()
    write(second.a, *second.knowledgeProofForX2s)
    participant.validateRound2PayloadReceived(JPAKERound2Payload(them, read(), proof()))
    val material = participant.calculateKeyingMaterial()
    val confirmation = participant.createRound3PayloadToSend(material)
    write(confirmation.macTag)
    participant.validateRound3PayloadReceived(JPAKERound3Payload(them, read()), material)
    return SecurePeer(identity, other)
}

internal class SecurePeer(identity: KeyStore.PrivateKeyEntry, private val peer: ByteArray) {
    val peerId get() = peer.hex()
    fun fresh(identity: KeyStore.PrivateKeyEntry) = SecurePeer(identity, peer)
    private fun verify(leaf: X509Certificate?) {
        if (leaf == null || !MessageDigest.isEqual(fingerprint(leaf), peer)) {
            throw CertificateException("Unexpected device identity")
        }
        leaf.checkValidity()
    }

    private val context = SSLContext.getInstance("TLS").apply {
        val keys = object : X509ExtendedKeyManager() {
            override fun chooseClientAlias(types: Array<out String>?, issuers: Array<out Principal>?, socket: Socket?) = "local"
            override fun chooseServerAlias(type: String?, issuers: Array<out Principal>?, socket: Socket?) =
                if (type == "EC") "local" else null
            override fun getClientAliases(type: String?, issuers: Array<out Principal>?) = arrayOf("local")
            override fun getServerAliases(type: String?, issuers: Array<out Principal>?) = arrayOf("local")
            override fun getCertificateChain(alias: String?) = identity.certificateChain.map { it as X509Certificate }.toTypedArray()
            override fun getPrivateKey(alias: String?) = identity.privateKey
        }
        val trust = object : X509TrustManager {
            override fun getAcceptedIssuers(): Array<X509Certificate> = emptyArray()
            override fun checkClientTrusted(chain: Array<out X509Certificate>?, auth: String?) = verify(chain?.firstOrNull())
            override fun checkServerTrusted(chain: Array<out X509Certificate>?, auth: String?) = verify(chain?.firstOrNull())
        }
        init(arrayOf(keys), arrayOf(trust), random)
    }

    fun connect(raw: Socket, sender: Boolean): SSLSocket {
        val ssl = context.socketFactory.createSocket(raw, raw.inetAddress.hostAddress, raw.port, true) as SSLSocket
        ssl.useClientMode = sender
        if (!sender) ssl.needClientAuth = true
        ssl.enabledProtocols = ssl.supportedProtocols.filter { it == "TLSv1.3" || it == "TLSv1.2" }.toTypedArray()
        ssl.enabledCipherSuites = ssl.supportedCipherSuites.filter {
            it.startsWith("TLS_AES_") || it.startsWith("TLS_CHACHA20_") ||
                it.startsWith("TLS_ECDHE_ECDSA_WITH_AES_128_GCM_") ||
                it.startsWith("TLS_ECDHE_ECDSA_WITH_AES_256_GCM_") ||
                it.startsWith("TLS_ECDHE_ECDSA_WITH_CHACHA20_POLY1305_")
        }.toTypedArray()
        ssl.soTimeout = 6000
        ssl.startHandshake()
        verify(ssl.session.peerCertificates.firstOrNull() as? X509Certificate)
        return ssl
    }
}
