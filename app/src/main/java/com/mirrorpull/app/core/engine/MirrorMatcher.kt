package com.mirrorpull.app.core.engine

import com.mirrorpull.app.core.model.DownloadTaskSnapshot
import com.mirrorpull.app.core.model.HashAlgorithm
import com.mirrorpull.app.core.model.MatchConfidence
import com.mirrorpull.app.core.model.MirrorMatchResult
import com.mirrorpull.app.core.model.ProbeFingerprint
import com.mirrorpull.app.core.model.UrlProbeResult
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.IOException

/**
 * Probes candidate URLs, computes multi-point HTTP byte-range fingerprints,
 * and matches mirrors safely against existing download tasks.
 */
class MirrorMatcher(private val client: OkHttpClient) {

    suspend fun probeUrl(
        url: String,
        headers: Map<String, String> = emptyMap(),
        sampleBytes: Int = 64 * 1024,
        enforceIdentityEncoding: Boolean = true,
        computeFingerprint: Boolean = true
    ): UrlProbeResult = withContext(Dispatchers.IO) {
        var responseInfo = tryHead(url, headers, enforceIdentityEncoding)
        if (responseInfo == null || responseInfo.totalBytes <= 0 || !responseInfo.acceptsRanges) {
            val getProbe = tryRangeGetZero(url, headers, enforceIdentityEncoding)
            if (getProbe != null) {
                responseInfo = getProbe
            }
        }
        val info = responseInfo ?: throw IOException("Unable to reach URL: $url")

        val fingerprint = if (computeFingerprint && info.acceptsRanges && info.totalBytes > 0) {
            runCatching {
                computeByteProbeFingerprint(
                    url = info.finalUrl,
                    totalBytes = info.totalBytes,
                    sampleBytes = sampleBytes,
                    headers = headers,
                    enforceIdentityEncoding = enforceIdentityEncoding
                )
            }.getOrNull()
        } else {
            null
        }

        val normalizedName = HttpHeaderUtils.normalizeFileName(info.fileName)
        info.copy(
            normalizedFileName = normalizedName,
            fingerprint = fingerprint,
            headers = headers
        )
    }

    private fun tryHead(
        url: String,
        headers: Map<String, String>,
        enforceIdentityEncoding: Boolean
    ): UrlProbeResult? {
        return try {
            val request = buildBaseRequest(url, headers, enforceIdentityEncoding)
                .head()
                .build()
            val t0 = System.nanoTime()
            client.newCall(request).execute().use { resp ->
                val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
                if (!resp.isSuccessful) {
                    // 405 Method Not Allowed / 403 / 501 etc -> fall back to GET Range
                    return null
                }
                val finalUrl = resp.request.url.toString()
                val mime = resp.header("Content-Type")?.substringBefore(';')?.trim()
                val totalBytes = HttpHeaderUtils.parseContentLength(resp.headers)
                val acceptRangesHeader = resp.header("Accept-Ranges")?.lowercase().orEmpty()
                val acceptsRanges = acceptRangesHeader.contains("bytes")
                val fileName = HttpHeaderUtils.extractFileName(resp.header("Content-Disposition"), finalUrl)
                val digest = HttpHeaderUtils.parseBestDigest(resp.headers)
                UrlProbeResult(
                    originalUrl = url,
                    finalUrl = finalUrl,
                    fileName = fileName,
                    normalizedFileName = HttpHeaderUtils.normalizeFileName(fileName),
                    totalBytes = totalBytes,
                    acceptsRanges = acceptsRanges,
                    mimeType = mime,
                    etag = resp.header("ETag"),
                    serverDigestAlgorithm = digest?.algorithm,
                    serverDigestHex = digest?.hex,
                    fingerprint = null,
                    headers = headers,
                    httpStatus = resp.code,
                    latencyMs = LatencyUtils.estimateRttMs(elapsedMs, finalUrl)
                )
            }
        } catch (_: Exception) {
            null
        }
    }

    private fun tryRangeGetZero(
        url: String,
        headers: Map<String, String>,
        enforceIdentityEncoding: Boolean
    ): UrlProbeResult? {
        val request = buildBaseRequest(url, headers, enforceIdentityEncoding)
            .header("Range", "bytes=0-0")
            .get()
            .build()
        val t0 = System.nanoTime()
        client.newCall(request).execute().use { resp ->
            val elapsedMs = (System.nanoTime() - t0) / 1_000_000L
            if (!resp.isSuccessful && resp.code != 206) {
                throw IOException("Server returned HTTP ${resp.code} for $url")
            }
            val finalUrl = resp.request.url.toString()
            val mime = resp.header("Content-Type")?.substringBefore(';')?.trim()
            val acceptsRanges = resp.code == 206 ||
                resp.header("Accept-Ranges")?.lowercase()?.contains("bytes") == true
            val totalBytes = HttpHeaderUtils.parseContentLength(resp.headers)
            val fileName = HttpHeaderUtils.extractFileName(resp.header("Content-Disposition"), finalUrl)
            val digest = HttpHeaderUtils.parseBestDigest(resp.headers)
            return UrlProbeResult(
                originalUrl = url,
                finalUrl = finalUrl,
                fileName = fileName,
                normalizedFileName = HttpHeaderUtils.normalizeFileName(fileName),
                totalBytes = totalBytes,
                acceptsRanges = acceptsRanges,
                mimeType = mime,
                etag = resp.header("ETag"),
                serverDigestAlgorithm = digest?.algorithm,
                serverDigestHex = digest?.hex,
                fingerprint = null,
                headers = headers,
                httpStatus = resp.code,
                latencyMs = LatencyUtils.estimateRttMs(elapsedMs, finalUrl)
            )
        }
    }

    suspend fun computeByteProbeFingerprint(
        url: String,
        totalBytes: Long,
        sampleBytes: Int,
        headers: Map<String, String> = emptyMap(),
        enforceIdentityEncoding: Boolean = true
    ): ProbeFingerprint? = withContext(Dispatchers.IO) {
        if (totalBytes <= 0L) return@withContext null
        val effectiveSample = minOf(sampleBytes.toLong(), totalBytes).toInt()
        if (effectiveSample <= 0) return@withContext null

        val startSlice = fetchRange(url, 0L, effectiveSample - 1L, headers, enforceIdentityEncoding)
            ?: return@withContext null
        val startHash = ChecksumVerifier.hashBytes(startSlice, HashAlgorithm.SHA256)

        val middleHash = if (totalBytes > effectiveSample * 3L) {
            val midStart = (totalBytes / 2L) - (effectiveSample / 2L)
            val midEnd = midStart + effectiveSample - 1L
            fetchRange(url, midStart, midEnd, headers, enforceIdentityEncoding)
                ?.let { ChecksumVerifier.hashBytes(it, HashAlgorithm.SHA256) }
        } else null

        val endHash = if (totalBytes > effectiveSample * 2L) {
            val endStart = totalBytes - effectiveSample
            fetchRange(url, endStart, totalBytes - 1L, headers, enforceIdentityEncoding)
                ?.let { ChecksumVerifier.hashBytes(it, HashAlgorithm.SHA256) }
        } else null

        ProbeFingerprint(
            sampleSize = effectiveSample,
            startHash = startHash,
            middleHash = middleHash,
            endHash = endHash
        )
    }

    internal fun fetchRange(
        url: String,
        start: Long,
        end: Long,
        headers: Map<String, String>,
        enforceIdentityEncoding: Boolean
    ): ByteArray? {
        val request = buildBaseRequest(url, headers, enforceIdentityEncoding)
            .header("Range", "bytes=$start-$end")
            .get()
            .build()
        return client.newCall(request).execute().use { resp ->
            if (resp.code != 206) return@use null
            val bytes = resp.body?.bytes() ?: return@use null
            val expectedLen = (end - start + 1L).toInt()
            if (bytes.size != expectedLen) return@use null
            bytes
        }
    }

    private fun buildBaseRequest(
        url: String,
        headers: Map<String, String>,
        enforceIdentityEncoding: Boolean
    ): Request.Builder {
        val builder = Request.Builder().url(url)
        headers.forEach { (k, v) ->
            if (k.isNotBlank() && v.isNotBlank()) builder.header(k, v)
        }
        if (enforceIdentityEncoding) {
            builder.header("Accept-Encoding", "identity")
        }
        builder.header("Want-Repr-Digest", "sha-256=10, sha-1=5")
        return builder
    }

    /**
     * Evaluates a newly probed URL against existing download tasks and returns
     * matches sorted from highest confidence to lowest.
     */
    fun findMatches(
        candidate: UrlProbeResult,
        existingTasks: List<DownloadTaskSnapshot>,
        ignoreNameDiffOnFingerprint: Boolean = true
    ): List<MirrorMatchResult> {
        return existingTasks
            .filter { task ->
                task.mirrors.none { it.url == candidate.originalUrl || it.url == candidate.finalUrl }
            }
            .map { task -> compare(candidate, task, ignoreNameDiffOnFingerprint) }
            .filter { it.confidence != MatchConfidence.NO_MATCH }
            .sortedBy { it.confidence.ordinal }
    }

    fun compare(
        candidate: UrlProbeResult,
        task: DownloadTaskSnapshot,
        ignoreNameDiffOnFingerprint: Boolean = true
    ): MirrorMatchResult {
        val reasons = mutableListOf<String>()

        val sizeKnown = candidate.totalBytes > 0 && task.totalBytes > 0
        val sizeMatches = sizeKnown && candidate.totalBytes == task.totalBytes
        if (!sizeMatches) {
            val reason = if (!sizeKnown) "File size unknown" else "Byte size differs (${candidate.totalBytes} vs ${task.totalBytes})"
            return MirrorMatchResult(
                targetTaskId = task.id,
                targetFileName = task.fileName,
                confidence = MatchConfidence.NO_MATCH,
                sizeMatches = false,
                nameMatches = candidate.normalizedFileName == task.normalizedFileName,
                mimeCompatible = HttpHeaderUtils.areMimeTypesCompatible(candidate.mimeType, task.mimeType),
                digestMatches = null,
                fingerprintMatches = null,
                reasons = listOf(reason)
            )
        }
        reasons += "Exact byte size match (${candidate.totalBytes} bytes)"

        val mimeCompatible = HttpHeaderUtils.areMimeTypesCompatible(candidate.mimeType, task.mimeType)
        if (!mimeCompatible) {
            return MirrorMatchResult(
                targetTaskId = task.id,
                targetFileName = task.fileName,
                confidence = MatchConfidence.NO_MATCH,
                sizeMatches = true,
                nameMatches = candidate.normalizedFileName == task.normalizedFileName,
                mimeCompatible = false,
                digestMatches = null,
                fingerprintMatches = null,
                reasons = listOf("Incompatible MIME types (${candidate.mimeType} vs ${task.mimeType})")
            )
        }

        val nameMatches = candidate.normalizedFileName == task.normalizedFileName
        if (nameMatches) reasons += "Normalized filename matches"

        // Check server digest header against task's expected or computed checksum
        var digestMatches: Boolean? = null
        if (candidate.serverDigestAlgorithm != null && candidate.serverDigestHex != null) {
            val taskExpected = when (candidate.serverDigestAlgorithm) {
                task.expectedChecksumAlgo -> task.expectedChecksumHex
                HashAlgorithm.SHA256 -> task.computedChecksumHex
                else -> null
            }
            if (!taskExpected.isNullOrBlank()) {
                digestMatches = candidate.serverDigestHex.equals(taskExpected, ignoreCase = true)
                if (digestMatches == false) {
                    return MirrorMatchResult(
                        targetTaskId = task.id,
                        targetFileName = task.fileName,
                        confidence = MatchConfidence.NO_MATCH,
                        sizeMatches = true,
                        nameMatches = nameMatches,
                        mimeCompatible = true,
                        digestMatches = false,
                        fingerprintMatches = null,
                        reasons = listOf("${candidate.serverDigestAlgorithm.displayName} server digest mismatch")
                    )
                }
                reasons += "${candidate.serverDigestAlgorithm.displayName} digest verified"
            }
        }

        // Check multi-point byte-probe fingerprint
        var fingerprintMatches: Boolean? = null
        val taskFp = task.fingerprint ?: task.mirrors.firstNotNullOfOrNull { it.fingerprint }
        if (candidate.fingerprint != null && taskFp != null && candidate.fingerprint.sampleSize == taskFp.sampleSize) {
            fingerprintMatches = candidate.fingerprint.matches(taskFp)
            if (fingerprintMatches == false) {
                return MirrorMatchResult(
                    targetTaskId = task.id,
                    targetFileName = task.fileName,
                    confidence = MatchConfidence.NO_MATCH,
                    sizeMatches = true,
                    nameMatches = nameMatches,
                    mimeCompatible = true,
                    digestMatches = digestMatches,
                    fingerprintMatches = false,
                    reasons = listOf("Byte-probe fingerprint mismatch (same size, different contents!)")
                )
            }
            reasons += "Multi-point byte-probe fingerprint matched"
        }

        val confidence = when {
            digestMatches == true -> MatchConfidence.EXACT_DIGEST
            fingerprintMatches == true && (nameMatches || ignoreNameDiffOnFingerprint) -> MatchConfidence.EXACT_FINGERPRINT
            nameMatches -> MatchConfidence.SIZE_AND_NAME
            else -> MatchConfidence.SIZE_ONLY
        }

        return MirrorMatchResult(
            targetTaskId = task.id,
            targetFileName = task.fileName,
            confidence = confidence,
            sizeMatches = true,
            nameMatches = nameMatches,
            mimeCompatible = true,
            digestMatches = digestMatches,
            fingerprintMatches = fingerprintMatches,
            reasons = reasons
        )
    }
}
