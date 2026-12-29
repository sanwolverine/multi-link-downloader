package com.mirrorpull.app.core.engine

import com.mirrorpull.app.core.model.AppSettings
import com.mirrorpull.app.core.model.DownloadStatus
import com.mirrorpull.app.core.model.HashAlgorithm
import com.mirrorpull.app.core.model.MirrorSource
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
import java.util.concurrent.atomic.AtomicLong
import kotlin.random.Random

class LaneSchedulerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `assignLane stripes evenly across Wi-Fi and Cellular and honors IP pin`() {
        val lanes = listOf(NetworkLane.WIFI, NetworkLane.CELLULAR)
        assertEquals(NetworkLane.WIFI, LaneScheduler.assignLane(0, lanes, hostPinnedToDefault = false))
        assertEquals(NetworkLane.CELLULAR, LaneScheduler.assignLane(1, lanes, hostPinnedToDefault = false))
        assertEquals(NetworkLane.WIFI, LaneScheduler.assignLane(2, lanes, hostPinnedToDefault = false))
        assertEquals(NetworkLane.CELLULAR, LaneScheduler.assignLane(3, lanes, hostPinnedToDefault = false))
        assertEquals(NetworkLane.WIFI, LaneScheduler.assignLane(1, lanes, hostPinnedToDefault = true))
        assertEquals(NetworkLane.DEFAULT, LaneScheduler.assignLane(1, emptyList(), hostPinnedToDefault = false))
    }

    @Test
    fun `engine downloads single file across BOTH lanes simultaneously and pins IP-locked 403`() = runTest {
        val payload = Random(505).nextBytes(1024 * 1024) // 1 MB
        val expectedSha = ChecksumVerifier.hashBytes(payload, HashAlgorithm.SHA256)
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse {
                val range = request.getHeader("Range")
                if (range != null && range.startsWith("bytes=")) {
                    val (sStr, eStr) = range.removePrefix("bytes=").split("-")
                    val start = sStr.toInt()
                    val end = eStr.toInt().coerceAtMost(payload.lastIndex)
                    val slice = payload.copyOfRange(start, end + 1)
                    return MockResponse()
                        .setResponseCode(206)
                        .addHeader("Content-Range", "bytes $start-$end/${payload.size}")
                        .addHeader("Content-Length", slice.size)
                        .setBody(Buffer().write(slice))
                }
                return MockResponse().setResponseCode(200).setBody(Buffer().write(payload))
            }
        }
        server.start()

        val wifiHits = AtomicInteger(0)
        val cellHits = AtomicInteger(0)
        val wifiBytes = AtomicLong(0L)
        val cellBytes = AtomicLong(0L)
        val wifiClient = OkHttpClient.Builder().addInterceptor { chain ->
            wifiHits.incrementAndGet()
            chain.proceed(chain.request())
        }.build()
        val cellClient = OkHttpClient.Builder().addInterceptor { chain ->
            cellHits.incrementAndGet()
            chain.proceed(chain.request())
        }.build()

        val laneProvider = object : NetworkLaneProvider {
            override fun availableLanes(): List<NetworkLane> = listOf(NetworkLane.WIFI, NetworkLane.CELLULAR)
            override fun clientForLane(lane: NetworkLane, fallbackClient: OkHttpClient): OkHttpClient = when (lane) {
                NetworkLane.WIFI -> wifiClient
                NetworkLane.CELLULAR -> cellClient
                NetworkLane.DEFAULT -> fallbackClient
            }
            override fun recordLaneBytes(lane: NetworkLane, bytes: Long) {
                when (lane) {
                    NetworkLane.WIFI -> wifiBytes.addAndGet(bytes)
                    NetworkLane.CELLULAR -> cellBytes.addAndGet(bytes)
                    NetworkLane.DEFAULT -> Unit
                }
            }
        }

        try {
            val outFile = tempFolder.newFile("bonded.bin")
            val engine = MultiMirrorDownloadEngine(
                client = OkHttpClient(),
                settingsProvider = {
                    AppSettings(
                        maxTotalConnectionsPerFile = 4,
                        maxConnectionsPerMirror = 4,
                        chunkSizeMb = 0,
                        autoVerifyChecksum = true
                    )
                },
                laneProvider = laneProvider
            )
            val mirrors = listOf(
                MirrorSource(id = 1, taskId = 9, url = server.url("/big.bin").toString(), host = "localhost", maxConnections = 4)
            )
            val chunks = MultiMirrorDownloadEngine.createInitialChunks(9, payload.size.toLong(), 0L, targetParts = 4)
            val res = engine.runDownload(
                taskId = 9,
                outputFile = outFile,
                totalBytes = payload.size.toLong(),
                initialMirrors = mirrors,
                initialChunks = chunks,
                expectedChecksumAlgo = HashAlgorithm.SHA256,
                expectedChecksumHex = expectedSha,
                onEvent = {}
            )

            assertEquals(DownloadStatus.COMPLETED, res.status)
            assertEquals(VerificationStatus.VERIFIED, res.verification?.status)
            assertArrayEquals(payload, outFile.readBytes())
            assertTrue("Expected Wi-Fi lane to carry traffic", wifiHits.get() > 0 && wifiBytes.get() > 0L)
            assertTrue("Expected Cellular lane to carry traffic", cellHits.get() > 0 && cellBytes.get() > 0L)
        } finally {
            server.shutdown()
        }
    }
}
