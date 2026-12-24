package suwayomi.tachidesk.manga.impl

import org.junit.jupiter.api.Assertions.assertFalse
import org.junit.jupiter.api.Assertions.assertTrue
import org.junit.jupiter.api.Test

class SourceHealthTest {
    @Test
    fun `only real server errors count as down`() {
        assertFalse(SourceHealth.isDownResponse(200, null))
        assertFalse(SourceHealth.isDownResponse(403, "cloudflare"))
        assertFalse(SourceHealth.isDownResponse(503, "cloudflare"))
        assertTrue(SourceHealth.isDownResponse(503, "nginx"))
        assertTrue(SourceHealth.isDownResponse(522, "cloudflare"))
    }
}
