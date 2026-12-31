package com.mirrorpull.app.core.engine

import com.mirrorpull.app.core.model.AppSettings
import com.mirrorpull.app.core.model.ChunkState
import com.mirrorpull.app.core.model.ChunkStatus
import com.mirrorpull.app.core.model.DownloadStatus
import com.mirrorpull.app.core.model.HashAlgorithm
import com.mirrorpull.app.core.model.MirrorSource
import com.mirrorpull.app.core.model.MirrorStatus
import com.mirrorpull.app.core.model.VerificationStatus
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import okio.Buffer
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.util.concurrent.atomic.AtomicInteger
import kotlin.experimental.xor
import kotlin.random.Random

class MultiMirrorDownloadEngineTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    private fun createRangeServer(
        bytes: ByteArray,
        hitCounter: AtomicInteger? = null,
        forceCode: Int? = null
    ): MockWebServer {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                hitCounter?.incrementAndGet()
                if (forceCode != null) {
                    return MockResponse().setResponseCode(forceCode)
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
                        .setBody(Buffer().write(slice))
                }
                return MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Length", bytes.size)
                    .setBody(Buffer().write(bytes))
            }
        }
        server.start()
        return server
    }

    @Test
    fun `downloads file across 3 mirrors simultaneously with verified SHA-256`() = runTest {
        val payload = Random(2026).nextBytes(512 * 1024) // 512 KB -> 8 chunks of 64 KB
        val expectedSha = ChecksumVerifier.hashBytes(payload, HashAlgorithm.SHA256)
        val hits1 = AtomicInteger(0)
        val hits2 = AtomicInteger(0)
        val hits3 = AtomicInteger(0)
        val s1 = createRangeServer(payload, hits1)
        val s2 = createRangeServer(payload, hits2)
        val s3 = createRangeServer(payload, hits3)

        try {
            val outFile = tempFolder.newFile("fused.bin")
            val engine = MultiMirrorDownloadEngine(
                client = OkHttpClient(),
                settingsProvider = {
                    AppSettings(
                        maxTotalConnectionsPerFile = 6,
                        maxConnectionsPerMirror = 2,
                        chunkSizeMb = 1,
                        autoVerifyChecksum = true,
                        boundaryOverlapCheckEnabled = true
                    )
                }
            )
            val mirrors = listOf(
                MirrorSource(id = 1, taskId = 1, url = s1.url("/f").toString(), host = "m1", maxConnections = 2),
                MirrorSource(id = 2, taskId = 1, url = s2.url("/f").toString(), host = "m2", maxConnections = 2),
                MirrorSource(id = 3, taskId = 1, url = s3.url("/f").toString(), host = "m3", maxConnections = 2)
            )
            val chunks = MultiMirrorDownloadEngine.createInitialChunks(1L, payload.size.toLong(), 64 * 1024L)
            val result = engine.runDownload(
                taskId = 1L,
                outputFile = outFile,
                totalBytes = payload.size.toLong(),
                initialMirrors = mirrors,
                initialChunks = chunks,
                expectedChecksumAlgo = HashAlgorithm.SHA256,
                expectedChecksumHex = expectedSha,
                onEvent = {}
            )

            assertEquals(DownloadStatus.COMPLETED, result.status)
            assertEquals(VerificationStatus.VERIFIED, result.verification?.status)
            assertEquals(expectedSha, result.verification?.computedHex)
            assertArrayEquals(payload, outFile.readBytes())
            assertTrue("Expected multiple mirrors to participate", (hits1.get() + hits2.get() + hits3.get()) >= 3)
        } finally {
            s1.shutdown()
            s2.shutdown()
            s3.shutdown()
        }
    }

    @Test
    fun `quarantines poisoned mirror and finishes cleanly from healthy mirror`() = runTest {
        val goodPayload = Random(77).nextBytes(256 * 1024)
        val badPayload = goodPayload.copyOf().also {
            var base = 0
            while (base < it.size) {
                val end = minOf(base + 64, it.size)
                for (i in base until end) it[i] = (it[i] xor 0xFF.toByte())
                base += 64 * 1024
            }
        }
        val expectedSha = ChecksumVerifier.hashBytes(goodPayload, HashAlgorithm.SHA256)
        val goodServer = createRangeServer(goodPayload)
        val goodServer2 = createRangeServer(goodPayload)
        val badServer = createRangeServer(badPayload)

        try {
            val outFile = tempFolder.newFile("clean.bin")
            val engine = MultiMirrorDownloadEngine(
                client = OkHttpClient(),
                settingsProvider = {
                    AppSettings(
                        maxTotalConnectionsPerFile = 4,
                        maxConnectionsPerMirror = 1,
                        autoVerifyChecksum = true,
                        autoQuarantineBadMirror = true,
                        boundaryOverlapCheckEnabled = true
                    )
                }
            )
            val mirrors = listOf(
                MirrorSource(id = 1, taskId = 1, url = badServer.url("/f").toString(), host = "bad", maxConnections = 1),
                MirrorSource(id = 2, taskId = 1, url = goodServer.url("/f").toString(), host = "good1", maxConnections = 1),
                MirrorSource(id = 3, taskId = 1, url = goodServer2.url("/f").toString(), host = "good2", maxConnections = 1)
            )
            val chunks = MultiMirrorDownloadEngine.createInitialChunks(1L, goodPayload.size.toLong(), 64 * 1024L)
            val result = engine.runDownload(
                taskId = 1L,
                outputFile = outFile,
                totalBytes = goodPayload.size.toLong(),
                initialMirrors = mirrors,
                initialChunks = chunks,
                expectedChecksumAlgo = HashAlgorithm.SHA256,
                expectedChecksumHex = expectedSha,
                onEvent = {}
            )

            assertEquals(DownloadStatus.COMPLETED, result.status)
            assertEquals(VerificationStatus.VERIFIED, result.verification?.status)
            assertArrayEquals(goodPayload, outFile.readBytes())
            val badMirrorState = result.mirrors.first { it.id == 1L }
            assertEquals(MirrorStatus.QUARANTINED, badMirrorState.status)
        } finally {
            goodServer.shutdown()
            goodServer2.shutdown()
            badServer.shutdown()
        }
    }

    @Test
    fun `handles expired 403 mirror gracefully by completing from healthy mirror`() = runTest {
        val payload = Random(55).nextBytes(192 * 1024)
        val expiredServer = createRangeServer(payload, forceCode = 403)
        val goodServer = createRangeServer(payload)

        try {
            val outFile = tempFolder.newFile("survived.bin")
            val engine = MultiMirrorDownloadEngine(
                client = OkHttpClient(),
                settingsProvider = { AppSettings(maxTotalConnectionsPerFile = 4, maxConnectionsPerMirror = 1) }
            )
            val mirrors = listOf(
                MirrorSource(id = 1, taskId = 1, url = expiredServer.url("/f").toString(), host = "expired", maxConnections = 1),
                MirrorSource(id = 2, taskId = 1, url = goodServer.url("/f").toString(), host = "good", maxConnections = 1)
            )
            val chunks = MultiMirrorDownloadEngine.createInitialChunks(1L, payload.size.toLong(), 64 * 1024L)
            val result = engine.runDownload(
                taskId = 1L,
                outputFile = outFile,
                totalBytes = payload.size.toLong(),
                initialMirrors = mirrors,
                initialChunks = chunks,
                onEvent = {}
            )

            assertEquals(DownloadStatus.COMPLETED, result.status)
            assertArrayEquals(payload, outFile.readBytes())
            assertEquals(MirrorStatus.EXPIRED, result.mirrors.first { it.id == 1L }.status)
        } finally {
            expiredServer.shutdown()
            goodServer.shutdown()
        }
    }

    @Test
    fun `falls back cleanly when server does not support Range requests`() = runTest {
        val payload = Random(12).nextBytes(100_000)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse =
                MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Length", payload.size)
                    .setBody(Buffer().write(payload))
        }
        server.start()

        try {
            val outFile = tempFolder.newFile("norange.bin")
            val engine = MultiMirrorDownloadEngine(
                client = OkHttpClient(),
                settingsProvider = { AppSettings() }
            )
            val mirrors = listOf(
                MirrorSource(id = 1, taskId = 1, url = server.url("/f").toString(), host = "single", acceptsRanges = false)
            )
            val result = engine.runDownload(
                taskId = 1L,
                outputFile = outFile,
                totalBytes = payload.size.toLong(),
                initialMirrors = mirrors,
                initialChunks = emptyList(),
                onEvent = {}
            )

            assertEquals(DownloadStatus.COMPLETED, result.status)
            assertArrayEquals(payload, outFile.readBytes())
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `equal initial partitioning divides cleanly and batched writes preserve SHA-256`() = runTest {
        val total = 2_097_152 // 2 MB -> 8 exact equal parts of 256 KB
        val autoChunks = MultiMirrorDownloadEngine.createInitialChunks(
            taskId = 42L,
            totalBytes = total.toLong(),
            preferredChunkBytes = 0L,
            targetParts = 8
        )
        assertEquals(8, autoChunks.size)
        assertEquals(0L, autoChunks.first().startByte)
        assertEquals(total.toLong() - 1L, autoChunks.last().endByte)
        for (i in 1 until autoChunks.size) {
            assertEquals(autoChunks[i - 1].endByte + 1L, autoChunks[i].startByte)
        }

        val payload = Random(909).nextBytes(total)
        val expectedSha = ChecksumVerifier.hashBytes(payload, HashAlgorithm.SHA256)
        val s1 = createRangeServer(payload)
        val s2 = createRangeServer(payload)
        try {
            val outFile = tempFolder.newFile("batched.bin")
            val engine = MultiMirrorDownloadEngine(
                client = OkHttpClient(),
                settingsProvider = {
                    AppSettings(
                        maxTotalConnectionsPerFile = 8,
                        maxConnectionsPerMirror = 4,
                        chunkSizeMb = 0,
                        autoVerifyChecksum = true
                    )
                }
            )
            val mirrors = listOf(
                MirrorSource(id = 1, taskId = 42L, url = s1.url("/f").toString(), host = "m1", maxConnections = 4),
                MirrorSource(id = 2, taskId = 42L, url = s2.url("/f").toString(), host = "m2", maxConnections = 4)
            )
            val result = engine.runDownload(
                taskId = 42L,
                outputFile = outFile,
                totalBytes = total.toLong(),
                initialMirrors = mirrors,
                initialChunks = autoChunks,
                expectedChecksumAlgo = HashAlgorithm.SHA256,
                expectedChecksumHex = expectedSha,
                onEvent = {}
            )
            assertEquals(DownloadStatus.COMPLETED, result.status)
            assertEquals(VerificationStatus.VERIFIED, result.verification?.status)
            assertArrayEquals(payload, outFile.readBytes())
        } finally {
            s1.shutdown()
            s2.shutdown()
        }
    }

    @Test
    fun `repairs missing chunk gaps and clears speed and eta on completion`() = runTest {
        val total = 256 * 1024L
        val payload = Random(313).nextBytes(total.toInt())
        val expectedSha = ChecksumVerifier.hashBytes(payload, HashAlgorithm.SHA256)

        // Intentionally omit middle range [65536..131071] and trailing [196608..262143]
        val partialChunks = listOf(
            ChunkState(taskId = 7L, index = 0, startByte = 0L, endByte = 65_535L, downloadedBytes = 0L, status = ChunkStatus.PENDING),
            ChunkState(taskId = 7L, index = 1, startByte = 131_072L, endByte = 196_607L, downloadedBytes = 0L, status = ChunkStatus.PENDING)
        )
        val completedOnlyPartial = listOf(
            ChunkState(taskId = 7L, index = 0, startByte = 0L, endByte = 65_535L, downloadedBytes = 65_536L, status = ChunkStatus.COMPLETED),
            ChunkState(taskId = 7L, index = 1, startByte = 131_072L, endByte = 196_607L, downloadedBytes = 65_536L, status = ChunkStatus.COMPLETED)
        )
        val gaps = MultiMirrorDownloadEngine.findMissingByteRanges(completedOnlyPartial, total)
        assertEquals(listOf(65_536L..131_071L, 196_608L..262_143L), gaps)

        val server = createRangeServer(payload)
        try {
            val outFile = tempFolder.newFile("repaired.bin")
            val engine = MultiMirrorDownloadEngine(
                client = OkHttpClient(),
                settingsProvider = {
                    AppSettings(
                        maxTotalConnectionsPerFile = 4,
                        maxConnectionsPerMirror = 2,
                        autoVerifyChecksum = true
                    )
                }
            )
            val mirrors = listOf(
                MirrorSource(id = 1, taskId = 7L, url = server.url("/f").toString(), host = "m1", maxConnections = 2)
            )
            val result = engine.runDownload(
                taskId = 7L,
                outputFile = outFile,
                totalBytes = total,
                initialMirrors = mirrors,
                initialChunks = partialChunks,
                expectedChecksumAlgo = HashAlgorithm.SHA256,
                expectedChecksumHex = expectedSha,
                onEvent = {}
            )
            assertEquals(DownloadStatus.COMPLETED, result.status)
            assertEquals(total, result.downloadedBytes)
            assertEquals(0L, result.speedBytesPerSec)
            assertEquals(null, result.etaSeconds)
            assertEquals(VerificationStatus.VERIFIED, result.verification?.status)
            assertArrayEquals(payload, outFile.readBytes())
            assertTrue(MultiMirrorDownloadEngine.findMissingByteRanges(result.chunks, total).isEmpty())
            val fakeDone = ChunkState(taskId = 7L, index = 99, startByte = 0L, endByte = 99L, downloadedBytes = 50L, status = ChunkStatus.COMPLETED)
            assertEquals(false, fakeDone.isComplete)
            assertEquals(true, fakeDone.copy(downloadedBytes = 100L).isComplete)
        } finally {
            server.shutdown()
        }
    }
}
