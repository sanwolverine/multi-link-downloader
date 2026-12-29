package com.mirrorpull.app.core.engine

import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class UrlBatchExpanderTest {

    @Test
    fun `expands zero-padded numeric range`() {
        val urls = UrlBatchExpander.expandPattern("https://example.com/archive.part[01-04].rar")
        assertEquals(
            listOf(
                "https://example.com/archive.part01.rar",
                "https://example.com/archive.part02.rar",
                "https://example.com/archive.part03.rar",
                "https://example.com/archive.part04.rar"
            ),
            urls
        )
    }

    @Test
    fun `expands numeric range with step`() {
        val urls = UrlBatchExpander.expandPattern("https://example.com/file_[1-9:2].zip")
        assertEquals(
            listOf(
                "https://example.com/file_1.zip",
                "https://example.com/file_3.zip",
                "https://example.com/file_5.zip",
                "https://example.com/file_7.zip",
                "https://example.com/file_9.zip"
            ),
            urls
        )
    }

    @Test
    fun `caps runaway expansion and extracts URLs from noisy text`() {
        val capped = UrlBatchExpander.expandPattern("https://example.com/item[1-500].bin")
        assertEquals(50, capped.size)

        val extracted = UrlBatchExpander.expandInput(
            """
            Download from https://a.example/file.zip,
            mirror: https://b.example/file.zip
            duplicate: https://a.example/file.zip
            not a url here
            """.trimIndent()
        )
        assertEquals(listOf("https://a.example/file.zip", "https://b.example/file.zip"), extracted)
        assertTrue(UrlBatchExpander.containsHttpUrl("check https://example.com"))
        assertFalse(UrlBatchExpander.containsHttpUrl("plain text only"))
    }
}
