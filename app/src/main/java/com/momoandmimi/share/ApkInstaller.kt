package com.momoandmimi.share

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import android.os.Build
import android.provider.Settings
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.widget.Toast
import java.io.File

/** Installs a complete base+split APK set through Android's user-confirmed installer. */
fun installReceivedApk(context: Context, selectedFile: File) {
    if (!selectedFile.isFile || !selectedFile.name.endsWith(".apk", true)) return
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
        context.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:" + context.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        Toast.makeText(context, "Allow installs from this app, then tap Install again.", Toast.LENGTH_LONG).show()
        return
    }
    try {
        @Suppress("DEPRECATION")
        fun archive(file: File) = context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
        val selected = archive(selectedFile) ?: error("Android could not read this APK.")
        val packageName = selected.packageName
        val versionCode = if (Build.VERSION.SDK_INT >= 28) selected.longVersionCode else {
            @Suppress("DEPRECATION") selected.versionCode.toLong()
        }
        val candidates = (selectedFile.parentFile?.listFiles().orEmpty().filter {
            it.isFile && it.name.endsWith(".apk", true)
        }).mapNotNull { file ->
            runCatching { file to (archive(file) ?: return@mapNotNull null) }.getOrNull()
        }.filter { (_, info) ->
            val code = if (Build.VERSION.SDK_INT >= 28) info.longVersionCode else {
                @Suppress("DEPRECATION") info.versionCode.toLong()
            }
            info.packageName == packageName && code == versionCode
        }
        val base = candidates.firstOrNull { it.second.splitNames.isNullOrEmpty() }
            ?: error("The base APK is missing. Receive the complete app package first.")
        val splits: List<Pair<File, android.content.pm.PackageInfo>> = candidates.filter { !it.second.splitNames.isNullOrEmpty() }
            .distinctBy { it.second.splitNames?.firstOrNull() }
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(packageName)
        params.setSize((listOf(base) + splits).sumOf { it.first.length() })
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            val parts = listOf("base.apk" to base.first) + splits.map { pair ->
                (pair.second.splitNames?.firstOrNull() ?: error("Invalid split APK")) + ".apk" to pair.first
            }
            parts.forEach { (partName, file) ->
                file.inputStream().buffered(256 * 1024).use { input ->
                    session.openWrite(partName, 0, file.length()).use { output ->
                        input.copyTo(output, 256 * 1024)
                        session.fsync(output)
                    }
                }
            }
            val callback = Intent(context, InstallResultReceiver::class.java)
                .setAction(InstallResultReceiver.ACTION)
            val pending = PendingIntent.getBroadcast(context, sessionId, callback,
                PendingIntent.FLAG_UPDATE_CURRENT or
                    (if (Build.VERSION.SDK_INT >= 23) PendingIntent.FLAG_MUTABLE else 0))
            session.commit(pending.intentSender)
        }
    } catch (error: Exception) {
        Toast.makeText(context, error.localizedMessage ?: "Unable to start installation", Toast.LENGTH_LONG).show()
    }
}
