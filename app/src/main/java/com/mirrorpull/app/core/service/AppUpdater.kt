package com.mirrorpull.app.core.service

import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.mirrorpull.app.BuildConfig
import com.mirrorpull.app.core.engine.ChecksumVerifier
import com.mirrorpull.app.core.model.HashAlgorithm
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONArray
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

data class ReleaseUpdateInfo(
    val tagName: String,
    val title: String,
    val notes: String,
    val apkUrl: String,
    val apkName: String,
    val apkSizeBytes: Long,
    val sha256Url: String?,
    val htmlUrl: String
)

object AppUpdater {
    private const val PREFS_NAME = "mirrorpull_prefs"
    private const val KEY_SKIPPED_TAG = "skipped_update_tag"
    private const val RELEASES_API = "https://api.github.com/repos/sanwolverine/multi-link-downloader/releases?per_page=10"

    private val client = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    fun getSkippedTag(context: Context): String? =
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE).getString(KEY_SKIPPED_TAG, null)

    fun setSkippedTag(context: Context, tag: String?) {
        context.getSharedPreferences(PREFS_NAME, Context.MODE_PRIVATE)
            .edit()
            .putString(KEY_SKIPPED_TAG, tag)
            .apply()
    }

    suspend fun checkForUpdate(
        context: Context,
        currentVersionName: String = BuildConfig.VERSION_NAME,
        respectSkipped: Boolean = true
    ): Result<ReleaseUpdateInfo?> = withContext(Dispatchers.IO) {
        runCatching {
            val req = Request.Builder()
                .url(RELEASES_API)
                .header("Accept", "application/vnd.github+json")
                .build()
            val body = client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("GitHub API returned HTTP ${resp.code}")
                resp.body?.string().orEmpty()
            }
            val arr = JSONArray(body)
            val skipped = if (respectSkipped) getSkippedTag(context) else null

            for (i in 0 until arr.length()) {
                val obj = arr.getJSONObject(i)
                if (obj.optBoolean("draft", false)) continue
                val tag = obj.optString("tag_name").takeIf { it.isNotBlank() } ?: continue
                if (tag == skipped) return@runCatching null
                if (!isNewerVersion(tag, currentVersionName)) continue

                val assets = obj.optJSONArray("assets") ?: continue
                var apkUrl: String? = null
                var apkName = ""
                var apkSize = -1L
                var shaUrl: String? = null
                for (j in 0 until assets.length()) {
                    val a = assets.getJSONObject(j)
                    val name = a.optString("name")
                    val url = a.optString("browser_download_url")
                    when {
                        name.endsWith(".apk", ignoreCase = true) && apkUrl == null -> {
                            apkUrl = url
                            apkName = name
                            apkSize = a.optLong("size", -1L)
                        }
                        name.endsWith(".apk.sha256", ignoreCase = true) && shaUrl == null -> {
                            shaUrl = url
                        }
                    }
                }
                if (apkUrl != null) {
                    return@runCatching ReleaseUpdateInfo(
                        tagName = tag,
                        title = obj.optString("name", "MirrorPull $tag"),
                        notes = obj.optString("body", ""),
                        apkUrl = apkUrl,
                        apkName = apkName,
                        apkSizeBytes = apkSize,
                        sha256Url = shaUrl,
                        htmlUrl = obj.optString("html_url", "https://github.com/sanwolverine/multi-link-downloader/releases/tag/$tag")
                    )
                }
            }
            null
        }
    }

    suspend fun downloadAndVerifyUpdate(
        context: Context,
        info: ReleaseUpdateInfo,
        onProgress: (Float) -> Unit
    ): Result<File> = withContext(Dispatchers.IO) {
        runCatching {
            val updatesDir = File(context.cacheDir, "updates").apply { mkdirs() }
            // Clear old APKs
            updatesDir.listFiles()?.forEach { runCatching { it.delete() } }
            val apkFile = File(updatesDir, info.apkName.ifBlank { "MirrorPull-${info.tagName}.apk" })

            val req = Request.Builder().url(info.apkUrl).build()
            client.newCall(req).execute().use { resp ->
                if (!resp.isSuccessful) error("Download failed: HTTP ${resp.code}")
                val body = resp.body ?: error("Empty APK body")
                val total = if (info.apkSizeBytes > 0) info.apkSizeBytes else body.contentLength()
                var done = 0L
                val buf = ByteArray(64 * 1024)
                apkFile.outputStream().use { out ->
                    body.byteStream().use { input ->
                        while (true) {
                            val r = input.read(buf)
                            if (r <= 0) break
                            out.write(buf, 0, r)
                            done += r
                            if (total > 0) onProgress((done.toFloat() / total).coerceIn(0f, 1f))
                        }
                    }
                }
            }

            // Optional SHA-256 verification against published .sha256 asset
            info.sha256Url?.let { shaUrl ->
                val expected = runCatching {
                    client.newCall(Request.Builder().url(shaUrl).build()).execute().use { resp ->
                        if (!resp.isSuccessful) null else resp.body?.string()
                    }
                }.getOrNull()?.let { ChecksumVerifier.parseSidecarContent(it, info.apkName)?.hex }
                if (!expected.isNullOrBlank()) {
                    val computed = ChecksumVerifier.computeFileHash(apkFile, HashAlgorithm.SHA256)
                    if (!computed.equals(expected, ignoreCase = true)) {
                        apkFile.delete()
                        error("APK SHA-256 verification failed!")
                    }
                }
            }

            // Refuse update if signed by a different publisher certificate
            if (!hasMatchingSignature(context, apkFile)) {
                apkFile.delete()
                error("Update APK signature does not match installed MirrorPull app.")
            }

            apkFile
        }
    }

    fun canInstallPackages(context: Context): Boolean =
        Build.VERSION.SDK_INT < Build.VERSION_CODES.O || context.packageManager.canRequestPackageInstalls()

    fun openInstallPermissionSettings(context: Context) {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val intent = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES).apply {
                data = Uri.parse("package:${context.packageName}")
                addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            runCatching { context.startActivity(intent) }
        }
    }

    fun launchInstaller(context: Context, apkFile: File) {
        val uri = FileProvider.getUriForFile(context, "${context.packageName}.fileprovider", apkFile)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        context.startActivity(intent)
    }

    private fun hasMatchingSignature(context: Context, apkFile: File): Boolean {
        val pm = context.packageManager
        val installed = getSignatureDigests(pm, context.packageName)
        val candidate = getArchiveSignatureDigests(pm, apkFile.absolutePath)
        if (installed.isEmpty() || candidate.isEmpty()) return true
        return installed.intersect(candidate).isNotEmpty()
    }

    @Suppress("DEPRECATION")
    private fun getSignatureDigests(pm: PackageManager, pkg: String): Set<String> = runCatching {
        val info: PackageInfo = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            pm.getPackageInfo(pkg, PackageManager.GET_SIGNATURES)
        }
        extractDigests(info)
    }.getOrDefault(emptySet())

    @Suppress("DEPRECATION")
    private fun getArchiveSignatureDigests(pm: PackageManager, apkPath: String): Set<String> = runCatching {
        val info: PackageInfo? = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNING_CERTIFICATES)
        } else {
            pm.getPackageArchiveInfo(apkPath, PackageManager.GET_SIGNATURES)
        }
        if (info == null) emptySet() else extractDigests(info)
    }.getOrDefault(emptySet())

    @Suppress("DEPRECATION")
    private fun extractDigests(info: PackageInfo): Set<String> {
        val sigs = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            info.signingInfo?.apkContentsSigners
        } else {
            info.signatures
        } ?: return emptySet()
        return sigs.map { sig ->
            MessageDigest.getInstance("SHA-256").digest(sig.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }.toSet()
    }

    /**
     * Semver comparator supporting prerelease tags like v1.0.0-beta.4 vs 1.0.0-beta.3 and 1.0.0 > 1.0.0-beta.9.
     */
    fun isNewerVersion(candidateTag: String, currentVersion: String): Boolean {
        val cand = parseVersion(candidateTag)
        val curr = parseVersion(currentVersion)
        for (i in 0 until 3) {
            if (cand.numbers[i] != curr.numbers[i]) return cand.numbers[i] > curr.numbers[i]
        }
        // Final release (no prerelease) is newer than any prerelease of same core version
        if (cand.preRank != curr.preRank) return cand.preRank > curr.preRank
        if (cand.preNum != curr.preNum) return cand.preNum > curr.preNum
        return false
    }

    private data class ParsedVersion(val numbers: List<Int>, val preRank: Int, val preNum: Int)

    private fun parseVersion(raw: String): ParsedVersion {
        val clean = raw.trim().removePrefix("v").removePrefix("V")
        val core = clean.substringBefore('-')
        val pre = if (clean.contains('-')) clean.substringAfter('-').lowercase() else ""
        val nums = core.split('.').mapNotNull { it.toIntOrNull() }.let { list ->
            listOf(list.getOrElse(0) { 0 }, list.getOrElse(1) { 0 }, list.getOrElse(2) { 0 })
        }
        val rank = when {
            pre.isBlank() -> 4
            pre.startsWith("rc") -> 3
            pre.startsWith("beta") -> 2
            pre.startsWith("alpha") -> 1
            else -> 0
        }
        val preNum = Regex("""(\d+)$""").find(pre)?.groupValues?.get(1)?.toIntOrNull() ?: 0
        return ParsedVersion(nums, rank, preNum)
    }
}
