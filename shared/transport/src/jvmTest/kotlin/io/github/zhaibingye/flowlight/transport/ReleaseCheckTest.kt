package io.github.zhaibingye.flowlight.transport

import io.github.zhaibingye.flowlight.core.ReleaseStatus
import java.io.IOException
import kotlin.test.*

class ReleaseCheckTest {
    private fun status(tag: String, current: String = "0.5.0-alpha.3") =
        ReleaseCheck.check(current) {
            200 to """{"tag_name":"$tag","draft":false,"prerelease":false,"html_url":"https://example.invalid/"}"""
        }.status

    @Test fun compareVersionPartsAndStableAgainstPreview() {
        assertEquals(ReleaseStatus.AVAILABLE, status("v0.5.0"))
        assertEquals(ReleaseStatus.AVAILABLE, status("0.10.0", "0.9.9"))
        assertEquals(ReleaseStatus.CURRENT, status("v0.4.9"))
        assertEquals(ReleaseStatus.CURRENT, status("v1.0.1", "1.0.1"))
        assertEquals(ReleaseStatus.INVALID, status("other"))
        assertEquals(ReleaseStatus.INVALID, status("1.2.3-beta"))
    }

    @Test fun malformedReleaseFlagsCannotAnnounceAnUpdate() {
        for (value in listOf("\"false\"", "0", "null", "true")) {
            val result = ReleaseCheck.check("1.0.0-alpha.1") {
                200 to """{"tag_name":"v1.0.0","draft":false,"prerelease":$value}"""
            }
            assertEquals(ReleaseStatus.INVALID, result.status)
        }
        assertEquals(ReleaseStatus.AVAILABLE, status("v1.0.0", "1.0.0-alpha.1-test"))
    }

    @Test fun noReleaseMustBeDistinguishableFromMissingRepoOrNetwork() {
        val requests = mutableListOf<String>()
        val result = ReleaseCheck.check("1.0.0") {
            requests += it
            if (it.endsWith("/latest")) 404 to "" else 200 to "[]"
        }
        val base = "https://api.github.com/repos/zhaibingye/FlowLight/releases"
        assertEquals(listOf("$base/latest", "$base?per_page=1"), requests)
        assertEquals(ReleaseStatus.NONE, result.status)
        assertEquals(ReleaseStatus.UNAVAILABLE, ReleaseCheck.check("1.0.0") { 404 to "" }.status)
        assertEquals(ReleaseStatus.OFFLINE, ReleaseCheck.check("1.0.0") { throw IOException() }.status)
        assertEquals(ReleaseStatus.LIMITED, ReleaseCheck.check("1.0.0") { 429 to "" }.status)
        assertEquals(ReleaseStatus.UNAVAILABLE, ReleaseCheck.check("1.0.0") { 302 to "" }.status)
        assertEquals(ReleaseStatus.INVALID, ReleaseCheck.check("1.0.0") { 200 to "{}" }.status)
    }
}
