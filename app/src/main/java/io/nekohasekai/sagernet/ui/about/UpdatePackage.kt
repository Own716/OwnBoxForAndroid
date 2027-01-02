// Copyright (C) 2025-2027 Own716 (OwnBoxForAndroid)
// Upstream: https://github.com/Own716/OwnBoxForAndroid

package io.nekohasekai.sagernet.ui.about

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInfo
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.content.pm.PackageInfoCompat
import java.io.File
import java.security.MessageDigest
import java.util.zip.ZipFile

/** Only discard this updater's cached APKs when Android has replaced OwnBox. */
class UpdateCleanup : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == Intent.ACTION_MY_PACKAGE_REPLACED) {
            UpdatePackage.directory(context).listFiles()?.forEach {
                if (it.isFile && it.extension == "apk") it.delete()
            }
        }
    }
}

internal object UpdatePackage {
    fun directory(context: Context) = File(context.cacheDir, "ownbox-updates")
    fun file(context: Context, release: UpdateRelease) = File(directory(context), release.name)

    // OwnBox publishes single-ABI APKs. An ARM64 phone may be running the 32-bit build.
    fun installedAbi(context: Context): String? {
        val app = context.applicationInfo
        return archiveAbi(listOfNotNull(app.sourceDir) + app.splitSourceDirs.orEmpty(), Build.SUPPORTED_ABIS.toList())
    }

    internal fun archiveAbi(paths: List<String>, supported: List<String>): String? = runCatching {
        paths.flatMap { path ->
            ZipFile(path).use { apk ->
                UpdateRelease.architectures.filter { apk.getEntry("lib/$it/libgojni.so") != null }
            }
        }.distinct().singleOrNull()?.takeIf { it in supported }
    }.getOrNull()

    fun sha256(file: File): String {
        val hash = MessageDigest.getInstance("SHA-256")
        file.inputStream().buffered().use { input ->
            val buffer = ByteArray(64 * 1024)
            while (true) {
                val count = input.read(buffer)
                if (count == -1) break
                hash.update(buffer, 0, count)
            }
        }
        return hash.digest().joinToString("") { "%02x".format(it) }
    }

    @Suppress("DEPRECATION")
    private fun signers(info: PackageInfo) = if (Build.VERSION.SDK_INT >= 28) {
        info.signingInfo?.apkContentsSigners?.toSet().orEmpty()
    } else info.signatures?.toSet().orEmpty()

    @Suppress("DEPRECATION")
    fun verified(context: Context, release: UpdateRelease, apk: File, expected: String): Boolean {
        if (!apk.isFile || apk.length() !in 1..UpdateRelease.MAX_BYTES ||
            release.size > 0 && apk.length() != release.size || sha256(apk) != expected ||
            release.digest.isNotEmpty() && !release.digest.equals(expected, true)) return false
        val pm = context.packageManager
        val flags = if (Build.VERSION.SDK_INT >= 28) PackageManager.GET_SIGNING_CERTIFICATES
                    else PackageManager.GET_SIGNATURES
        val local = pm.getPackageInfo(context.packageName, flags)
        val candidate = pm.getPackageArchiveInfo(apk.path, flags) ?: return false
        if (candidate.packageName != local.packageName || candidate.versionName != release.version ||
            PackageInfoCompat.getLongVersionCode(candidate) <= PackageInfoCompat.getLongVersionCode(local) ||
            signers(local).isEmpty() || signers(candidate) != signers(local)) return false
        return release.abi == installedAbi(context) &&
            release.abi == archiveAbi(listOf(apk.path), Build.SUPPORTED_ABIS.toList())
    }
}
