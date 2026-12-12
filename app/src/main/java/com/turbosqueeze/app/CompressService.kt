package com.turbosqueeze.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat

class CompressService : Service() {

    private var wake: PowerManager.WakeLock? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        ensureChannel(this)
        @Suppress("DEPRECATION")
        val wl = (getSystemService(Context.POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "TurboSqueeze:compress")
        wl.acquire(6 * 60 * 60 * 1000L) // up to 6h for batches, released on destroy
        wake = wl
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val pct = intent?.getIntExtra(EXTRA_PCT, 0) ?: 0
        val text = intent?.getStringExtra(EXTRA_TEXT) ?: "Working…"
        startForeground(NOTIF_ID, buildNotif(this, pct, text))
        return START_NOT_STICKY
    }

    override fun onDestroy() {
        try { wake?.release() } catch (_: Exception) {}
        wake = null
        super.onDestroy()
    }

    companion object {
        const val CH = "turbo_compress"
        const val NOTIF_ID = 41
        const val EXTRA_PCT = "pct"
        const val EXTRA_TEXT = "text"

        fun ensureChannel(ctx: Context) {
            if (Build.VERSION.SDK_INT >= 26) {
                val nm = ctx.getSystemService(NotificationManager::class.java)
                if (nm.getNotificationChannel(CH) == null) {
                    nm.createNotificationChannel(
                        NotificationChannel(CH, "Compression", NotificationManager.IMPORTANCE_LOW)
                    )
                }
            }
        }

        fun buildNotif(ctx: Context, pct: Int, text: String): Notification {
            ensureChannel(ctx)
            return NotificationCompat.Builder(ctx, CH)
                .setContentTitle("Turbo Squeeze — $pct%")
                .setContentText(text)
                .setSmallIcon(android.R.drawable.stat_sys_download)
                .setOnlyAlertOnce(true)
                .setOngoing(true)
                .setProgress(100, pct, pct <= 0)
                .build()
        }

        fun start(ctx: Context) {
            ensureChannel(ctx)
            val i = Intent(ctx, CompressService::class.java)
            try {
                if (Build.VERSION.SDK_INT >= 26) ctx.startForegroundService(i)
                else ctx.startService(i)
            } catch (_: Exception) {}
        }

        fun update(ctx: Context, pct: Int, text: String) {
            try {
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.notify(NOTIF_ID, buildNotif(ctx, pct, text))
            } catch (_: Exception) {}
        }

        fun stop(ctx: Context) {
            try { ctx.stopService(Intent(ctx, CompressService::class.java)) } catch (_: Exception) {}
            try {
                val nm = ctx.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager
                nm.cancel(NOTIF_ID)
            } catch (_: Exception) {}
        }
    }
}
