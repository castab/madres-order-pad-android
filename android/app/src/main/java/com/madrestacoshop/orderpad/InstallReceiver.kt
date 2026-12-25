package com.madrestacoshop.orderpad

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import androidx.core.content.IntentCompat

/** Hears from Android how installing a newer version is going. */
class InstallReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val problem = when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                val confirm = IntentCompat.getParcelableExtra(intent, Intent.EXTRA_INTENT, Intent::class.java)
                if (confirm != null) context.startActivity(confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return
            }
            // The app has been replaced; there is nothing left to say.
            PackageInstaller.STATUS_SUCCESS -> return
            PackageInstaller.STATUS_FAILURE_ABORTED -> null
            PackageInstaller.STATUS_FAILURE_STORAGE -> "There isn't enough space on the tablet."
            PackageInstaller.STATUS_FAILURE_INVALID -> "The package is damaged. Update the station again."
            PackageInstaller.STATUS_FAILURE_CONFLICT -> "It was built with a different key. Install it by cable."
            else -> "Android refused it."
        }
        (context.applicationContext as OrderPadApp).station.updateNotInstalled(problem)
    }
}
