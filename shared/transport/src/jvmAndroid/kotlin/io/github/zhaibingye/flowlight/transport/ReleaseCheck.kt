package io.github.zhaibingye.flowlight.transport

import com.google.gson.JsonParser
import io.github.zhaibingye.flowlight.core.ReleaseResult
import io.github.zhaibingye.flowlight.core.ReleaseStatus
import java.io.ByteArrayOutputStream
import java.io.IOException
import java.net.URI
import javax.net.ssl.HttpsURLConnection

/** Invoked by the settings button only. No pairing, discovery or network callbacks call this. */
object ReleaseCheck {
    private const val BASE = "https://api.github.com/repos/zhaibingye/FlowLight/releases"
    private const val MAX_BYTES = 256 * 1024
    private val version = Regex("""[vV]?(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)\.(0|[1-9][0-9]*)""")
    private fun parts(text: String): List<Int> = requireNotNull(version.matchEntire(text))
        .groupValues.drop(1).map { it.toInt() }

    fun check(installed: String): ReleaseResult = check(installed, ::get)

    internal fun check(installed: String, fetch: (String) -> Pair<Int, String>): ReleaseResult {
        fun error(code: Int) = ReleaseResult(if (code == 403 || code == 429) ReleaseStatus.LIMITED
            else ReleaseStatus.UNAVAILABLE)
        return try {
            val (code, content) = fetch("$BASE/latest")
            if (code == 404) {
                // A missing or inaccessible repository also returns 404.
                val (listCode, list) = fetch("$BASE?per_page=1")
                if (listCode != 200) return error(listCode)
                check(JsonParser.parseString(list).isJsonArray)
                return ReleaseResult(ReleaseStatus.NONE)
            }
            if (code != 200) return error(code)
            val release = JsonParser.parseString(content).asJsonObject
            require(!release.bool("draft") && !release.bool("prerelease"))
            val tag = release.str("tag_name")
            val latest = parts(tag)
            val local = parts(installed.substringBefore('+').substringBefore('-'))
            val difference = latest.indices.firstOrNull { latest[it] != local[it] }
            val newer = if (difference == null) '-' in installed.substringBefore('+')
                else latest[difference] > local[difference]
            ReleaseResult(if (newer) ReleaseStatus.AVAILABLE else ReleaseStatus.CURRENT, tag)
        } catch (_: IOException) {
            ReleaseResult(ReleaseStatus.OFFLINE)
        } catch (_: Exception) {
            ReleaseResult(ReleaseStatus.INVALID)
        }
    }

    private fun get(address: String): Pair<Int, String> {
        val connection = URI(address).toURL().openConnection() as HttpsURLConnection
        try {
            connection.instanceFollowRedirects = false
            connection.useCaches = false
            connection.connectTimeout = 4500
            connection.readTimeout = 5000
            connection.setRequestProperty("Accept", "application/vnd.github+json")
            connection.setRequestProperty("User-Agent", "FlowLight")
            val status = connection.responseCode
            if (status != 200) return status to ""
            val bytes = ByteArrayOutputStream()
            val buffer = ByteArray(4096)
            connection.inputStream.use { input ->
                while (true) {
                    val count = input.read(buffer)
                    if (count < 0) break
                    require(bytes.size() + count <= MAX_BYTES)
                    bytes.write(buffer, 0, count)
                }
            }
            return status to bytes.toString("UTF-8")
        } finally {
            connection.disconnect()
        }
    }
}
