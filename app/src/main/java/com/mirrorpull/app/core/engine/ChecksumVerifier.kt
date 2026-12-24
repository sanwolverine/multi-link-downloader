package com.mirrorpull.app.core.engine

import com.mirrorpull.app.core.model.HashAlgorithm
import com.mirrorpull.app.core.model.VerificationResult
import com.mirrorpull.app.core.model.VerificationStatus
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.withContext
import java.io.File
import java.io.FileInputStream
import java.io.InputStream
import java.security.MessageDigest
import java.util.Locale
import java.util.zip.CRC32

object ChecksumVerifier {

    private const val BUFFER_SIZE = 128 * 1024

    fun hashBytes(bytes: ByteArray, algorithm: HashAlgorithm = HashAlgorithm.SHA256): String {
        return if (algorithm == HashAlgorithm.CRC32) {
            val crc = CRC32()
            crc.update(bytes)
            "%08x".format(Locale.ROOT, crc.value)
        } else {
            val digest = MessageDigest.getInstance(algorithm.jcaName!!)
            digest.update(bytes)
            digest.digest().toHex()
        }
    }

    suspend fun computeStreamHash(
        input: InputStream,
        totalBytes: Long,
        algorithm: HashAlgorithm,
        onProgress: ((Float) -> Unit)? = null
    ): String = withContext(Dispatchers.IO) {
        val total = totalBytes.coerceAtLeast(1L)
        var processed = 0L
        val buffer = ByteArray(BUFFER_SIZE)

        if (algorithm == HashAlgorithm.CRC32) {
            val crc = CRC32()
            input.use { stream ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = stream.read(buffer)
                    if (read <= 0) break
                    crc.update(buffer, 0, read)
                    processed += read
                    if (totalBytes > 0L) {
                        onProgress?.invoke((processed.toFloat() / total).coerceIn(0f, 1f))
                    }
                }
            }
            "%08x".format(Locale.ROOT, crc.value)
        } else {
            val digest = MessageDigest.getInstance(algorithm.jcaName!!)
            input.use { stream ->
                while (true) {
                    currentCoroutineContext().ensureActive()
                    val read = stream.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                    processed += read
                    if (totalBytes > 0L) {
                        onProgress?.invoke((processed.toFloat() / total).coerceIn(0f, 1f))
                    }
                }
            }
            digest.digest().toHex()
        }
    }

    suspend fun computeFileHash(
        file: File,
        algorithm: HashAlgorithm,
        onProgress: ((Float) -> Unit)? = null
    ): String = withContext(Dispatchers.IO) {
        require(file.exists() && file.isFile) { "File does not exist: ${file.absolutePath}" }
        computeStreamHash(FileInputStream(file), file.length(), algorithm, onProgress)
    }

    suspend fun verifyStream(
        input: InputStream,
        totalBytes: Long,
        algorithm: HashAlgorithm,
        expectedHex: String?,
        onProgress: ((Float) -> Unit)? = null
    ): VerificationResult {
        return try {
            val computed = computeStreamHash(input, totalBytes, algorithm, onProgress)
            buildVerificationResult(algorithm, computed, expectedHex)
        } catch (e: Exception) {
            VerificationResult(
                status = VerificationStatus.ERROR,
                algorithm = algorithm,
                expectedHex = normalizeHex(expectedHex),
                message = e.message ?: "Checksum error"
            )
        }
    }

    suspend fun verifyFile(
        file: File,
        algorithm: HashAlgorithm,
        expectedHex: String?,
        onProgress: ((Float) -> Unit)? = null
    ): VerificationResult {
        return try {
            val computed = computeFileHash(file, algorithm, onProgress)
            buildVerificationResult(algorithm, computed, expectedHex)
        } catch (e: Exception) {
            VerificationResult(
                status = VerificationStatus.ERROR,
                algorithm = algorithm,
                expectedHex = normalizeHex(expectedHex),
                message = e.message ?: "Checksum error"
            )
        }
    }

    private fun buildVerificationResult(
        algorithm: HashAlgorithm,
        computed: String,
        expectedHex: String?
    ): VerificationResult {
        val normalizedExpected = normalizeHex(expectedHex)
        return when {
            normalizedExpected.isNullOrBlank() -> VerificationResult(
                status = VerificationStatus.VERIFIED,
                algorithm = algorithm,
                computedHex = computed,
                expectedHex = null,
                message = "Computed ${algorithm.displayName} checksum"
            )
            computed.equals(normalizedExpected, ignoreCase = true) -> VerificationResult(
                status = VerificationStatus.VERIFIED,
                algorithm = algorithm,
                computedHex = computed,
                expectedHex = normalizedExpected,
                message = "${algorithm.displayName} checksum matches"
            )
            else -> VerificationResult(
                status = VerificationStatus.MISMATCH,
                algorithm = algorithm,
                computedHex = computed,
                expectedHex = normalizedExpected,
                message = "${algorithm.displayName} mismatch!"
            )
        }
    }

    fun normalizeHex(raw: String?): String? {
        if (raw.isNullOrBlank()) return null
        val cleaned = raw.trim()
            .substringAfter(':') // supports "sha256:abcd..." format
            .replace(Regex("""\s+"""), "")
            .lowercase(Locale.ROOT)
        return cleaned.takeIf { it.isNotEmpty() && it.all { ch -> ch in '0'..'9' || ch in 'a'..'f' } }
    }

    /**
     * Parses common checksum sidecar files such as:
     *   `<hex>  filename.iso`
     *   `SHA256 (filename.iso) = <hex>`
     */
    fun parseSidecarContent(content: String, preferredFileName: String? = null): ParsedDigest? {
        val lines = content.lineSequence()
            .map { it.trim() }
            .filter { it.isNotBlank() && !it.startsWith("#") }
            .toList()
        if (lines.isEmpty()) return null

        val bsdRegex = Regex("""^(SHA256|SHA-256|SHA1|SHA-1|MD5|CRC32)\s*\(([^)]+)\)\s*=\s*([a-fA-F0-9]+)$""", RegexOption.IGNORE_CASE)
        val gnuRegex = Regex("""^([a-fA-F0-9]{8,64})\s+[*]?(.+)$""")

        val entries = mutableListOf<Pair<String?, ParsedDigest>>()
        for (line in lines) {
            val bsdMatch = bsdRegex.matchEntire(line)
            if (bsdMatch != null) {
                val algo = detectAlgoByLength(bsdMatch.groupValues[3])
                if (algo != null) {
                    entries += bsdMatch.groupValues[2].trim() to ParsedDigest(algo, bsdMatch.groupValues[3].lowercase(Locale.ROOT))
                    continue
                }
            }
            val gnuMatch = gnuRegex.matchEntire(line)
            if (gnuMatch != null) {
                val algo = detectAlgoByLength(gnuMatch.groupValues[1])
                if (algo != null) {
                    entries += gnuMatch.groupValues[2].trim() to ParsedDigest(algo, gnuMatch.groupValues[1].lowercase(Locale.ROOT))
                    continue
                }
            }
            // Bare hash line
            val bare = normalizeHex(line)
            if (bare != null) {
                detectAlgoByLength(bare)?.let { algo ->
                    entries += null to ParsedDigest(algo, bare)
                }
            }
        }

        if (entries.isEmpty()) return null
        if (!preferredFileName.isNullOrBlank()) {
            val targetNorm = HttpHeaderUtils.normalizeFileName(preferredFileName)
            entries.firstOrNull { (name, _) ->
                name != null && HttpHeaderUtils.normalizeFileName(name.substringAfterLast('/')) == targetNorm
            }?.let { return it.second }
        }
        return entries.first().second
    }

    fun detectAlgoByLength(hex: String): HashAlgorithm? = when (hex.length) {
        HashAlgorithm.SHA256.hexLength -> HashAlgorithm.SHA256
        HashAlgorithm.SHA1.hexLength -> HashAlgorithm.SHA1
        HashAlgorithm.MD5.hexLength -> HashAlgorithm.MD5
        HashAlgorithm.CRC32.hexLength -> HashAlgorithm.CRC32
        else -> null
    }

    private fun ByteArray.toHex(): String = joinToString("") { "%02x".format(Locale.ROOT, it) }
}
