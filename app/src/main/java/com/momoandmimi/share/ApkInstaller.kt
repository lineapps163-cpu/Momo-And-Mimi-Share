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

/** Uses Android's normal PackageInstaller confirmation and signature validation. */
fun installReceivedApk(context: Context, file: File) {
    if (!file.isFile || !file.name.endsWith(".apk", true)) return
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && !context.packageManager.canRequestPackageInstalls()) {
        val settings = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES,
            Uri.parse("package:" + context.packageName)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        context.startActivity(settings)
        Toast.makeText(context, "Allow installs from this app, then tap Install again.", Toast.LENGTH_LONG).show()
        return
    }
    try {
        @Suppress("DEPRECATION")
        val info = context.packageManager.getPackageArchiveInfo(file.absolutePath, 0)
        require(info != null) { "Android could not read this APK." }
        require(info.applicationInfo?.splitName == null) {
            "This is a split APK. The base APK and every split part are required for installation."
        }
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(info.packageName)
        val sessionId = installer.createSession(params)
        installer.openSession(sessionId).use { session ->
            file.inputStream().buffered(256 * 1024).use { input ->
                session.openWrite("base.apk", 0, file.length()).use { output ->
                    input.copyTo(output, 256 * 1024)
                    session.fsync(output)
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
