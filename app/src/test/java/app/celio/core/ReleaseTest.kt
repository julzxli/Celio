package app.celio.core

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

class ReleaseTest {
    @Test fun `compara por numeros`() {
        assertTrue(Release.isNewer("1.10.0", "1.9.9"))
        assertTrue(Release.isNewer("1.0.1", "1.0"))
        assertFalse(Release.isNewer("1.0", "1.0.0"))
        assertFalse(Release.isNewer("0.9.0", "1.0.0"))
        assertFalse(Release.isNewer("nightly", "1.0.0"))
    }

    private fun json(name: String, digest: String) = """
        {"tag_name":"v1.2.0","body":null,"assets":[{"name":"notas.txt"},
        {"name":"$name","digest":$digest,"size":42,"browser_download_url":"https://x/a.apk"}]}"""

    @Test fun `lee la version publicada`() {
        val release = Release.parse(json("a.apk", "\"sha256:ABCD\""))!!
        assertEquals(listOf("1.2.0", "", "https://x/a.apk", 42L, "abcd"), listOf(release.version, release.notes, release.url, release.size, release.sha256))
    }

    @Test fun `ignora publicaciones sin apk o sin huella`() {
        assertNull(Release.parse(json("a.zip", "\"sha256:ab\"")))
        assertNull(Release.parse(json("a.apk", "null")))
    }
}
