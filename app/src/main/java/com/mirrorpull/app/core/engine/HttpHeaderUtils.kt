package com.mirrorpull.app.core.engine

import com.mirrorpull.app.core.model.FileCategory
import com.mirrorpull.app.core.model.HashAlgorithm
import okhttp3.Headers
import java.net.URI
import java.net.URLDecoder
import java.nio.charset.StandardCharsets
import java.util.Base64
import java.util.Locale

data class ParsedDigest(
    val algorithm: HashAlgorithm,
    val hex: String
)

object HttpHeaderUtils {

    private val INVALID_FILENAME_CHARS = Regex("""[\\/:*?"<>|\r\n\t]+""")
    private val RFC5987_REGEX = Regex("""filename\*\s*=\s*(?:UTF-8|utf-8)''([^;\r\n]+)""")
    private val QUOTED_FILENAME_REGEX = Regex("""filename\s*=\s*"([^"]+)"""")
    private val BARE_FILENAME_REGEX = Regex("""filename\s*=\s*([^;\r\n]+)""")
    private val CONTENT_RANGE_TOTAL_REGEX = Regex("""bytes\s+\d+-\d+/(\d+)""")
    private val COPY_SUFFIX_REGEX = Regex("""\s*\(\d+\)\s*$|\s*-\s*copy\s*$""", RegexOption.IGNORE_CASE)

    fun extractFileName(contentDisposition: String?, url: String): String {
        val fromHeader = contentDisposition?.let { header ->
            RFC5987_REGEX.find(header)?.groupValues?.get(1)?.let { encoded ->
                decodePercent(encoded)
            } ?: QUOTED_FILENAME_REGEX.find(header)?.groupValues?.get(1)
                ?: BARE_FILENAME_REGEX.find(header)?.groupValues?.get(1)?.trim()
        }?.trim()?.takeIf { it.isNotBlank() }

        if (fromHeader != null) {
            return sanitizeFileName(fromHeader)
        }

        val fromUrl = runCatching {
            val uri = URI(url)
            val path = uri.rawPath.orEmpty()
            val lastSegment = path.substringAfterLast('/')
            decodePercent(lastSegment)
        }.getOrNull()?.trim()?.takeIf { it.isNotBlank() }

        return sanitizeFileName(fromUrl ?: "download_${System.currentTimeMillis()}.bin")
    }

    fun sanitizeFileName(raw: String): String {
        val cleaned = raw
            .replace(INVALID_FILENAME_CHARS, "_")
            .trim()
            .trim('.')
        return cleaned.ifBlank { "download_${System.currentTimeMillis()}.bin" }
    }

    /**
     * Normalizes filenames across mirrors (e.g., "Ubuntu 24.04 (1).iso" -> "ubuntu_24.04.iso").
     */
    fun normalizeFileName(fileName: String): String {
        val lower = fileName.trim().lowercase(Locale.ROOT)
        val dotIdx = lower.lastIndexOf('.')
        val base = if (dotIdx > 0) lower.substring(0, dotIdx) else lower
        val ext = if (dotIdx > 0) lower.substring(dotIdx) else ""
        val stripped = base
            .replace(COPY_SUFFIX_REGEX, "")
            .replace(Regex("""[\s_+]+"""), "_")
            .trim('_', '-', '.')
        return "$stripped$ext"
    }

    fun parseContentRangeTotal(contentRange: String?): Long? {
        if (contentRange.isNullOrBlank()) return null
        val match = CONTENT_RANGE_TOTAL_REGEX.find(contentRange) ?: return null
        return match.groupValues[1].toLongOrNull()
    }

    fun parseContentLength(headers: Headers): Long {
        val fromRange = parseContentRangeTotal(headers["Content-Range"])
        if (fromRange != null && fromRange > 0) return fromRange
        return headers["Content-Length"]?.trim()?.toLongOrNull() ?: -1L
    }

    /**
     * Parses RFC 9530 `Repr-Digest` / `Content-Digest`, legacy RFC 3230 `Digest`,
     * and `Content-MD5` headers, preferring SHA-256 > SHA-1 > MD5.
     */
    fun parseBestDigest(headers: Headers): ParsedDigest? {
        val candidates = mutableListOf<ParsedDigest>()

        // RFC 9530 Structured Fields: Repr-Digest: sha-256=:BASE64=:
        listOf("Repr-Digest", "Content-Digest").forEach { headerName ->
            headers.values(headerName).forEach { value ->
                candidates += parseStructuredDigest(value)
            }
        }

        // Legacy RFC 3230: Digest: SHA-256=BASE64
        headers.values("Digest").forEach { value ->
            candidates += parseLegacyDigest(value)
        }

        // Legacy Content-MD5: BASE64
        headers["Content-MD5"]?.trim()?.takeIf { it.isNotEmpty() }?.let { b64 ->
            base64ToHex(b64)?.let { hex ->
                if (hex.length == HashAlgorithm.MD5.hexLength) {
                    candidates += ParsedDigest(HashAlgorithm.MD5, hex)
                }
            }
        }

        val priority = listOf(HashAlgorithm.SHA256, HashAlgorithm.SHA1, HashAlgorithm.MD5, HashAlgorithm.CRC32)
        return priority.firstNotNullOfOrNull { algo -> candidates.firstOrNull { it.algorithm == algo } }
    }

    private fun parseStructuredDigest(raw: String): List<ParsedDigest> {
        val result = mutableListOf<ParsedDigest>()
        val regex = Regex("""([a-zA-Z0-9-]+)\s*=\s*:([A-Za-z0-9+/=_-]+):""")
        for (match in regex.findAll(raw)) {
            val algo = mapDigestName(match.groupValues[1]) ?: continue
            val hex = base64ToHex(match.groupValues[2]) ?: continue
            if (hex.length == algo.hexLength) {
                result += ParsedDigest(algo, hex)
            }
        }
        return result
    }

    private fun parseLegacyDigest(raw: String): List<ParsedDigest> {
        val result = mutableListOf<ParsedDigest>()
        raw.split(',').forEach { part ->
            val eqIdx = part.indexOf('=')
            if (eqIdx <= 0) return@forEach
            val algo = mapDigestName(part.substring(0, eqIdx).trim()) ?: return@forEach
            val value = part.substring(eqIdx + 1).trim()
            val hex = when {
                value.length == algo.hexLength && value.all { it.isHexDigit() } -> value.lowercase(Locale.ROOT)
                else -> base64ToHex(value)
            } ?: return@forEach
            if (hex.length == algo.hexLength) {
                result += ParsedDigest(algo, hex)
            }
        }
        return result
    }

    private fun mapDigestName(name: String): HashAlgorithm? = when (name.lowercase(Locale.ROOT)) {
        "sha-256", "sha256" -> HashAlgorithm.SHA256
        "sha-1", "sha1", "sha" -> HashAlgorithm.SHA1
        "md5" -> HashAlgorithm.MD5
        "crc32", "crc32c" -> null
        else -> null
    }

    private fun base64ToHex(b64: String): String? = runCatching {
        val bytes = Base64.getDecoder().decode(b64.trim())
        bytes.joinToString("") { "%02x".format(it) }
    }.getOrNull()

    fun categorize(fileName: String, mimeType: String?): FileCategory {
        val ext = fileName.substringAfterLast('.', "").lowercase(Locale.ROOT)
        val mime = mimeType.orEmpty().lowercase(Locale.ROOT)
        return when {
            mime.startsWith("video/") || ext in setOf("mp4", "mkv", "avi", "mov", "webm", "flv", "ts", "m4v") ->
                FileCategory.VIDEO
            mime.startsWith("audio/") || ext in setOf("mp3", "flac", "wav", "aac", "ogg", "m4a", "opus") ->
                FileCategory.AUDIO
            ext in setOf("zip", "rar", "7z", "tar", "gz", "bz2", "xz", "iso", "img", "dmg") ||
                mime.contains("zip") || mime.contains("archive") || mime.contains("compressed") || mime.contains("iso") ->
                FileCategory.ARCHIVE
            ext in setOf("apk", "xapk", "apks", "apkm", "aab") || mime.contains("android.package-archive") ->
                FileCategory.APP
            mime.startsWith("image/") || ext in setOf("jpg", "jpeg", "png", "gif", "webp", "svg", "heic") ->
                FileCategory.IMAGE
            mime.startsWith("text/") || mime.contains("pdf") || mime.contains("document") ||
                ext in setOf("pdf", "doc", "docx", "xls", "xlsx", "ppt", "pptx", "epub", "txt", "csv") ->
                FileCategory.DOCUMENT
            else -> FileCategory.OTHER
        }
    }

    fun areMimeTypesCompatible(a: String?, b: String?): Boolean {
        val normA = a?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
        val normB = b?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (normA.isBlank() || normB.isBlank()) return true
        if (normA == normB) return true
        // Generic binary streams are compatible with any non-HTML download mime type
        val generic = setOf("application/octet-stream", "binary/octet-stream", "application/download", "application/force-download")
        if (normA in generic && !normB.startsWith("text/html")) return true
        if (normB in generic && !normA.startsWith("text/html")) return true
        return false
    }

    private fun decodePercent(input: String): String = runCatching {
        URLDecoder.decode(input.replace("+", "%2B"), StandardCharsets.UTF_8.name())
    }.getOrDefault(input)

    private fun Char.isHexDigit(): Boolean =
        this in '0'..'9' || this in 'a'..'f' || this in 'A'..'F'

    fun isLikelyDownloadUrl(url: String, mimeType: String?): Boolean {
        val ext = runCatching {
            URI(url).rawPath.substringAfterLast('/', "").substringAfterLast('.', "").lowercase(Locale.ROOT)
        }.getOrDefault("")
        val downloadExts = setOf(
            "zip", "rar", "7z", "tar", "gz", "xz", "bz2", "iso", "img", "bin", "exe", "msi",
            "apk", "xapk", "apks", "pdf", "epub", "mp4", "mkv", "avi", "mov", "webm",
            "mp3", "flac", "wav", "m4a", "ogg", "meta4", "metalink", "sha256", "md5"
        )
        if (ext in downloadExts) return true
        val mime = mimeType?.substringBefore(';')?.trim()?.lowercase(Locale.ROOT).orEmpty()
        if (mime.isBlank()) return false
        return mime.startsWith("video/") ||
            mime.startsWith("audio/") ||
            mime == "application/octet-stream" ||
            mime == "application/pdf" ||
            mime == "application/zip" ||
            mime == "application/x-rar-compressed" ||
            mime == "application/x-7z-compressed" ||
            mime == "application/vnd.android.package-archive" ||
            mime == "application/metalink4+xml"
    }
}
