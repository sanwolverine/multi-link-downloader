package com.mirrorpull.app.core.engine

import com.mirrorpull.app.core.model.HashAlgorithm
import com.mirrorpull.app.core.model.VerificationStatus
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNotNull
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class ChecksumVerifierTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `verifyFile matches SHA-256 and detects mismatch`() = runTest {
        val payload = "MirrorPull multi-mirror checksum test payload 123456".toByteArray()
        val file = tempFolder.newFile("sample.bin").apply { writeBytes(payload) }
        val expectedSha = ChecksumVerifier.hashBytes(payload, HashAlgorithm.SHA256)

        val ok = ChecksumVerifier.verifyFile(file, HashAlgorithm.SHA256, expectedSha)
        assertEquals(VerificationStatus.VERIFIED, ok.status)
        assertEquals(expectedSha, ok.computedHex)

        val bad = ChecksumVerifier.verifyFile(file, HashAlgorithm.SHA256, "0".repeat(64))
        assertEquals(VerificationStatus.MISMATCH, bad.status)
    }

    @Test
    fun `supports SHA-1, MD5, and CRC32`() = runTest {
        val payload = "hello world".toByteArray()
        val file = tempFolder.newFile("hello.txt").apply { writeBytes(payload) }

        assertEquals("2aae6c35c94fcfb415dbe95f408b9ce91ee846ed", ChecksumVerifier.computeFileHash(file, HashAlgorithm.SHA1))
        assertEquals("5eb63bbbe01eeed093cb22bb8f5acdc3", ChecksumVerifier.computeFileHash(file, HashAlgorithm.MD5))
        assertEquals("0d4a1185", ChecksumVerifier.computeFileHash(file, HashAlgorithm.CRC32))
    }

    @Test
    fun `verifyStream validates exported InputStream content`() = runTest {
        val payload = "Streamed content from public Downloads/MirrorPull".toByteArray()
        val expectedSha = ChecksumVerifier.hashBytes(payload, HashAlgorithm.SHA256)
        val ok = ChecksumVerifier.verifyStream(payload.inputStream(), payload.size.toLong(), HashAlgorithm.SHA256, expectedSha)
        assertEquals(VerificationStatus.VERIFIED, ok.status)
        assertEquals(expectedSha, ok.computedHex)

        val bad = ChecksumVerifier.verifyStream(payload.inputStream(), payload.size.toLong(), HashAlgorithm.SHA256, "f".repeat(64))
        assertEquals(VerificationStatus.MISMATCH, bad.status)
    }

    @Test
    fun `parseSidecarContent handles GNU and BSD formats`() {
        val gnuHash = "a".repeat(64)
        val gnu = """
            # generated checksums
            ${"b".repeat(64)}  other.iso
            $gnuHash *ubuntu-24.04.iso
        """.trimIndent()
        val parsedGnu = ChecksumVerifier.parseSidecarContent(gnu, "ubuntu-24.04.iso")
        assertNotNull(parsedGnu)
        assertEquals(HashAlgorithm.SHA256, parsedGnu!!.algorithm)
        assertEquals(gnuHash, parsedGnu.hex)

        val bsdHash = "c".repeat(32)
        val bsd = "MD5 (release.zip) = $bsdHash"
        val parsedBsd = ChecksumVerifier.parseSidecarContent(bsd, "release.zip")
        assertNotNull(parsedBsd)
        assertEquals(HashAlgorithm.MD5, parsedBsd!!.algorithm)
        assertEquals(bsdHash, parsedBsd.hex)
    }
}
