package com.momoandmimi.share

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.widget.Toast

class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action != ACTION) return
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        val message = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE).orEmpty()
        val text = when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirmation = intent.getParcelableExtra(Intent.EXTRA_INTENT) as? Intent
                confirmation?.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (confirmation != null) context.startActivity(confirmation)
                "Confirm installation in Android"
            }
            PackageInstaller.STATUS_SUCCESS -> "App installed"
            else -> message.ifBlank { "Installation did not complete" }
        }
        Toast.makeText(context, text, Toast.LENGTH_LONG).show()
    }
    companion object { const val ACTION = "com.momoandmimi.share.INSTALL_RESULT" }
}
