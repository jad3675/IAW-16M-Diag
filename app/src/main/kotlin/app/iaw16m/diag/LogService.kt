package app.iaw16m.diag

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager

/**
 * Exists only so Android leaves the app alone while a log is being recorded with the screen off
 * or another app in front. The recording itself runs in the view model.
 */
class LogService : Service() {
    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) { stopSelf(); return START_NOT_STICKY }
        val usb = intent.getBooleanExtra(EXTRA_USB, false)
        val location = intent.getBooleanExtra(EXTRA_LOCATION, false)
        runCatching {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            wake = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "m16diag:recording").apply { acquire(6 * 60 * 60 * 1000L) }
        }.onFailure { note("Wake lock not taken: ${it.message}") }
        runCatching {
            val nm = getSystemService(NotificationManager::class.java)
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Recording", NotificationManager.IMPORTANCE_LOW))
            val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            val n = Notification.Builder(this, CHANNEL)
                .setContentTitle("16M Diag is recording a log")
                .setSmallIcon(R.drawable.ic_stat_rec)
                .setContentIntent(open)
                .setOngoing(true)
                .build()
            if (Build.VERSION.SDK_INT >= 29) {
                var types = 0
                if (usb) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_CONNECTED_DEVICE
                if (location) types = types or ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
                // Android 14 refuses a foreground service with no type.
                if (types != 0) startForeground(1, n, types)
                else if (Build.VERSION.SDK_INT < 34) startForeground(1, n)
                else note("Recording will pause if the app leaves the screen")
            } else {
                startForeground(1, n)
            }
        }.onFailure { note("Could not keep the app in the foreground: ${it.message}. Keep the screen on while recording.") }
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        runCatching { wake?.takeIf { it.isHeld }?.release() }
        super.onDestroy()
    }

    private fun note(s: String) { onNote?.invoke(s) }

    companion object {
        const val EXTRA_USB = "usb"
        const val EXTRA_LOCATION = "location"
        private const val CHANNEL = "recording"
        @Volatile var onNote: ((String) -> Unit)? = null
    }
}
