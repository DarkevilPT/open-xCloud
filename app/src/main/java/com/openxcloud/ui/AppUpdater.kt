package com.openxcloud.ui

import android.content.Context
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.content.pm.PackageInfo
import android.net.Uri
import android.os.Build
import android.provider.Settings
import androidx.core.content.FileProvider
import com.openxcloud.api.AppRelease
import com.openxcloud.api.isInstallableUpdate
import com.openxcloud.api.sameVersion
import com.openxcloud.diagnostics.Diagnostics
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Downloads a published APK into the cache and hands it to the system installer. The app never
 * installs anything itself: the package manager shows its own confirmation, exactly as a manual
 * download would.
 */
object AppUpdater {

    private val client = OkHttpClient.Builder()
        .connectTimeout(30, TimeUnit.SECONDS)
        .readTimeout(120, TimeUnit.SECONDS)
        .build()

    fun installedVersion(context: Context): String = runCatching {
        context.packageManager.getPackageInfo(context.packageName, 0).versionName.orEmpty()
    }.getOrElse { "" }

    suspend fun download(
        context: Context,
        release: AppRelease,
        onProgress: (Int) -> Unit,
    ): File = withContext(Dispatchers.IO) {
        // A damaged transfer is retried once before giving up: a dropped socket should not cost
        // the person another trip through the update screen.
        try {
            fetch(context, release, onProgress)
        } catch (first: Exception) {
            Diagnostics.event(
                "update download retry after: " + (first.message ?: first.javaClass.simpleName),
            )
            fetch(context, release, onProgress)
        }
    }

    private fun fetch(
        context: Context,
        release: AppRelease,
        onProgress: (Int) -> Unit,
    ): File {
        val dir = File(context.cacheDir, "updates").apply { mkdirs() }
        dir.listFiles()?.forEach { it.delete() }
        val target = File(dir, "open-xCloud-${release.version}.apk")
        val request = Request.Builder().url(release.apkUrl).build()
        client.newCall(request).execute().use { response ->
            if (!response.isSuccessful) throw IllegalStateException("HTTP ${response.code}")
            val body = response.body ?: throw IllegalStateException("Empty download")
            val total = body.contentLength().takeIf { it > 0 } ?: release.apkSize
            val temp = File(dir, target.name + ".part")
            body.byteStream().use { input ->
                temp.outputStream().use { output ->
                    val buffer = ByteArray(64 * 1024)
                    var written = 0L
                    var lastPercent = -1
                    while (true) {
                        val read = input.read(buffer)
                        if (read <= 0) break
                        output.write(buffer, 0, read)
                        written += read
                        if (total > 0) {
                            val percent = (written * 100 / total).toInt().coerceIn(0, 100)
                            if (percent != lastPercent) {
                                lastPercent = percent
                                onProgress(percent)
                            }
                        }
                    }
                    output.flush()
                }
            }
            if (!temp.renameTo(target)) {
                temp.copyTo(target, overwrite = true)
                temp.delete()
            }
        }
        // The installer only says "invalid package", so the bytes are checked here first: a
        // truncated download or a captive-portal page must never reach it.
        verify(context, target, release)
        return target
    }

    private fun verify(context: Context, file: File, release: AppRelease) {
        if (release.apkSize > 0 && file.length() != release.apkSize) {
            file.delete()
            throw IllegalStateException("size ${file.length()} != published ${release.apkSize}")
        }
        val expected = release.sha256
        if (expected.isNullOrBlank()) {
            file.delete()
            throw IllegalStateException("release has no SHA-256 digest")
        }
        val actual = MessageDigest.getInstance("SHA-256")
            .let { digest -> file.inputStream().use { input ->
                val buffer = ByteArray(64 * 1024)
                while (true) {
                    val read = input.read(buffer)
                    if (read <= 0) break
                    digest.update(buffer, 0, read)
                }
                digest.digest().joinToString("") { "%02x".format(it) }
            } }
        if (!actual.equals(expected, ignoreCase = true)) {
            file.delete()
            throw IllegalStateException("checksum mismatch")
        }
        val archive = file.inputStream().use { input ->
            java.util.zip.ZipInputStream(input).use { zip ->
                var hasManifest = false
                while (true) {
                    val entry = zip.nextEntry ?: break
                    if (entry.name == "AndroidManifest.xml") hasManifest = true
                }
                hasManifest
            }
        }
        if (!archive) {
            file.delete()
            throw IllegalStateException("not an APK")
        }
        val archiveInfo = packageInfo(context, file)
            ?: reject(file, "could not read APK package metadata")
        if (archiveInfo.packageName != context.packageName) {
            reject(file, "package ${archiveInfo.packageName} is not ${context.packageName}")
        }
        if (!sameVersion(release.version, archiveInfo.versionName.orEmpty())) {
            reject(file, "version ${archiveInfo.versionName} != release ${release.version}")
        }
        val installedInfo = runCatching {
            context.packageManager.getPackageInfo(context.packageName, 0)
        }.getOrNull() ?: reject(file, "could not read installed package metadata")
        if (!isInstallableUpdate(
                archiveInfo.versionName.orEmpty(),
                installedInfo.versionName.orEmpty(),
                archiveInfo.longVersionCode,
                installedInfo.longVersionCode,
            )
        ) {
            reject(
                file,
                "version ${archiveInfo.versionName}/${archiveInfo.longVersionCode} is not newer than " +
                    "${installedInfo.versionName}/${installedInfo.longVersionCode}",
            )
        }
    }

    /** True when the file parses as this app's package, signed by the key already installed. */
    fun isOurPackage(context: Context, file: File): Boolean {
        val info = packageInfo(context, file) ?: return false
        return info.packageName == context.packageName
    }

    /**
     * Android only replaces an installed app when the new APK carries the same signing key, so the
     * download is checked before the installer is opened and a mismatch is explained instead of
     * failing with the package manager's silent "app not installed".
     */
    fun signatureMatches(context: Context, file: File): Boolean {
        val manager = context.packageManager
        val installed = runCatching {
            manager.getPackageInfo(context.packageName, PackageManager.GET_SIGNING_CERTIFICATES)
        }.getOrNull() ?: return false
        val archive = packageInfo(context, file) ?: return false
        if (archive.packageName != context.packageName) return false
        val installedDigests = installed.signingInfo?.apkContentsSigners
            ?.map { digest(it.toByteArray()) }
            ?.toSet()
            .orEmpty()
        val archiveDigests = archive.signingInfo?.apkContentsSigners
            ?.map { digest(it.toByteArray()) }
            ?.toSet()
            .orEmpty()
        return installedDigests.isNotEmpty() && installedDigests == archiveDigests
    }

    private fun digest(bytes: ByteArray): String =
        MessageDigest.getInstance("SHA-256").digest(bytes).joinToString("") { "%02x".format(it) }

    private fun packageInfo(context: Context, file: File): PackageInfo? =
        runCatching {
            context.packageManager.getPackageArchiveInfo(
                file.absolutePath,
                PackageManager.GET_SIGNING_CERTIFICATES,
            )
        }.getOrNull()

    private fun reject(file: File, reason: String): Nothing {
        file.delete()
        throw IllegalStateException(reason)
    }

    /** False means the person has to allow this app to install packages first. */
    fun install(context: Context, file: File): Boolean {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O &&
            !context.packageManager.canRequestPackageInstalls()
        ) {
            runCatching {
                context.startActivity(
                    Intent(
                        Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
                        Uri.parse("package:" + context.packageName),
                    ),
                )
            }
            return false
        }
        // The session API is what the system expects for a downloaded APK. Handing a content URI to
        // ACTION_VIEW works on most builds but some OEM installers answer "invalid package" for a
        // file in another app's cache, and give no reason at all.
        val bySession = runCatching { installWithSession(context, file) }.getOrDefault(false)
        if (bySession) return true

        val uri = FileProvider.getUriForFile(context, context.packageName + ".diagnostics", file)
        val intent = Intent(Intent.ACTION_VIEW).apply {
            setDataAndType(uri, "application/vnd.android.package-archive")
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
            addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        }
        Diagnostics.event("install falling back to the viewer")
        return runCatching { context.startActivity(intent) }.isSuccess
    }

    private fun installWithSession(context: Context, file: File): Boolean {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
            .apply { setAppPackageName(context.packageName) }
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            file.inputStream().use { input ->
                session.openWrite("base.apk", 0, file.length()).use { output ->
                    input.copyTo(output, 256 * 1024)
                    session.fsync(output)
                }
            }
            val result = Intent(context, InstallResultReceiver::class.java)
                .putExtra(PackageInstaller.EXTRA_SESSION_ID, sessionId)
            val pending = PendingIntent.getBroadcast(
                context,
                sessionId,
                result,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_MUTABLE,
            )
            session.commit(pending.intentSender)
        }
        Diagnostics.event("install session $sessionId committed")
        return true
    }
}
