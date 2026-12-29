package com.mirrorpull.app.core.engine

import com.mirrorpull.app.core.model.FileCategory
import com.mirrorpull.app.core.model.HashAlgorithm
import kotlinx.coroutines.test.runTest
import okhttp3.OkHttpClient
import okhttp3.mockwebserver.Dispatcher
import okhttp3.mockwebserver.MockResponse
import okhttp3.mockwebserver.MockWebServer
import okhttp3.mockwebserver.RecordedRequest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class LinkGrabberTest {

    @Test
    fun `extractDownloadLinksFromHtml discovers relative video archive and inline links`() {
        val html = """
            <html>
              <head>
                <meta property="og:video" content="https://cdn.example.org/preview/trailer.mp4" />
              </head>
              <body>
                <a href="/files/ubuntu-24.04.iso">Ubuntu ISO</a>
                <a href="downloads/app-v2.apk">APK</a>
                <a href="https://example.org/page.html">Ignore HTML</a>
                <a href="javascript:void(0)">Ignore JS</a>
                <a href="/images/favicon.ico">Ignore icon</a>
                <video><source src="media/demo.webm" type="video/webm"></video>
                <script>var dl = "https:\/\/mirror.example.org\/assets\/bundle.zip?sig=abc";</script>
              </body>
            </html>
        """.trimIndent()

        val found = LinkGrabber.extractDownloadLinksFromHtml(html, "https://example.org/index.html")
        val urls = found.map { it.url }.toSet()

        assertTrue(urls.contains("https://example.org/files/ubuntu-24.04.iso"))
        assertTrue(urls.contains("https://example.org/downloads/app-v2.apk"))
        assertTrue(urls.contains("https://cdn.example.org/preview/trailer.mp4"))
        assertTrue(urls.contains("https://example.org/media/demo.webm"))
        assertTrue(urls.contains("https://mirror.example.org/assets/bundle.zip?sig=abc"))
        assertFalse(urls.any { it.contains("page.html") })
        assertFalse(urls.any { it.contains("favicon") })
    }

    @Test
    fun `parseGitHubReleaseAssets extracts assets with size and SHA-256 digest`() {
        val sha = "a".repeat(64)
        val json = """
            {
              "tag_name": "v1.0.0",
              "assets": [
                {
                  "name": "MirrorPull-v1.0.0.apk",
                  "size": 18500000,
                  "content_type": "application/vnd.android.package-archive",
                  "digest": "sha256:$sha",
                  "browser_download_url": "https://github.com/o/r/releases/download/v1.0.0/MirrorPull-v1.0.0.apk"
                }
              ]
            }
        """.trimIndent()

        val assets = LinkGrabber.parseGitHubReleaseAssets(json, "https://github.com/o/r/releases/tag/v1.0.0")
        assertEquals(1, assets.size)
        val a = assets.first()
        assertEquals("MirrorPull-v1.0.0.apk", a.fileName)
        assertEquals(18500000L, a.sizeBytes)
        assertEquals(FileCategory.APP, a.category)
        assertEquals(HashAlgorithm.SHA256, a.expectedAlgo)
        assertEquals(sha, a.expectedHex)
    }

    @Test
    fun `parseArchiveOrgFiles skips metadata XML and extracts checksums`() {
        val sha1 = "b".repeat(40)
        val json = """
            {
              "files": [
                {"name": "movie.mp4", "size": "123456789", "sha1": "$sha1"},
                {"name": "item_meta.xml", "size": "1234"},
                {"name": "item_files.xml", "size": "567"}
              ]
            }
        """.trimIndent()

        val files = LinkGrabber.parseArchiveOrgFiles(json, "sample-id", "https://archive.org/details/sample-id")
        assertEquals(1, files.size)
        assertEquals("https://archive.org/download/sample-id/movie.mp4", files.first().url)
        assertEquals(123456789L, files.first().sizeBytes)
        assertEquals(HashAlgorithm.SHA1, files.first().expectedAlgo)
        assertEquals(sha1, files.first().expectedHex)
    }

    @Test
    fun `hoster URL rewrites work for GitHub blob HuggingFace Dropbox and Google Drive`() = runTest {
        val grabber = LinkGrabber(OkHttpClient())

        val gh = grabber.grabSingleUrl("https://github.com/foo/bar/blob/main/data/model.bin", probeSizes = false)
        assertEquals("https://raw.githubusercontent.com/foo/bar/main/data/model.bin", gh.files.first().url)

        val hf = grabber.grabSingleUrl("https://huggingface.co/org/repo/blob/main/weights.gguf", probeSizes = false)
        assertEquals("https://huggingface.co/org/repo/resolve/main/weights.gguf", hf.files.first().url)

        val db = grabber.grabSingleUrl("https://www.dropbox.com/s/abc123/report.pdf?dl=0", probeSizes = false)
        assertTrue(db.files.first().url.contains("dl=1"))

        val gd = grabber.grabSingleUrl("https://drive.google.com/file/d/1AbCdEfGhIjKlMnOpQrStUv/view", probeSizes = false)
        assertTrue(gd.files.first().url.contains("id=1AbCdEfGhIjKlMnOpQrStUv"))
    }

    @Test
    fun `crawls HTML index page via MockWebServer and probes discovered file size`() = runTest {
        val server = MockWebServer()
        server.dispatcher = object : Dispatcher() {
            override fun dispatch(request: RecordedRequest): MockResponse = when (request.path) {
                "/index" -> MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "text/html; charset=utf-8")
                    .setBody("""<html><body><a href="/files/sample.zip">Sample ZIP</a></body></html>""")
                "/files/sample.zip" -> MockResponse()
                    .setResponseCode(200)
                    .addHeader("Content-Type", "application/zip")
                    .addHeader("Content-Length", "4096")
                else -> MockResponse().setResponseCode(404)
            }
        }
        server.start()
        try {
            val grabber = LinkGrabber(OkHttpClient())
            val res = grabber.grabSingleUrl(server.url("/index").toString(), probeSizes = true)
            assertEquals(1, res.files.size)
            assertEquals("sample.zip", res.files.first().fileName)
            assertEquals(4096L, res.files.first().sizeBytes)
            assertEquals(FileCategory.ARCHIVE, res.files.first().category)
        } finally {
            server.shutdown()
        }
    }

    @Test
    fun `flags CAPTCHA gated page for browser handoff without bypassing`() = runTest {
        val server = MockWebServer()
        server.enqueue(
            MockResponse()
                .setResponseCode(200)
                .addHeader("Content-Type", "text/html")
                .setBody("""<html><body><div class="g-recaptcha">verify</div></body></html>""")
        )
        server.start()
        try {
            val grabber = LinkGrabber(OkHttpClient())
            val res = grabber.grabSingleUrl(server.url("/protected").toString(), probeSizes = false)
            assertTrue(res.files.isEmpty())
            assertTrue(res.requiresBrowser)
        } finally {
            server.shutdown()
        }
    }
}
