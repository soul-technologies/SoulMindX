package com.soultechnologies.soulmindx.update
import com.soultechnologies.soulmindx.ui.i18n.tf
import com.soultechnologies.soulmindx.ui.i18n.t

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.jsonArray
import kotlinx.serialization.json.jsonObject
import kotlinx.serialization.json.jsonPrimitive
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * In-app updates from this app's own GitHub releases.
 *
 * Adapted from SoulMind 1.5/1.6, where the same flow is proven: ask GitHub for the latest
 * release, compare it with the installed version, download the APK, check that it is signed
 * with the same key as the installed app, then hand it to Android's own installer.
 *
 * The signing check is the part that matters most and the part that is easy to get wrong.
 * On Android 10 and later [PackageInfo.signatures] is null for an archive that is not
 * installed, so a naive check reads "no certificate" and calls every update a different key.
 * This reads the certificates through [PackageManager.GET_SIGNING_CERTIFICATES] and compares
 * the SHA-256 of the signing certificate of the downloaded file with the installed app's own,
 * which is the check that actually holds on that phone.
 */
class UpdateManager(private val context: Context) {

    sealed interface State {
        data object Idle : State
        data object Checking : State
        data object UpToDate : State
        data class Available(val release: Release) : State
        data class Downloading(val release: Release, val percent: Int) : State
        data class Ready(val release: Release, val file: File) : State
        data class Installing(val release: Release) : State
        data class Failed(val message: String) : State
    }

    data class Release(
        val tag: String,
        val name: String,
        val notes: String,
        val pageUrl: String,
        val apkUrl: String,
        val apkName: String,
        val apkBytes: Long,
    )

    private val client = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(60, TimeUnit.SECONDS)
        .build()

    private val json = Json { ignoreUnknownKeys = true }

    private val _state = MutableStateFlow<State>(State.Idle)
    val state: StateFlow<State> = _state.asStateFlow()

    /** The version the phone is running, shown next to the update row. */
    val installedVersion: String
        get() = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
        }.getOrDefault("")

    /** Ask GitHub for the newest release. [manual] checks report their outcome; quiet ones do not. */
    suspend fun check(manual: Boolean = true): State = withContext(Dispatchers.IO) {
        if (_state.value is State.Downloading || _state.value is State.Installing) return@withContext _state.value
        _state.value = State.Checking
        val release = runCatching { fetchLatest() }.getOrElse { error ->
            return@withContext finish(
                State.Failed(error.message ?: t("Could not reach GitHub. Check the connection and try again."))
            )
        }
        if (release == null) {
            return@withContext finish(State.Failed(t("No release with an APK was found on GitHub.")))
        }
        val current = installedVersion
        if (!isNewer(release.tag, current)) return@withContext finish(State.UpToDate)
        notifyAvailable(release)
        finish(State.Available(release))
    }

    /** Download the release APK into the app's own cache and check its signature. */
    suspend fun download(release: Release): State = withContext(Dispatchers.IO) {
        _state.value = State.Downloading(release, 0)
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        // Old downloads and dead partials used to pile up in the cache for good.
        runCatching {
            dir.listFiles()
                ?.filter { it.name != release.apkName && (it.name.endsWith(".part") || it.name.endsWith(".apk")) }
                ?.forEach { it.delete() }
        }
        val target = File(dir, release.apkName)
        val partial = File(dir, "${release.apkName}.part")
        runCatching {
            val request = Request.Builder().url(release.apkUrl).build()
            client.newCall(request).execute().use { response ->
                if (!response.isSuccessful) error(tf("GitHub answered %s for the download.", response.code))
                val body = response.body ?: error(t("GitHub sent an empty download."))
                val total = body.contentLength().takeIf { it > 0 } ?: release.apkBytes
                body.byteStream().use { input ->
                    partial.outputStream().use { output ->
                        val buffer = ByteArray(64 * 1024)
                        var copied = 0L
                        var lastPercent = -1
                        while (true) {
                            val read = input.read(buffer)
                            if (read <= 0) break
                            output.write(buffer, 0, read)
                            copied += read
                            val percent = if (total > 0) ((copied * 100) / total).toInt() else 0
                            if (percent != lastPercent) {
                                lastPercent = percent
                                _state.value = State.Downloading(release, percent)
                            }
                        }
                    }
                }
            }
            if (!partial.renameTo(target)) error(t("Could not keep the downloaded file."))
            val problem = signatureProblem(target)
            if (problem != null) {
                target.delete()
                error(problem)
            }
            _state.value = State.Ready(release, target)
            _state.value
        }.getOrElse { error ->
            partial.delete()
            _state.value = State.Failed(error.message ?: t("The download failed."))
            _state.value
        }
    }

    /**
     * Hand the checked APK to Android's installer. The app cannot install silently without a
     * privileged route, and this build has none, so the user sees the system's own prompt.
     */
    fun install(release: Release, file: File): State {
        val uri: Uri = runCatching {
            FileProvider.getUriForFile(context, "${context.packageName}.updates", file)
        }.getOrElse {
            _state.value = State.Failed(tf("Could not hand the file to the installer: %s", it.message))
            return _state.value
        }
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        return runCatching {
            context.startActivity(intent)
            _state.value = State.Installing(release)
            _state.value
        }.getOrElse {
            _state.value = State.Failed(
                t("Android refused to open the installer. Allow \"Install unknown apps\" for this app and try again.")
            )
            _state.value
        }
    }

    private fun finish(state: State): State {
        _state.value = state
        return state
    }

    private fun fetchLatest(): Release? {
        val request = Request.Builder()
            .url("https://api.github.com/repos/soul-technologies/SoulMindX/releases/latest")
            .header("Accept", "application/vnd.github+json")
            .build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) error(tf("GitHub answered %s.", response.code))
            val body = response.body?.string().orEmpty()
            val root = json.parseToJsonElement(body).jsonObject
            val tag = root["tag_name"]?.jsonPrimitive?.content ?: return null
            val assets = root["assets"]?.jsonArray ?: return null
            val apk = assets.map { it.jsonObject }.firstOrNull {
                it["name"]?.jsonPrimitive?.content?.endsWith(".apk", ignoreCase = true) == true
            } ?: return null
            return Release(
                tag = tag,
                name = root["name"]?.jsonPrimitive?.content ?: tag,
                notes = root["body"]?.jsonPrimitive?.content.orEmpty(),
                pageUrl = root["html_url"]?.jsonPrimitive?.content.orEmpty(),
                apkUrl = apk["browser_download_url"]?.jsonPrimitive?.content.orEmpty(),
                apkName = apk["name"]?.jsonPrimitive?.content ?: "SoulMindX.apk",
                apkBytes = apk["size"]?.jsonPrimitive?.content?.toLongOrNull() ?: 0L,
            )
        }
    }

    /**
     * Why the downloaded APK cannot replace this app, or null when it can. The two ways this
     * fails for real are a different signing key (Android would refuse the install anyway) and
     * a package name that is not this app.
     */
    private fun signatureProblem(file: File): String? {
        val manager = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            PackageManager.GET_SIGNING_CERTIFICATES
        } else {
            @Suppress("DEPRECATION")
            PackageManager.GET_SIGNATURES
        }
        val archive = runCatching { manager.getPackageArchiveInfo(file.absolutePath, flags) }.getOrNull()
            ?: return t("The downloaded file is not an installable app.")
        if (archive.packageName != context.packageName) {
            return tf("The download is a different app (%s), so it was discarded.", archive.packageName)
        }
        val installed = runCatching {
            manager.getPackageInfo(context.packageName, flags)
        }.getOrNull() ?: return t("Could not read this app's own signing key.")
        val mine = certDigests(installed).firstOrNull() ?: return t("This app reports no signing key.")
        val theirs = certDigests(archive).firstOrNull()
            ?: return t("The downloaded app reports no signing key.")
        if (mine != theirs) {
            return t("The update is signed with a different key, so Android would refuse it. " +
                "Nothing was installed; download the release from GitHub instead.")
        }
        return null
    }

    private fun certDigests(info: PackageInfo): List<String> {
        val signatures = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            val signing = info.signingInfo ?: return emptyList()
            if (signing.hasMultipleSigners()) signing.apkContentsSigners else signing.signingCertificateHistory
        } else {
            @Suppress("DEPRECATION")
            info.signatures
        }
        return signatures.orEmpty().map { signature ->
            MessageDigest.getInstance("SHA-256").digest(signature.toByteArray())
                .joinToString("") { "%02x".format(it) }
        }
    }

    private fun isNewer(tag: String, installed: String): Boolean {
        val remote = versionParts(tag)
        val local = versionParts(installed)
        for (index in 0 until maxOf(remote.size, local.size)) {
            val a = remote.getOrElse(index) { 0 }
            val b = local.getOrElse(index) { 0 }
            if (a != b) return a > b
        }
        return false
    }

    private fun versionParts(value: String): List<Int> =
        value.trim().removePrefix("v").split('.', '-', '+')
            .mapNotNull { it.toIntOrNull() }

    /** A quiet notice so an update is not only visible inside the app. */
    private fun notifyAvailable(release: Release) {
        val manager = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            manager.createNotificationChannel(
                NotificationChannel(CHANNEL, t("App updates"), NotificationManager.IMPORTANCE_DEFAULT)
            )
        }
        val open = context.packageManager.getLaunchIntentForPackage(context.packageName)
        val pending = open?.let {
            PendingIntent.getActivity(
                context, 0, it,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
            )
        }
        val notification = NotificationCompat.Builder(context, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle(tf("SoulMindX %s is available", release.tag))
            .setContentText(t("Open the app, then Settings, About, to install it."))
            .setAutoCancel(true)
            .setOnlyAlertOnce(true)
            .apply { if (pending != null) setContentIntent(pending) }
            .build()
        runCatching { manager.notify(NOTIFICATION_ID, notification) }
    }

    private companion object {
        const val CHANNEL = "app-updates"
        const val NOTIFICATION_ID = 4201
    }
}
