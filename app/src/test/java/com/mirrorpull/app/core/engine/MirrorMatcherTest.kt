package com.mirrorpull.app.core.engine

import com.mirrorpull.app.core.model.DownloadStatus
import com.mirrorpull.app.core.model.DownloadTaskSnapshot
import com.mirrorpull.app.core.model.FileCategory
import com.mirrorpull.app.core.model.HashAlgorithm
import com.mirrorpull.app.core.model.MatchConfidence
import com.mirrorpull.app.core.model.MirrorSource
import com.mirrorpull.app.core.model.VerificationStatus
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import java.util.Base64
import kotlin.random.Random

class MirrorMatcherTest {

    private fun startRangeServer(bytes: ByteArray, fileName: String, sendDigest: Boolean = false, blockHead: Boolean = false): MockWebServer {
        val server = MockWebServer()
        val shaBytes = java.security.MessageDigest.getInstance("SHA-256").digest(bytes)
        val b64Sha = Base64.getEncoder().encodeToString(shaBytes)
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                if (request.method == "HEAD") {
                    if (blockHead) return MockResponse().setResponseCode(405)
                    return MockResponse()
                        .setResponseCode(200)
                        .addHeader("Content-Length", bytes.size)
                        .addHeader("Accept-Ranges", "bytes")
                        .addHeader("Content-Type", "application/octet-stream")
                        .addHeader("Content-Disposition", """attachment; filename="$fileName"""")
                        .apply { if (sendDigest) addHeader("Repr-Digest", "sha-256=:$b64Sha:") }
                }
                val range = request.getHeader("Range")
                if (range != null && range.startsWith("bytes=")) {
                    val (sStr, eStr) = range.removePrefix("bytes=").split("-")
                    val start = sStr.toInt()
                    val end = eStr.toInt().coerceAtMost(bytes.lastIndex)
                    val slice = bytes.copyOfRange(start, end + 1)
                    return MockResponse()
                        .setResponseCode(206)
                        .addHeader("Content-Range", "bytes $start-$end/${bytes.size}")
                        .addHeader("Accept-Ranges", "bytes")
                        .addHeader("Content-Length", slice.size)
                        .addHeader("Content-Type", "application/octet-stream")
                        .addHeader("Content-Disposition", """attachment; filename="$fileName"""")
                        .setBody(Buffer().write(slice))
                }
                return MockResponse().setResponseCode(200).setBody(Buffer().write(bytes))
            }
        }
        server.start()
        return server
    }

    @Test
    fun `matches identical mirrors via byte-probe fingerprint even if renamed`() = runTest {
        val data = Random(42).nextBytes(256 * 1024)
        val serverA = startRangeServer(data, "ubuntu.iso", blockHead = true)
        val serverB = startRangeServer(data, "ubuntu (1).iso")
        try {
            val matcher = MirrorMatcher(OkHttpClient())
            val probeA = matcher.probeUrl(serverA.url("/file").toString(), sampleBytes = 16 * 1024)
            val probeB = matcher.probeUrl(serverB.url("/mirror").toString(), sampleBytes = 16 * 1024)

            val taskA = DownloadTaskSnapshot(
                id = 1L,
                fileName = probeA.fileName,
                normalizedFileName = probeA.normalizedFileName,
                savePath = "/tmp/ubuntu.iso",
                category = FileCategory.ARCHIVE,
                mimeType = probeA.mimeType,
                totalBytes = probeA.totalBytes,
                downloadedBytes = 0L,
                speedBytesPerSec = 0L,
                etaSeconds = null,
                status = DownloadStatus.DOWNLOADING,
                mirrors = listOf(MirrorSource(id = 1L, taskId = 1L, url = probeA.finalUrl, host = probeA.host, fingerprint = probeA.fingerprint)),
                chunks = emptyList(),
                expectedChecksumAlgo = null,
                expectedChecksumHex = null,
                computedChecksumHex = null,
                verificationStatus = VerificationStatus.NONE,
                fingerprint = probeA.fingerprint
            )

            val match = matcher.compare(probeB, taskA)
            assertEquals(MatchConfidence.EXACT_FINGERPRINT, match.confidence)
            assertTrue(match.isSafeToAutoMerge)
        } finally {
            serverA.shutdown()
            serverB.shutdown()
        }
    }

    @Test
    fun `rejects mirror with same filename and size but different bytes`() = runTest {
        val dataA = Random(1).nextBytes(128 * 1024)
        val dataB = dataA.copyOf().also { it[50] = (it[50] + 1).toByte() } // tampered byte in start probe
        val serverA = startRangeServer(dataA, "release.zip")
        val serverB = startRangeServer(dataB, "release.zip")
        try {
            val matcher = MirrorMatcher(OkHttpClient())
            val probeA = matcher.probeUrl(serverA.url("/release.zip").toString(), sampleBytes = 16 * 1024)
            val probeB = matcher.probeUrl(serverB.url("/release.zip").toString(), sampleBytes = 16 * 1024)

            val taskA = DownloadTaskSnapshot(
                id = 1L,
                fileName = probeA.fileName,
                normalizedFileName = probeA.normalizedFileName,
                savePath = "/tmp/release.zip",
                category = FileCategory.ARCHIVE,
                mimeType = probeA.mimeType,
                totalBytes = probeA.totalBytes,
                downloadedBytes = 0L,
                speedBytesPerSec = 0L,
                etaSeconds = null,
                status = DownloadStatus.DOWNLOADING,
                mirrors = listOf(MirrorSource(id = 1L, taskId = 1L, url = probeA.finalUrl, host = probeA.host, fingerprint = probeA.fingerprint)),
                chunks = emptyList(),
                expectedChecksumAlgo = null,
                expectedChecksumHex = null,
                computedChecksumHex = null,
                verificationStatus = VerificationStatus.NONE,
                fingerprint = probeA.fingerprint
            )

            val match = matcher.compare(probeB, taskA)
            assertEquals(MatchConfidence.NO_MATCH, match.confidence)
            assertFalse(match.isSafeToAutoMerge)
        } finally {
            serverA.shutdown()
            serverB.shutdown()
        }
    }

    @Test
    fun `verifies exact digest header match`() = runTest {
        val data = Random(9).nextBytes(64 * 1024)
        val expectedSha = ChecksumVerifier.hashBytes(data, HashAlgorithm.SHA256)
        val server = startRangeServer(data, "app.apk", sendDigest = true)
        try {
            val matcher = MirrorMatcher(OkHttpClient())
            val probe = matcher.probeUrl(server.url("/app.apk").toString(), sampleBytes = 16 * 1024)
            val task = DownloadTaskSnapshot(
                id = 2L,
                fileName = "app.apk",
                normalizedFileName = "app.apk",
                savePath = "/tmp/app.apk",
                category = FileCategory.APP,
                mimeType = "application/octet-stream",
                totalBytes = data.size.toLong(),
                downloadedBytes = 0L,
                speedBytesPerSec = 0L,
                etaSeconds = null,
                status = DownloadStatus.PAUSED,
                mirrors = emptyList(),
                chunks = emptyList(),
                expectedChecksumAlgo = HashAlgorithm.SHA256,
                expectedChecksumHex = expectedSha,
                computedChecksumHex = null,
                verificationStatus = VerificationStatus.NONE,
                fingerprint = null
            )
            val match = matcher.compare(probe, task)
            assertEquals(MatchConfidence.EXACT_DIGEST, match.confidence)
        } finally {
            server.shutdown()
        }
    }
}
