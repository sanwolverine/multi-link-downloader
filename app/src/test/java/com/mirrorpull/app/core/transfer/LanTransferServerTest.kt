package com.mirrorpull.app.core.transfer

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.MultipartBody
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import java.io.ByteArrayInputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import kotlin.random.Random

class LanTransferServerTest {

    @get:Rule
    val tempFolder = TemporaryFolder()

    @Test
    fun `serves download byte-for-byte and receives multipart upload cleanly`() {
        val downloadPayload = Random(101).nextBytes(150_000)
        val uploadPayload = Random(202).nextBytes(220_000)
        val uploadedName = AtomicReference<String?>(null)
        val uploadedBytes = AtomicReference<ByteArray?>(null)
        val latch = CountDownLatch(1)

        val server = LanTransferServer(
            sharedFilesProvider = {
                listOf(
                    SharedFileItem(
                        id = "42",
                        fileName = "mirror-sample.bin",
                        sizeBytes = downloadPayload.size.toLong(),
                        mimeType = "application/octet-stream",
                        openStream = { ByteArrayInputStream(downloadPayload) }
                    )
                )
            },
            uploadTempDir = tempFolder.newFolder("uploads"),
            onFileUploaded = { name, file, _ ->
                uploadedName.set(name)
                uploadedBytes.set(file.readBytes())
                file.delete()
                latch.countDown()
            }
        )

        server.start(preferredPort = 0)
        val baseUrl = "http://127.0.0.1:${server.port}"
        val client = OkHttpClient()

        try {
            // 1. Index HTML page lists shared file & upload form
            val indexHtml = client.newCall(Request.Builder().url("$baseUrl/").get().build())
                .execute().use { resp ->
                    assertEquals(200, resp.code)
                    resp.body!!.string()
                }
            assertTrue(indexHtml.contains("mirror-sample.bin"))
            assertTrue(indexHtml.contains("/upload"))

            // 2. Download matches byte-for-byte
            val gotBytes = client.newCall(Request.Builder().url("$baseUrl/download/42").get().build())
                .execute().use { resp ->
                    assertEquals(200, resp.code)
                    resp.body!!.bytes()
                }
            assertArrayEquals(downloadPayload, gotBytes)

            // 3. Multipart upload matches byte-for-byte
            val body = MultipartBody.Builder()
                .setType(MultipartBody.FORM)
                .addFormDataPart(
                    "file",
                    "from-pc.bin",
                    uploadPayload.toRequestBody("application/octet-stream".toMediaType())
                )
                .build()
            client.newCall(Request.Builder().url("$baseUrl/upload").post(body).build())
                .execute().use { resp ->
                    assertEquals(200, resp.code)
                }

            assertTrue("Expected upload callback", latch.await(5, TimeUnit.SECONDS))
            assertEquals("from-pc.bin", uploadedName.get())
            assertArrayEquals(uploadPayload, uploadedBytes.get())
        } finally {
            server.stop()
        }
    }
}
