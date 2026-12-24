package com.mirrorpull.app.core.storage

import com.mirrorpull.app.core.model.DownloadTaskSnapshot
import com.mirrorpull.app.core.model.HashAlgorithm

data class MetalinkFile(
    val fileName: String,
    val sizeBytes: Long,
    val hashAlgorithm: HashAlgorithm?,
    val hashHex: String?,
    val urls: List<String>
)

/**
 * Pure JVM Metalink v4 (.meta4) exporter/importer so users can share or back up
 * multi-mirror download sets and interoperate with desktop tools like aria2.
 */
object MetalinkCodec {

    fun export(task: DownloadTaskSnapshot): String {
        val sb = StringBuilder()
        sb.appendLine("""<?xml version="1.0" encoding="UTF-8"?>""")
        sb.appendLine("""<metalink xmlns="urn:ietf:params:xml:ns:metalink">""")
        sb.appendLine("""  <file name="${escapeXml(task.fileName)}">""")
        if (task.totalBytes > 0) {
            sb.appendLine("""    <size>${task.totalBytes}</size>""")
        }
        val hashHex = task.expectedChecksumHex ?: task.computedChecksumHex
        val hashAlgo = task.expectedChecksumAlgo ?: if (task.computedChecksumHex != null) HashAlgorithm.SHA256 else null
        if (!hashHex.isNullOrBlank() && hashAlgo != null) {
            val type = when (hashAlgo) {
                HashAlgorithm.SHA256 -> "sha-256"
                HashAlgorithm.SHA1 -> "sha-1"
                HashAlgorithm.MD5 -> "md5"
                HashAlgorithm.CRC32 -> "crc32"
            }
            sb.appendLine("""    <hash type="$type">${escapeXml(hashHex.lowercase())}</hash>""")
        }
        task.mirrors.forEachIndexed { idx, mirror ->
            val priority = idx + 1
            sb.appendLine("""    <url priority="$priority">${escapeXml(mirror.url)}</url>""")
        }
        sb.appendLine("""  </file>""")
        sb.appendLine("""</metalink>""")
        return sb.toString()
    }

    fun import(xml: String): List<MetalinkFile> {
        val files = mutableListOf<MetalinkFile>()
        val fileRegex = Regex("""<file\s+[^>]*name="([^"]+)"[^>]*>([\s\S]*?)</file>""", RegexOption.IGNORE_CASE)
        val sizeRegex = Regex("""<size>\s*(\d+)\s*</size>""", RegexOption.IGNORE_CASE)
        val hashRegex = Regex("""<hash\s+type="([^"]+)"[^>]*>\s*([a-fA-F0-9]+)\s*</hash>""", RegexOption.IGNORE_CASE)
        val urlRegex = Regex("""<url[^>]*>\s*([^<\s]+)\s*</url>""", RegexOption.IGNORE_CASE)

        for (match in fileRegex.findAll(xml)) {
            val name = unescapeXml(match.groupValues[1])
            val body = match.groupValues[2]
            val size = sizeRegex.find(body)?.groupValues?.get(1)?.toLongOrNull() ?: -1L
            var hashAlgo: HashAlgorithm? = null
            var hashHex: String? = null
            for (hm in hashRegex.findAll(body)) {
                val parsed = when (hm.groupValues[1].lowercase()) {
                    "sha-256", "sha256" -> HashAlgorithm.SHA256
                    "sha-1", "sha1" -> HashAlgorithm.SHA1
                    "md5" -> HashAlgorithm.MD5
                    "crc32" -> HashAlgorithm.CRC32
                    else -> null
                }
                if (parsed != null && (hashAlgo == null || parsed == HashAlgorithm.SHA256)) {
                    hashAlgo = parsed
                    hashHex = hm.groupValues[2].lowercase()
                }
            }
            val urls = urlRegex.findAll(body).map { unescapeXml(it.groupValues[1]) }.distinct().toList()
            if (urls.isNotEmpty()) {
                files.add(MetalinkFile(name, size, hashAlgo, hashHex, urls))
            }
        }
        return files
    }

    private fun escapeXml(input: String): String = input
        .replace("&", "&amp;")
        .replace("<", "&lt;")
        .replace(">", "&gt;")
        .replace("\"", "&quot;")
        .replace("'", "&apos;")

    private fun unescapeXml(input: String): String = input
        .replace("&quot;", "\"")
        .replace("&apos;", "'")
        .replace("&lt;", "<")
        .replace("&gt;", ">")
        .replace("&amp;", "&")
}
