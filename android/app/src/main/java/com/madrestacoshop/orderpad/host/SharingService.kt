package com.madrestacoshop.orderpad.host

import android.annotation.SuppressLint
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.IBinder
import android.os.PowerManager
import com.madrestacoshop.orderpad.MainActivity
import com.madrestacoshop.orderpad.R
import java.net.Inet4Address
import java.net.NetworkInterface

private const val CHANNEL = "sharing"
private const val NOTIFICATION = 1

/**
 * Keeps the app running while other tablets use this one as their station, also when it isn't on
 * screen. The station itself lives in the app, not here.
 */
class SharingService : Service() {
    private var awake: PowerManager.WakeLock? = null
    private var wifi: WifiManager.WifiLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    // Held for as long as others depend on this tablet, and let go in onDestroy.
    @SuppressLint("WakelockTimeout")
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE)
        if (awake == null) {
            awake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "orderpad:sharing").apply { acquire() }
            @Suppress("DEPRECATION") // The newer kind works only with the screen on.
            wifi = applicationContext.getSystemService(WifiManager::class.java)
                .createWifiLock(WifiManager.WIFI_MODE_FULL_HIGH_PERF, "orderpad:sharing").apply { acquire() }
        }
        // Without the app there is no station to keep running.
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        awake?.release()
        wifi?.release()
    }

    private fun notification(): Notification {
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "Serving other tablets", NotificationManager.IMPORTANCE_LOW),
        )
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_print)
            .setContentTitle("Other tablets can use this one")
            .setContentText("Their orders are saved and printed here. Keep it on.")
            .setContentIntent(open)
            .setOngoing(true)
            .build()
    }
}

class AndroidServing(private val context: Context) : Serving {
    private val service = Intent(context, SharingService::class.java)

    override fun start() {
        try {
            // Not startForegroundService: that ends the app if the service is stopped right away.
            context.startService(service)
        } catch (e: IllegalStateException) {
            // Not from the background. MainActivity asks again when it is on screen.
        }
    }

    override fun stop() {
        context.stopService(service)
    }

    /** On every network it is on, its own hotspot included, which Android doesn't list with the rest. */
    override fun addresses(): List<String> = try {
        NetworkInterface.getNetworkInterfaces().asSequence()
            .filter { it.isUp && !it.isLoopback && !it.isPointToPoint }
            .flatMap { it.inetAddresses.asSequence() }
            .filter { it is Inet4Address && it.isSiteLocalAddress }
            .mapNotNull { it.hostAddress }
            .toList()
    } catch (e: java.net.SocketException) {
        emptyList()
    }
}
