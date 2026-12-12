package net.calibredroid.platform

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.wifi.WifiManager
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import net.calibredroid.CalibredroidApplication
import net.calibredroid.MainActivity

/**
 * Keeps the built-in content server running while the app is in the
 * background, with a notification that shows the address and a Stop action.
 */
class ServerService : Service() {

    private var wifiLock: WifiManager.WifiLock? = null
    private val controller get() = (application as CalibredroidApplication).container.server

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            stopSelf()
            return START_NOT_STICKY
        }
        createChannel()
        // Must be in the foreground within seconds of startForegroundService().
        ServiceCompat.startForeground(
            this, NOTIFICATION_ID, notification("Starting…"),
            if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE else 0,
        )
        acquireWifiLock()
        controller.onServerThread {
            try {
                val state = controller.startServer()
                val text = state.urls.firstOrNull()?.let { "Sharing at $it" } ?: "Sharing (connect to Wi-Fi to reach it)"
                getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(text))
            } catch (e: Exception) {
                stopSelf()
            }
        }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        // Closing the sockets and waiting for open connections must not block the main thread.
        val lock = wifiLock
        wifiLock = null
        controller.onServerThread {
            controller.stopServer()
            lock?.takeIf { it.isHeld }?.release()
        }
        super.onDestroy()
    }

    private fun acquireWifiLock() {
        if (wifiLock != null) return
        val wifi = applicationContext.getSystemService(Context.WIFI_SERVICE) as WifiManager
        @Suppress("DEPRECATION")
        val mode = if (Build.VERSION.SDK_INT >= 29) WifiManager.WIFI_MODE_FULL_LOW_LATENCY else WifiManager.WIFI_MODE_FULL_HIGH_PERF
        wifiLock = wifi.createWifiLock(mode, "calibredroid:server").apply { setReferenceCounted(false); acquire() }
    }

    private fun createChannel() {
        val channel = NotificationChannel(CHANNEL_ID, "Library sharing", NotificationManager.IMPORTANCE_LOW)
        channel.description = "Shown while the library is shared on the network"
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    private fun notification(text: String): Notification {
        val open = PendingIntent.getActivity(
            this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE,
        )
        val stop = PendingIntent.getService(
            this, 1, Intent(this, ServerService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE,
        )
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.stat_sys_upload_done)
            .setContentTitle("Calibredroid library is shared")
            .setContentText(text)
            .setContentIntent(open)
            .setOngoing(true)
            .addAction(0, "Stop", stop)
            .build()
    }

    companion object {
        private const val CHANNEL_ID = "server"
        private const val NOTIFICATION_ID = 1
        private const val ACTION_STOP = "net.calibredroid.STOP_SERVER"
    }
}
