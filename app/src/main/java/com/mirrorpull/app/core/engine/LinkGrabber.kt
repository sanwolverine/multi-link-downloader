package com.mirrorpull.app.core.engine

import com.mirrorpull.app.core.model.FileCategory
import com.mirrorpull.app.core.model.HashAlgorithm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.net.URI
import java.util.Locale

data class GrabbedFile(
    val url: String,
    val fileName: String,
    val sizeBytes: Long = -1L,
    val mimeType: String? = null,
    val category: FileCategory = FileCategory.OTHER,
    val sourcePageUrl: String = url,
    val hosterName: String = "Direct",
    val expectedAlgo: HashAlgorithm? = null,
    val expectedHex: String? = null,
    val selected: Boolean = true,
    val headers: Map<String, String> = emptyMap()
)

data class LinkGrabResult(
    val inputUrl: String,
    val files: List<GrabbedFile>,
    val requiresBrowser: Boolean = false,
    val note: String? = null
)

/**
 * JDownloader 2-style LinkGrabber (pure-JVM, zero external binaries, zero anti-bot bypassing):
 * - Automatically detects direct files vs HTML pages vs popular public file hosters
 * - Supports GitHub Releases / blob, Hugging Face, Archive.org, Pixeldrain, Dropbox,
 *   Google Drive (public), SourceForge, MediaFire (public), and generic HTML / directory indexes
 * - Cleanly reports pages gated by login, JS-only rendering, or bot checks so the user
 *   can open them directly in the built-in browser instead.
 */
class LinkGrabber(private val client: OkHttpClient) {

    suspend fun grabLinks(
        rawInput: String,
        headers: Map<String, String> = emptyMap(),
        probeSizes: Boolean = true
    ): List<LinkGrabResult> = withContext(Dispatchers.IO) {
        val urls = UrlBatchExpander.expandInput(rawInput)
        urls.map { url -> grabSingleUrl(url, headers, probeSizes) }
    }

    suspend fun grabSingleUrl(
        url: String,
        headers: Map<String, String> = emptyMap(),
        probeSizes: Boolean = true
    ): LinkGrabResult = withContext(Dispatchers.IO) {
        val trimmed = url.trim()
        if (!trimmed.startsWith("http://") && !trimmed.startsWith("https://")) {
            return@withContext LinkGrabResult(trimmed, emptyList(), note = "Not an HTTP/HTTPS URL")
        }

        // 1. Check dedicated hoster resolvers first (pure API / clean URL transforms)
        resolveGitHubBlob(trimmed, headers)?.let { return@withContext it }
        resolveHuggingFaceBlob(trimmed, headers)?.let { return@withContext it }
        resolveDropbox(trimmed, headers)?.let { return@withContext it }
        resolveGoogleDrive(trimmed, headers)?.let { return@withContext it }
        resolveSourceForge(trimmed, headers)?.let { return@withContext it }

        if (isGitHubReleaseUrl(trimmed)) {
            runCatching { resolveGitHubReleases(trimmed, headers) }.getOrNull()?.let {
                if (it.files.isNotEmpty() || it.note != null) return@withContext it
            }
        }
        if (isPixeldrainUrl(trimmed)) {
            runCatching { resolvePixeldrain(trimmed, headers) }.getOrNull()?.let {
                return@withContext it
            }
        }
        if (isArchiveOrgUrl(trimmed)) {
            runCatching { resolveArchiveOrg(trimmed, headers) }.getOrNull()?.let {
                if (it.files.isNotEmpty()) return@withContext it
            }
        }

        // 2. Fetch target URL: if it's a direct binary/download, return directly; if HTML, deep-crawl it
        val crawlResult = runCatching { fetchAndAnalyze(trimmed, headers, isMediaFire(trimmed)) }
            .getOrElse { err ->
                return@withContext LinkGrabResult(
                    inputUrl = trimmed,
                    files = emptyList(),
                    note = "Failed to fetch: ${err.message}"
                )
            }

        if (!probeSizes || crawlResult.files.isEmpty()) return@withContext crawlResult

        // 3. Quickly probe unknown sizes (cap at 12 files to stay snappy like JD2)
        val enriched = crawlResult.files.mapIndexed { idx, file ->
            if (file.sizeBytes > 0L || idx >= 12) file
            else enrichFileSize(file)
        }
        crawlResult.copy(files = enriched)
    }

    private fun resolveGitHubBlob(url: String, headers: Map<String, String>): LinkGrabResult? {
        val m = Regex("""^https?://github\.com/([^/]+)/([^/]+)/blob/([^?#]+)""").find(url) ?: return null
        val owner = m.groupValues[1]
        val repo = m.groupValues[2]
        val rest = m.groupValues[3]
        val rawUrl = "https://raw.githubusercontent.com/$owner/$repo/$rest"
        val name = HttpHeaderUtils.extractFileName(null, rawUrl)
        return LinkGrabResult(
            inputUrl = url,
            files = listOf(
                GrabbedFile(
                    url = rawUrl,
                    fileName = name,
                    category = HttpHeaderUtils.categorize(name, null),
                    sourcePageUrl = url,
                    hosterName = "GitHub Raw",
                    headers = headers
                )
            )
        )
    }

    private fun resolveHuggingFaceBlob(url: String, headers: Map<String, String>): LinkGrabResult? {
        if (!url.contains("huggingface.co/") || !url.contains("/blob/")) return null
        val direct = url.replaceFirst("/blob/", "/resolve/")
        val name = HttpHeaderUtils.extractFileName(null, direct)
        return LinkGrabResult(
            inputUrl = url,
            files = listOf(
                GrabbedFile(
                    url = direct,
                    fileName = name,
                    category = HttpHeaderUtils.categorize(name, null),
                    sourcePageUrl = url,
                    hosterName = "Hugging Face",
                    headers = headers
                )
            )
        )
    }

    private fun resolveDropbox(url: String, headers: Map<String, String>): LinkGrabResult? {
        val host = extractHost(url)
        if (host != "dropbox.com" && !host.endsWith(".dropbox.com")) return null
        val direct = when {
            url.contains("dl=0") -> url.replace("dl=0", "dl=1")
            url.contains("dl=1") -> url
            url.contains("?") -> "$url&dl=1"
            else -> "$url?dl=1"
        }
        val name = HttpHeaderUtils.extractFileName(null, url)
        return LinkGrabResult(
            inputUrl = url,
            files = listOf(
                GrabbedFile(
                    url = direct,
                    fileName = name,
                    category = HttpHeaderUtils.categorize(name, null),
                    sourcePageUrl = url,
                    hosterName = "Dropbox",
                    headers = headers
                )
            )
        )
    }

    private fun resolveGoogleDrive(url: String, headers: Map<String, String>): LinkGrabResult? {
        val host = extractHost(url)
        if (host != "drive.google.com") return null
        val fileId = Regex("""/file/d/([a-zA-Z0-9_-]{10,})""").find(url)?.groupValues?.get(1)
            ?: Regex("""[?&]id=([a-zA-Z0-9_-]{10,})""").find(url)?.groupValues?.get(1)
            ?: return null
        val direct = "https://drive.usercontent.google.com/download?id=$fileId&export=download&confirm=t"
        return LinkGrabResult(
            inputUrl = url,
            files = listOf(
                GrabbedFile(
                    url = direct,
                    fileName = "gdrive_$fileId",
                    category = FileCategory.OTHER,
                    sourcePageUrl = url,
                    hosterName = "Google Drive",
                    headers = headers
                )
            ),
            note = "Public Google Drive link resolved"
        )
    }

    private fun resolveSourceForge(url: String, headers: Map<String, String>): LinkGrabResult? {
        val host = extractHost(url)
        if (!host.endsWith("sourceforge.net")) return null
        if (!url.contains("/files/")) return null
        val direct = when {
            url.contains("use_mirror=") -> url
            url.endsWith("/download") && url.contains("?") -> "$url&use_mirror=autoselect"
            url.endsWith("/download") -> "$url?use_mirror=autoselect"
            else -> return null
        }
        val cleanPath = url.substringBefore("/download").substringBefore("?")
        val name = HttpHeaderUtils.extractFileName(null, cleanPath)
        return LinkGrabResult(
            inputUrl = url,
            files = listOf(
                GrabbedFile(
                    url = direct,
                    fileName = name,
                    category = HttpHeaderUtils.categorize(name, null),
                    sourcePageUrl = url,
                    hosterName = "SourceForge",
                    headers = headers
                )
            )
        )
    }

    private fun isGitHubReleaseUrl(url: String): Boolean {
        val host = extractHost(url)
        return host == "github.com" && url.contains("/releases")
    }

    private fun resolveGitHubReleases(url: String, headers: Map<String, String>): LinkGrabResult? {
        val tagMatch = Regex("""github\.com/([^/]+)/([^/]+)/releases/tag/([^/?#]+)""").find(url)
        val latestMatch = Regex("""github\.com/([^/]+)/([^/]+)/releases(?:/latest)?/?(?:[?#]|$)""").find(url)
        val apiUrl = when {
            tagMatch != null -> "https://api.github.com/repos/${tagMatch.groupValues[1]}/${tagMatch.groupValues[2]}/releases/tags/${tagMatch.groupValues[3]}"
            latestMatch != null -> "https://api.github.com/repos/${latestMatch.groupValues[1]}/${latestMatch.groupValues[2]}/releases/latest"
            else -> return null
        }
        val req = Request.Builder()
            .url(apiUrl)
            .header("Accept", "application/vnd.github+json")
            .header("User-Agent", headers["User-Agent"] ?: DEFAULT_UA)
            .get()
            .build()
        val body = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.body?.string().orEmpty()
        }
        val files = parseGitHubReleaseAssets(body, url, headers)
        return LinkGrabResult(
            inputUrl = url,
            files = files,
            note = if (files.isEmpty()) "No downloadable release assets found" else "Found ${files.size} GitHub release asset(s)"
        )
    }

    private fun isPixeldrainUrl(url: String): Boolean =
        extractHost(url) == "pixeldrain.com" && Regex("""/u/([a-zA-Z0-9]+)""").containsMatchIn(url)

    private fun resolvePixeldrain(url: String, headers: Map<String, String>): LinkGrabResult? {
        val id = Regex("""pixeldrain\.com/u/([a-zA-Z0-9]+)""").find(url)?.groupValues?.get(1) ?: return null
        val direct = "https://pixeldrain.com/api/file/$id?download"
        var name = "pixeldrain_$id"
        var size = -1L
        var mime: String? = null
        var sha256: String? = null
        runCatching {
            val req = Request.Builder().url("https://pixeldrain.com/api/file/$id/info").get().build()
            client.newCall(req).execute().use { resp ->
                if (resp.isSuccessful) {
                    val json = resp.body?.string().orEmpty()
                    extractJsonString(json, "name")?.let { name = HttpHeaderUtils.sanitizeFileName(it) }
                    extractJsonLong(json, "size")?.let { size = it }
                    extractJsonString(json, "mime_type")?.let { mime = it }
                    extractJsonString(json, "hash_sha256")?.takeIf { it.length == 64 }?.let { sha256 = it }
                }
            }
        }
        return LinkGrabResult(
            inputUrl = url,
            files = listOf(
                GrabbedFile(
                    url = direct,
                    fileName = name,
                    sizeBytes = size,
                    mimeType = mime,
                    category = HttpHeaderUtils.categorize(name, mime),
                    sourcePageUrl = url,
                    hosterName = "Pixeldrain",
                    expectedAlgo = if (sha256 != null) HashAlgorithm.SHA256 else null,
                    expectedHex = sha256,
                    headers = headers
                )
            )
        )
    }

    private fun isArchiveOrgUrl(url: String): Boolean =
        extractHost(url).endsWith("archive.org") && url.contains("/details/")

    private fun resolveArchiveOrg(url: String, headers: Map<String, String>): LinkGrabResult? {
        val id = Regex("""archive\.org/details/([^/?#]+)""").find(url)?.groupValues?.get(1) ?: return null
        val metaUrl = "https://archive.org/metadata/$id"
        val req = Request.Builder().url(metaUrl).header("User-Agent", DEFAULT_UA).get().build()
        val json = client.newCall(req).execute().use { resp ->
            if (!resp.isSuccessful) return null
            resp.body?.string().orEmpty()
        }
        val files = parseArchiveOrgFiles(json, id, url, headers)
        return LinkGrabResult(
            inputUrl = url,
            files = files,
            note = if (files.isNotEmpty()) "Found ${files.size} file(s) on Archive.org" else null
        )
    }

    private fun isMediaFire(url: String): Boolean =
        extractHost(url).endsWith("mediafire.com")

    private fun fetchAndAnalyze(
        url: String,
        headers: Map<String, String>,
        mediaFireMode: Boolean
    ): LinkGrabResult {
        val reqBuilder = Request.Builder()
            .url(url)
            .header("User-Agent", headers["User-Agent"] ?: DEFAULT_UA)
            .header("Accept", "text/html,application/xhtml+xml,*/*;q=0.9")
        headers.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank() && !k.equals("User-Agent", true)) {
                reqBuilder.header(k, v)
            }
        }
        // Only read a bounded prefix (512 KB) so huge direct binary files are never buffered in RAM!
        client.newCall(reqBuilder.get().build()).execute().use { resp ->
            if (!resp.isSuccessful) {
                if (resp.code == 401 || resp.code == 403) {
                    return LinkGrabResult(
                        inputUrl = url,
                        files = emptyList(),
                        requiresBrowser = true,
                        note = "HTTP ${resp.code} — open in Browser to sign in or verify"
                    )
                }
                return LinkGrabResult(inputUrl = url, files = emptyList(), note = "Server returned HTTP ${resp.code}")
            }
            val finalUrl = resp.request.url.toString()
            val contentType = resp.header("Content-Type")?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
            val contentDisp = resp.header("Content-Disposition")
            val isAttachment = contentDisp?.lowercase(Locale.ROOT)?.contains("attachment") == true
            val isHtml = contentType.contains("text/html") || contentType.contains("application/xhtml+xml")

            // Direct downloadable file (not HTML page)!
            if (!isHtml || isAttachment) {
                val len = HttpHeaderUtils.parseContentLength(resp.headers)
                val name = HttpHeaderUtils.extractFileName(contentDisp, finalUrl)
                val digest = HttpHeaderUtils.parseBestDigest(resp.headers)
                return LinkGrabResult(
                    inputUrl = url,
                    files = listOf(
                        GrabbedFile(
                            url = finalUrl,
                            fileName = name,
                            sizeBytes = len,
                            mimeType = contentType.ifBlank { null },
                            category = HttpHeaderUtils.categorize(name, contentType),
                            sourcePageUrl = url,
                            hosterName = extractHost(finalUrl).ifBlank { "Direct" },
                            expectedAlgo = digest?.algorithm,
                            expectedHex = digest?.hex,
                            headers = headers
                        )
                    )
                )
            }

            // Read up to 512 KB of HTML
            val stream = resp.body?.byteStream() ?: return LinkGrabResult(url, emptyList(), note = "Empty HTML response")
            val html = readBoundedText(stream, 512 * 1024)

            // Detect bot-check / CAPTCHA / login walls honestly (never attempt to bypass)
            if (isGatedPage(html)) {
                return LinkGrabResult(
                    inputUrl = url,
                    files = emptyList(),
                    requiresBrowser = true,
                    note = "Page requires human verification or login — open in Built-in Browser."
                )
            }

            if (mediaFireMode) {
                val mfDirect = Regex("""href=["'](https?://download\d*\.mediafire\.com/[^"']+)["']""", RegexOption.IGNORE_CASE)
                    .find(html)?.groupValues?.get(1)
                if (mfDirect != null) {
                    val name = HttpHeaderUtils.extractFileName(null, mfDirect)
                    return LinkGrabResult(
                        inputUrl = url,
                        files = listOf(
                            GrabbedFile(
                                url = mfDirect,
                                fileName = name,
                                category = HttpHeaderUtils.categorize(name, null),
                                sourcePageUrl = finalUrl,
                                hosterName = "MediaFire",
                                headers = headers + ("Referer" to finalUrl)
                            )
                        )
                    )
                }
            }

            val discovered = extractDownloadLinksFromHtml(html, finalUrl, headers)
            return if (discovered.isEmpty()) {
                LinkGrabResult(
                    inputUrl = url,
                    files = emptyList(),
                    requiresBrowser = true,
                    note = "No direct links found in static HTML (page may use JS countdown). Open in Built-in Browser."
                )
            } else {
                LinkGrabResult(
                    inputUrl = url,
                    files = discovered,
                    note = "Found ${discovered.size} downloadable link(s)"
                )
            }
        }
    }

    private fun enrichFileSize(file: GrabbedFile): GrabbedFile {
        return runCatching {
            val req = Request.Builder()
                .url(file.url)
                .header("User-Agent", file.headers["User-Agent"] ?: DEFAULT_UA)
                .head()
                .build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) return@use file
                val len = HttpHeaderUtils.parseContentLength(resp.headers)
                val mime = resp.header("Content-Type")?.substringBefore(';')?.trim()
                val name = if (resp.header("Content-Disposition") != null) {
                    HttpHeaderUtils.extractFileName(resp.header("Content-Disposition"), resp.request.url.toString())
                } else file.fileName
                file.copy(
                    fileName = name,
                    sizeBytes = if (len > 0L) len else file.sizeBytes,
                    mimeType = mime ?: file.mimeType,
                    category = HttpHeaderUtils.categorize(name, mime ?: file.mimeType)
                )
            }
        }.getOrDefault(file)
    }

    companion object {
        private const val DEFAULT_UA =
            "Mozilla/5.0 (Linux; Android 14) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36"

        private val DOWNLOAD_EXTS = setOf(
            "mp4", "mkv", "webm", "avi", "mov", "flv", "m4v", "ts",
            "mp3", "m4a", "flac", "wav", "ogg", "aac", "opus",
            "zip", "rar", "7z", "tar", "gz", "xz", "bz2", "zst",
            "iso", "img", "dmg", "apk", "xapk", "apks", "exe", "msi", "deb", "rpm", "appimage",
            "pdf", "epub", "docx", "xlsx", "pptx", "bin", "safetensors", "gguf", "onnx", "pt"
        )

        private val IGNORE_PATH_SUBSTRINGS = listOf(
            "favicon", "sprite", "logo", "pixel", "analytics", "doubleclick", "googlesyndication"
        )

        private val HREF_REGEX = Regex("""<(?:a|video|audio|source)\b[^>]*?\b(?:href|src)\s*=\s*["']([^"'#]+)["']""", RegexOption.IGNORE_CASE)
        private val META_REFRESH_REGEX = Regex("""http-equiv\s*=\s*["']refresh["'][^>]*?content\s*=\s*["'][^"']*?url=([^"'>\s]+)["']""", RegexOption.IGNORE_CASE)
        private val OG_MEDIA_REGEX = Regex("""property\s*=\s*["']og:(?:video|audio)(?::url)?["'][^>]*?content\s*=\s*["']([^"']+)["']""", RegexOption.IGNORE_CASE)
        private val INLINE_URL_REGEX = Regex("""https?:\\?/\\?/[^\s"'<>]+?\.(?:mp4|mkv|webm|mp3|zip|rar|7z|iso|apk|pdf|tar\.gz|exe|safetensors|gguf)(?:\?[^\s"'<>]*)?""", RegexOption.IGNORE_CASE)

        /**
         * Pure function: extracts deduplicated downloadable file links from raw HTML.
         */
        fun extractDownloadLinksFromHtml(
            html: String,
            baseUrl: String,
            headers: Map<String, String> = emptyMap()
        ): List<GrabbedFile> {
            val found = linkedMapOf<String, GrabbedFile>()
            val baseUri = runCatching { URI(baseUrl) }.getOrNull()

            fun addCandidate(raw: String, forceInclude: Boolean = false) {
                val cleaned = raw.trim()
                    .replace("&amp;", "&")
                    .replace("\\/", "/")
                if (cleaned.isBlank() ||
                    cleaned.startsWith("javascript:", true) ||
                    cleaned.startsWith("mailto:", true) ||
                    cleaned.startsWith("data:", true) ||
                    cleaned.startsWith("tel:", true)
                ) return

                val absolute = runCatching {
                    when {
                        cleaned.startsWith("http://") || cleaned.startsWith("https://") -> cleaned
                        cleaned.startsWith("//") -> "${baseUri?.scheme ?: "https"}:$cleaned"
                        baseUri != null -> baseUri.resolve(cleaned).toString()
                        else -> return
                    }
                }.getOrNull() ?: return

                if (!absolute.startsWith("http://") && !absolute.startsWith("https://")) return
                if (found.containsKey(absolute)) return

                val pathOnly = runCatching { URI(absolute).rawPath.orEmpty() }.getOrDefault(absolute.substringBefore('?'))
                val ext = pathOnly.substringAfterLast('/', "").substringAfterLast('.', "").lowercase(Locale.ROOT)
                val lower = pathOnly.lowercase(Locale.ROOT)
                if (IGNORE_PATH_SUBSTRINGS.any { lower.contains(it) }) return

                if (!forceInclude && ext !in DOWNLOAD_EXTS && !HttpHeaderUtils.isLikelyDownloadUrl(absolute, null)) {
                    return
                }

                val name = HttpHeaderUtils.extractFileName(null, absolute)
                found[absolute] = GrabbedFile(
                    url = absolute,
                    fileName = name,
                    category = HttpHeaderUtils.categorize(name, null),
                    sourcePageUrl = baseUrl,
                    hosterName = extractHost(absolute).ifBlank { "Web Page" },
                    headers = headers + ("Referer" to baseUrl)
                )
            }

            HREF_REGEX.findAll(html).forEach { m ->
                val tag = m.value.lowercase(Locale.ROOT)
                val isMediaTag = tag.startsWith("<video") || tag.startsWith("<audio") || tag.startsWith("<source")
                addCandidate(m.groupValues[1], forceInclude = isMediaTag)
            }
            OG_MEDIA_REGEX.findAll(html).forEach { m -> addCandidate(m.groupValues[1], forceInclude = true) }
            META_REFRESH_REGEX.findAll(html).forEach { m -> addCandidate(m.groupValues[1], forceInclude = false) }
            INLINE_URL_REGEX.findAll(html).forEach { m -> addCandidate(m.value, forceInclude = false) }

            return found.values.take(60).toList()
        }

        /**
         * Pure function: parses GitHub Releases API JSON assets array without org.json dependency.
         */
        fun parseGitHubReleaseAssets(
            json: String,
            sourceUrl: String,
            headers: Map<String, String> = emptyMap()
        ): List<GrabbedFile> {
            val assetsIdx = json.indexOf("\"assets\"")
            if (assetsIdx < 0) return emptyList()
            val arrStart = json.indexOf('[', assetsIdx)
            if (arrStart < 0) return emptyList()

            val results = mutableListOf<GrabbedFile>()
            val objRegex = Regex("""\{[^{}]*"browser_download_url"\s*:\s*"([^"]+)"[^{}]*\}""")
            objRegex.findAll(json, arrStart).forEach { m ->
                val block = m.value
                val dlUrl = m.groupValues[1].replace("\\/", "/")
                val name = extractJsonString(block, "name") ?: HttpHeaderUtils.extractFileName(null, dlUrl)
                val size = extractJsonLong(block, "size") ?: -1L
                val mime = extractJsonString(block, "content_type")
                val digestRaw = extractJsonString(block, "digest")
                val sha256 = digestRaw?.removePrefix("sha256:")?.takeIf { it.length == 64 }
                results += GrabbedFile(
                    url = dlUrl,
                    fileName = HttpHeaderUtils.sanitizeFileName(name),
                    sizeBytes = size,
                    mimeType = mime,
                    category = HttpHeaderUtils.categorize(name, mime),
                    sourcePageUrl = sourceUrl,
                    hosterName = "GitHub Release",
                    expectedAlgo = if (sha256 != null) HashAlgorithm.SHA256 else null,
                    expectedHex = sha256,
                    headers = headers
                )
            }
            return results
        }

        /**
         * Pure function: parses Archive.org /metadata/<id> JSON files list.
         */
        fun parseArchiveOrgFiles(
            json: String,
            itemId: String,
            sourceUrl: String,
            headers: Map<String, String> = emptyMap()
        ): List<GrabbedFile> {
            val filesIdx = json.indexOf("\"files\"")
            if (filesIdx < 0) return emptyList()
            val objRegex = Regex("""\{[^{}]*"name"\s*:\s*"([^"]+)"[^{}]*\}""")
            val results = mutableListOf<GrabbedFile>()
            objRegex.findAll(json, filesIdx).forEach { m ->
                val block = m.value
                val rawName = m.groupValues[1]
                if (rawName.endsWith("_meta.xml") || rawName.endsWith("_files.xml") ||
                    rawName.endsWith("_meta.sqlite") || rawName == "__ia_thumb.jpg" ||
                    rawName.endsWith("_reviews.xml")
                ) return@forEach
                val sizeStr = extractJsonString(block, "size")
                val size = sizeStr?.toLongOrNull() ?: extractJsonLong(block, "size") ?: -1L
                val sha1 = extractJsonString(block, "sha1")?.takeIf { it.length == 40 }
                val md5 = extractJsonString(block, "md5")?.takeIf { it.length == 32 }
                val algo = when {
                    sha1 != null -> HashAlgorithm.SHA1
                    md5 != null -> HashAlgorithm.MD5
                    else -> null
                }
                val hex = sha1 ?: md5
                val encodedPath = rawName.split('/').joinToString("/") {
                    java.net.URLEncoder.encode(it, "UTF-8").replace("+", "%20")
                }
                val dlUrl = "https://archive.org/download/$itemId/$encodedPath"
                val cleanName = HttpHeaderUtils.sanitizeFileName(rawName.substringAfterLast('/'))
                results += GrabbedFile(
                    url = dlUrl,
                    fileName = cleanName,
                    sizeBytes = size,
                    category = HttpHeaderUtils.categorize(cleanName, null),
                    sourcePageUrl = sourceUrl,
                    hosterName = "Archive.org",
                    expectedAlgo = algo,
                    expectedHex = hex,
                    headers = headers
                )
            }
            return results.take(80)
        }

        private fun isGatedPage(html: String): Boolean {
            val lower = html.lowercase(Locale.ROOT)
            return lower.contains("cf-challenge") ||
                lower.contains("challenge-platform") ||
                lower.contains("g-recaptcha") ||
                lower.contains("h-captcha") ||
                lower.contains("just a moment...") && lower.contains("cloudflare")
        }

        private fun extractJsonString(json: String, key: String): String? =
            Regex(""""$key"\s*:\s*"([^"]*)"""").find(json)?.groupValues?.get(1)

        private fun extractJsonLong(json: String, key: String): Long? =
            Regex(""""$key"\s*:\s*(\d+)""").find(json)?.groupValues?.get(1)?.toLongOrNull()

        private fun extractHost(url: String): String =
            runCatching { URI(url).host?.lowercase(Locale.ROOT)?.removePrefix("www.").orEmpty() }
                .getOrDefault("")

        private fun readBoundedText(stream: java.io.InputStream, maxBytes: Int): String {
            val out = java.io.ByteArrayOutputStream()
            val buf = ByteArray(16 * 1024)
            var total = 0
            while (total < maxBytes) {
                val r = stream.read(buf, 0, minOf(buf.size, maxBytes - total))
                if (r <= 0) break
                out.write(buf, 0, r)
                total += r
            }
            return out.toString("UTF-8")
        }
    }
}
