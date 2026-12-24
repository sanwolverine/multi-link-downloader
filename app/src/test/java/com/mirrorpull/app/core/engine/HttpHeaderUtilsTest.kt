package com.mirrorpull.app.core.engine

import com.mirrorpull.app.core.model.FileCategory
import com.mirrorpull.app.core.model.HashAlgorithm
import okhttp3.Headers
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64

class HttpHeaderUtilsTest {

    @Test
    fun `extractFileName prefers RFC 5987 Content-Disposition`() {
        val name = HttpHeaderUtils.extractFileName(
            contentDisposition = """attachment; filename="fallback.zip"; filename*=UTF-8''Ubuntu%2024.04%20Desktop.iso""",
            url = "https://mirror.example/dl?id=123"
        )
        assertEquals("Ubuntu 24.04 Desktop.iso", name)
    }

    @Test
    fun `extractFileName falls back to URL path`() {
        val name = HttpHeaderUtils.extractFileName(
            contentDisposition = null,
            url = "https://cdn.example.org/files/archive%20v2.tar.gz?token=xyz"
        )
        assertEquals("archive v2.tar.gz", name)
    }

    @Test
    fun `normalizeFileName strips copy suffix and whitespace`() {
        assertEquals(
            HttpHeaderUtils.normalizeFileName("Game Installer.zip"),
            HttpHeaderUtils.normalizeFileName("game_installer (1).zip")
        )
        assertEquals(
            HttpHeaderUtils.normalizeFileName("My  Movie.mkv"),
            HttpHeaderUtils.normalizeFileName("my_movie - copy.mkv")
        )
    }

    @Test
    fun `parseBestDigest parses RFC 9530 Repr-Digest`() {
        val rawBytes = ByteArray(32) { it.toByte() }
        val b64 = Base64.getEncoder().encodeToString(rawBytes)
        val headers = Headers.Builder()
            .add("Repr-Digest", "sha-256=:$b64:")
            .build()
        val parsed = HttpHeaderUtils.parseBestDigest(headers)
        assertNotNull(parsed)
        assertEquals(HashAlgorithm.SHA256, parsed!!.algorithm)
        assertEquals(rawBytes.joinToString("") { "%02x".format(it) }, parsed.hex)
    }

    @Test
    fun `parseBestDigest parses legacy Digest header`() {
        val rawBytes = ByteArray(20) { (it + 5).toByte() }
        val b64 = Base64.getEncoder().encodeToString(rawBytes)
        val headers = Headers.Builder()
            .add("Digest", "SHA-1=$b64")
            .build()
        val parsed = HttpHeaderUtils.parseBestDigest(headers)
        assertNotNull(parsed)
        assertEquals(HashAlgorithm.SHA1, parsed!!.algorithm)
    }

    @Test
    fun `parseContentRangeTotal extracts full byte length`() {
        assertEquals(1048576L, HttpHeaderUtils.parseContentRangeTotal("bytes 0-0/1048576"))
        assertEquals(500L, HttpHeaderUtils.parseContentRangeTotal("bytes 100-199/500"))
    }

    @Test
    fun `categorize and mime compatibility`() {
        assertEquals(FileCategory.ARCHIVE, HttpHeaderUtils.categorize("ubuntu.iso", "application/octet-stream"))
        assertEquals(FileCategory.APP, HttpHeaderUtils.categorize("mirrorpull.apk", null))
        assertTrue(HttpHeaderUtils.areMimeTypesCompatible("application/octet-stream", "application/zip"))
        assertFalse(HttpHeaderUtils.areMimeTypesCompatible("text/html", "application/zip"))
    }
}
