package com.madrestacoshop.orderpad.station

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.os.Build
import android.provider.Settings
import androidx.core.net.toUri
import com.madrestacoshop.orderpad.BuildConfig
import com.madrestacoshop.orderpad.InstallReceiver
import java.io.File

/** Puts a newer version of this app in place of the one running. */
interface AppInstaller {
    /** The version that is running. */
    val versionCode: Int

    /** Where a package is downloaded to before it is installed. */
    val download: File

    /** Whether Android lets this app install packages. */
    fun allowed(): Boolean

    /** Opens the switch that lets it. */
    fun askToAllow()

    /**
     * Hands [download] to Android, which asks the person before replacing the app. Returns
     * before they answer; [com.madrestacoshop.orderpad.InstallReceiver] hears how it went.
     */
    fun install()
}

class AndroidInstaller(private val context: Context) : AppInstaller {
    override val versionCode = BuildConfig.VERSION_CODE
    override val download = File(context.cacheDir, "update.apk")

    override fun allowed() = context.packageManager.canRequestPackageInstalls()

    override fun askToAllow() {
        val own = "package:${context.packageName}".toUri()
        context.startActivity(
            Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, own).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
    }

    override fun install() {
        val installer = context.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        // Android refuses anything but a newer version of this app, signed with the same key.
        params.setAppPackageName(context.packageName)
        val id = installer.createSession(params)
        try {
            installer.openSession(id).use { session ->
                session.openWrite("app", 0, download.length()).use { out ->
                    download.inputStream().use { it.copyTo(out) }
                    session.fsync(out)
                }
                // Android fills in the answer, so the intent must be open to change.
                val mutable = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) PendingIntent.FLAG_MUTABLE else 0
                val answer = PendingIntent.getBroadcast(
                    context,
                    id,
                    Intent(context, InstallReceiver::class.java),
                    PendingIntent.FLAG_UPDATE_CURRENT or mutable,
                )
                session.commit(answer.intentSender)
            }
        } catch (e: Exception) {
            installer.abandonSession(id)
            throw e
        }
        download.delete()
    }
}
