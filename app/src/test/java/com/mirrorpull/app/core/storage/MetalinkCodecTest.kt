package com.mirrorpull.app.core.storage

import com.mirrorpull.app.core.model.DownloadStatus
import com.mirrorpull.app.core.model.DownloadTaskSnapshot
import com.mirrorpull.app.core.model.FileCategory
import com.mirrorpull.app.core.model.HashAlgorithm
import com.mirrorpull.app.core.model.MirrorSource
import com.mirrorpull.app.core.model.VerificationStatus
import org.junit.Assert.assertEquals
import org.junit.Test

class MetalinkCodecTest {

    @Test
    fun `round trips Metalink v4 XML with multiple mirrors and SHA-256 hash`() {
        val hash = "a1b2c3".repeat(10) + "a1b2"
        val task = DownloadTaskSnapshot(
            id = 10L,
            fileName = "ubuntu-24.04.iso",
            normalizedFileName = "ubuntu-24.04.iso",
            savePath = "/downloads/ubuntu-24.04.iso",
            category = FileCategory.ARCHIVE,
            mimeType = "application/x-iso9660-image",
            totalBytes = 4_000_000_000L,
            downloadedBytes = 0L,
            speedBytesPerSec = 0L,
            etaSeconds = null,
            status = DownloadStatus.QUEUED,
            mirrors = listOf(
                MirrorSource(id = 1, taskId = 10, url = "https://mirror1.example/ubuntu-24.04.iso", host = "mirror1.example"),
                MirrorSource(id = 2, taskId = 10, url = "https://mirror2.example/ubuntu-24.04.iso?token=1&b=2", host = "mirror2.example")
            ),
            chunks = emptyList(),
            expectedChecksumAlgo = HashAlgorithm.SHA256,
            expectedChecksumHex = hash,
            computedChecksumHex = null,
            verificationStatus = VerificationStatus.NONE,
            fingerprint = null
        )

        val xml = MetalinkCodec.export(task)
        val parsed = MetalinkCodec.import(xml)
        assertEquals(1, parsed.size)
        assertEquals("ubuntu-24.04.iso", parsed[0].fileName)
        assertEquals(4_000_000_000L, parsed[0].sizeBytes)
        assertEquals(HashAlgorithm.SHA256, parsed[0].hashAlgorithm)
        assertEquals(hash, parsed[0].hashHex)
        assertEquals(2, parsed[0].urls.size)
        assertEquals("https://mirror2.example/ubuntu-24.04.iso?token=1&b=2", parsed[0].urls[1])
    }
}
