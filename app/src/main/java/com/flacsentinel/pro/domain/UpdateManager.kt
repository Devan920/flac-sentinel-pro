package com.flacsentinel.pro.domain

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.core.content.FileProvider
import com.flacsentinel.pro.BuildConfig
import com.flacsentinel.pro.core.model.OtaReleaseInfo
import com.flacsentinel.pro.core.model.OtaUpdateState
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.io.FileOutputStream
import java.util.concurrent.TimeUnit

@Serializable
data class GitHubAssetDto(
    val name: String = "",
    val size: Long = 0L,
    @SerialName("browser_download_url") val browserDownloadUrl: String = "",
    @SerialName("content_type") val contentType: String = ""
)

@Serializable
data class GitHubReleaseDto(
    @SerialName("tag_name") val tagName: String = "",
    val name: String = "",
    val body: String = "",
    val draft: Boolean = false,
    val prerelease: Boolean = false,
    @SerialName("published_at") val publishedAt: String = "",
    val assets: List<GitHubAssetDto> = emptyList()
)

object GitHubOtaParser {

    private val json = Json {
        ignoreUnknownKeys = true
        coerceInputValues = true
    }

    fun normalizeVersionString(rawVersion: String): String {
        return rawVersion.trim()
            .removePrefix("v")
            .removePrefix("V")
            .substringBefore('+')
            .substringBefore('-')
            .trim()
    }

    fun parseNumericComponents(rawVersion: String): List<Int> {
        val clean = normalizeVersionString(rawVersion)
        if (clean.isBlank()) return emptyList()
        return clean.split('.').map { part ->
            part.takeWhile { it.isDigit() }.toIntOrNull() ?: 0
        }
    }

    /**
     * Returns true strictly when [remoteTagOrVersion] represents a newer numeric version than [currentVersion].
     */
    fun isNewerVersion(remoteTagOrVersion: String, currentVersion: String): Boolean {
        val remoteParts = parseNumericComponents(remoteTagOrVersion)
        val currentParts = parseNumericComponents(currentVersion)
        if (remoteParts.isEmpty()) return false
        val len = maxOf(remoteParts.size, currentParts.size)
        for (i in 0 until len) {
            val r = remoteParts.getOrElse(i) { 0 }
            val c = currentParts.getOrElse(i) { 0 }
            if (r > c) return true
            if (r < c) return false
        }
        return false
    }

    fun selectBestApkAsset(assets: List<GitHubAssetDto>): GitHubAssetDto? {
        val apks = assets.filter {
            it.name.endsWith(".apk", ignoreCase = true) && it.browserDownloadUrl.isNotBlank()
        }
        if (apks.isEmpty()) return null
        return apks.maxByOrNull { asset ->
            var score = 0
            val lower = asset.name.lowercase()
            if (!lower.contains("unsigned")) score += 100
            if (lower.contains("release")) score += 40
            if (lower.contains("arm64")) score += 10
            if (lower.contains("universal") || !lower.contains("debug")) score += 15
            score
        }
    }

    fun parseLatestRelease(jsonBody: String): OtaReleaseInfo? {
        return runCatching {
            val dto = json.decodeFromString(GitHubReleaseDto.serializer(), jsonBody)
            if (dto.draft || dto.tagName.isBlank()) return null
            val apk = selectBestApkAsset(dto.assets) ?: return null
            OtaReleaseInfo(
                tagName = dto.tagName.trim(),
                versionName = normalizeVersionString(dto.tagName).ifBlank { dto.tagName.trim() },
                releaseTitle = dto.name.ifBlank { "Release ${dto.tagName}" },
                releaseNotes = dto.body.trim(),
                downloadUrl = apk.browserDownloadUrl.trim(),
                apkFileName = apk.name.trim(),
                apkSizeBytes = apk.size.coerceAtLeast(0L),
                publishedAt = dto.publishedAt.trim()
            )
        }.getOrNull()
    }
}

class UpdateManager(
    context: Context,
    private val settingsController: SettingsController
) : UpdateController {

    private val appContext = context.applicationContext
    private val opMutex = Mutex()
    private val updatesDir: File by lazy {
        File(appContext.cacheDir, "updates").apply { mkdirs() }
    }

    private val httpClient = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .followRedirects(true)
        .build()

    private val _state = MutableStateFlow<OtaUpdateState>(OtaUpdateState.Idle)
    override val state: StateFlow<OtaUpdateState> = _state.asStateFlow()

    private var lastDownloadedRelease: OtaReleaseInfo? = null

    override suspend fun checkForUpdates(silent: Boolean) {
        if (!opMutex.tryLock()) return
        try {
            if (!silent) {
                _state.value = OtaUpdateState.Checking
            }

            val settings = settingsController.settings.value
            val owner = settings.otaOwner.trim().ifBlank { BuildConfig.GITHUB_OWNER }
            val repo = settings.otaRepo.trim().ifBlank { BuildConfig.GITHUB_REPO }
            val apiUrl = "https://api.github.com/repos/$owner/$repo/releases/latest"

            val result = withContext(Dispatchers.IO) {
                runCatching {
                    val req = Request.Builder()
                        .url(apiUrl)
                        .header("Accept", "application/vnd.github+json")
                        .header("User-Agent", "FlacSentinelPro/${BuildConfig.VERSION_NAME}")
                        .get()
                        .build()

                    httpClient.newCall(req).execute().use { resp ->
                        val code = resp.code
                        val body = resp.body?.string().orEmpty()
                        if (code == 404) {
                            return@runCatching CheckOutcome.NoReleases(owner, repo)
                        }
                        if (!resp.isSuccessful) {
                            return@runCatching CheckOutcome.HttpFailure(code)
                        }
                        val release = GitHubOtaParser.parseLatestRelease(body)
                            ?: return@runCatching CheckOutcome.MissingApkAsset
                        CheckOutcome.Parsed(release)
                    }
                }
            }

            result.fold(
                onSuccess = { outcome ->
                    when (outcome) {
                        is CheckOutcome.NoReleases -> {
                            _state.value = if (silent) {
                                OtaUpdateState.Idle
                            } else {
                                OtaUpdateState.Error("No published releases found for ${outcome.owner}/${outcome.repo}")
                            }
                        }

                        is CheckOutcome.HttpFailure -> {
                            _state.value = if (silent) {
                                OtaUpdateState.Idle
                            } else {
                                OtaUpdateState.Error("GitHub check failed (HTTP ${outcome.code})")
                            }
                        }

                        CheckOutcome.MissingApkAsset -> {
                            _state.value = if (silent) {
                                OtaUpdateState.Idle
                            } else {
                                OtaUpdateState.Error("Latest GitHub release has no installable .apk asset")
                            }
                        }

                        is CheckOutcome.Parsed -> {
                            val release = outcome.release
                            if (GitHubOtaParser.isNewerVersion(release.versionName, BuildConfig.VERSION_NAME)) {
                                _state.value = OtaUpdateState.UpdateAvailable(release)
                            } else {
                                _state.value = if (silent) {
                                    OtaUpdateState.Idle
                                } else {
                                    OtaUpdateState.UpToDate(BuildConfig.VERSION_NAME)
                                }
                            }
                        }
                    }
                },
                onFailure = { err ->
                    _state.value = if (silent) {
                        OtaUpdateState.Idle
                    } else {
                        OtaUpdateState.Error(err.localizedMessage ?: "Unable to reach GitHub Releases")
                    }
                }
            )
        } finally {
            opMutex.unlock()
        }
    }

    override suspend fun downloadAndInstallUpdate(release: OtaReleaseInfo) {
        if (!opMutex.tryLock()) return
        try {
            lastDownloadedRelease = release
            _state.value = OtaUpdateState.Downloading(
                release = release,
                progressPercent = 0,
                downloadedBytes = 0L,
                totalBytes = release.apkSizeBytes
            )

            val downloadResult = withContext(Dispatchers.IO) {
                runCatching {
                    updatesDir.mkdirs()
                    updatesDir.listFiles()?.forEach { existing ->
                        runCatching { existing.delete() }
                    }

                    val safeName = release.apkFileName
                        .replace(Regex("[^A-Za-z0-9._-]"), "_")
                        .let { if (it.endsWith(".apk", ignoreCase = true)) it else "$it.apk" }
                    val partFile = File(updatesDir, "$safeName.part")
                    val finalFile = File(updatesDir, safeName)

                    val req = Request.Builder()
                        .url(release.downloadUrl)
                        .header("User-Agent", "FlacSentinelPro/${BuildConfig.VERSION_NAME}")
                        .get()
                        .build()

                    httpClient.newCall(req).execute().use { resp ->
                        if (!resp.isSuccessful) {
                            error("APK download failed (HTTP ${resp.code})")
                        }
                        val body = resp.body ?: error("Empty response body while downloading APK")
                        val totalBytes = body.contentLength().takeIf { it > 0L } ?: release.apkSizeBytes
                        var downloaded = 0L
                        var lastReportedPct = -1

                        body.byteStream().use { input ->
                            FileOutputStream(partFile).use { output ->
                                val buf = ByteArray(16 * 1024)
                                while (true) {
                                    val read = input.read(buf)
                                    if (read < 0) break
                                    if (read == 0) continue
                                    output.write(buf, 0, read)
                                    downloaded += read

                                    val pct = if (totalBytes > 0L) {
                                        ((downloaded * 100L) / totalBytes).toInt().coerceIn(0, 100)
                                    } else {
                                        0
                                    }
                                    if (pct != lastReportedPct) {
                                        lastReportedPct = pct
                                        _state.value = OtaUpdateState.Downloading(
                                            release = release,
                                            progressPercent = pct,
                                            downloadedBytes = downloaded,
                                            totalBytes = totalBytes
                                        )
                                    }
                                }
                                output.flush()
                            }
                        }

                        if (finalFile.exists()) finalFile.delete()
                        if (!partFile.renameTo(finalFile) || finalFile.length() <= 0L) {
                            error("Failed saving downloaded APK to ${finalFile.absolutePath}")
                        }
                        finalFile
                    }
                }
            }

            downloadResult.fold(
                onSuccess = { apkFile ->
                    launchInstallWithState(apkFile, release)
                },
                onFailure = { err ->
                    _state.value = OtaUpdateState.Error(
                        err.localizedMessage ?: "Failed to download APK update"
                    )
                }
            )
        } finally {
            opMutex.unlock()
        }
    }

    override fun triggerInstall(apkPath: String): Boolean {
        val file = File(apkPath)
        if (!file.exists() || file.length() <= 0L) {
            _state.value = OtaUpdateState.Error("Downloaded update APK missing; please re-download.")
            return false
        }
        val release = lastDownloadedRelease ?: OtaReleaseInfo(
            tagName = "update",
            versionName = "update",
            releaseTitle = "FLAC Sentinel Pro Update",
            releaseNotes = "",
            downloadUrl = "",
            apkFileName = file.name,
            apkSizeBytes = file.length(),
            publishedAt = ""
        )
        return launchInstallWithState(file, release)
    }

    private fun launchInstallWithState(apkFile: File, release: OtaReleaseInfo): Boolean {
        val canInstall = runCatching {
            appContext.packageManager.canRequestPackageInstalls()
        }.getOrDefault(false)

        if (!canInstall) {
            _state.value = OtaUpdateState.ReadyToInstall(
                release = release,
                apkPath = apkFile.absolutePath,
                needsInstallPermission = true
            )
            runCatching {
                val permIntent = Intent(
                    Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                    Uri.parse("package:${appContext.packageName}")
                ).apply {
                    addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                }
                appContext.startActivity(permIntent)
            }
            return false
        }

        _state.value = OtaUpdateState.ReadyToInstall(
            release = release,
            apkPath = apkFile.absolutePath,
            needsInstallPermission = false
        )

        return runCatching {
            val contentUri = FileProvider.getUriForFile(
                appContext,
                "${BuildConfig.APPLICATION_ID}.fileprovider",
                apkFile
            )
            val installIntent = Intent(Intent.ACTION_VIEW).apply {
                setDataAndType(contentUri, "application/vnd.android.package-archive")
                addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
            }
            appContext.startActivity(installIntent)
            true
        }.getOrElse { err ->
            _state.value = OtaUpdateState.Error(
                err.localizedMessage ?: "Failed launching Android package installer"
            )
            false
        }
    }

    override fun dismissPrompt() {
        _state.value = OtaUpdateState.Idle
    }

    private sealed interface CheckOutcome {
        data class NoReleases(val owner: String, val repo: String) : CheckOutcome
        data class HttpFailure(val code: Int) : CheckOutcome
        data object MissingApkAsset : CheckOutcome
        data class Parsed(val release: OtaReleaseInfo) : CheckOutcome
    }
}
