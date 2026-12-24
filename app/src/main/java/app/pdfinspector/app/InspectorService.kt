package app.pdfinspector.app

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import java.util.Locale
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import app.pdfinspector.R
import app.pdfinspector.ui.MainActivity

/**
 * Runs analysis/editing jobs in the background. Started as a normal service from the
 * visible app and promoted to the foreground directly via Service.startForeground
 * (dataSync), with a graceful fallback if the system refuses the foreground type.
 */
class InspectorService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var wake: PowerManager.WakeLock? = null
    private var foreground = false

    override fun onBind(intent: Intent?): IBinder? = null

    /** Resources in the app language (services do not follow the per-app locale on Android 11/12). */
    private fun loc(): Context = try { Localized.context(this, JobManager.settings.language) } catch (_: Exception) { this }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) { JobManager.cancel(); return START_NOT_STICKY }
        goForeground()
        if (JobManager.pending == null) { stopSelfSafely(); return START_NOT_STICKY }
        wake = (getSystemService(Context.POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "PdfInspector:job").apply { setReferenceCounted(false); acquire(6 * 3600_000L) }
        val ticker = scope.launch {
            while (isActive) { delay(700); update() }
        }
        scope.launch {
            try { JobManager.runPending() } finally {
                ticker.cancel()
                stopSelfSafely()
            }
        }
        return START_NOT_STICKY
    }

    private fun goForeground() {
        if (foreground) return
        val n = build(loc().getString(R.string.ui_notif_starting), 0, true)
        try {
            startForeground(NOTIF_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            foreground = true
            DebugLog.d("Foreground service started (dataSync)")
        } catch (e: Exception) {
            DebugLog.e("Foreground not allowed – continuing without foreground", e)
        }
    }

    private fun update() {
        val p = JobManager.progress.value
        if (!p.running) return
        val pct = (p.fraction * 100).toInt()
        val l = loc()
        val elapsed = l.getString(R.string.ui_elapsed) + " " + fmtDuration(System.currentTimeMillis() - p.startedAt)
        val remaining = l.getString(R.string.ui_remaining) + " " + (p.etaMs?.let { fmtDuration(it) } ?: "…")
        val text = listOfNotNull("$pct %", elapsed, remaining).joinToString(" · ")
        try { (getSystemService(NOTIFICATION_SERVICE) as NotificationManager).notify(NOTIF_ID, build(text, pct, false)) } catch (_: Exception) {}
    }

    private fun build(text: String, pct: Int, indeterminate: Boolean): Notification {
        ensureChannel(this)
        val l = loc()
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, InspectorService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_inspect)
            .setContentTitle(l.getString(R.string.app_name))
            .setContentText(text)
            .apply { JobManager.progress.value.file?.let { f -> setSubText(f) } }
            .setOnlyAlertOnce(true).setOngoing(true)
            .setProgress(100, pct, indeterminate)
            .setContentIntent(open)
            .addAction(0, l.getString(R.string.ui_stop), stop)
            .build()
    }

    override fun onTimeout(startId: Int, fgsType: Int) {
        JobManager.stopForTimeLimit()
        stopSelfSafely()
    }

    private fun stopSelfSafely() {
        try { wake?.release() } catch (_: Exception) {}
        try { if (foreground) stopForeground(STOP_FOREGROUND_REMOVE) } catch (_: Exception) {}
        foreground = false
        stopSelf()
    }

    override fun onDestroy() { scope.cancel(); try { wake?.release() } catch (_: Exception) {}; super.onDestroy() }

    companion object {
        const val CHANNEL = "jobs"
        const val NOTIF_ID = 1001
        const val ACTION_STOP = "app.pdfinspector.STOP"

        /** The name follows the language of the app, also after a change. */
        fun ensureChannel(ctx: Context) {
            val nm = ctx.getSystemService(NOTIFICATION_SERVICE) as NotificationManager
            val name = Localized.context(ctx, JobManager.settings.language).getString(R.string.ui_notif_channel)
            if (nm.getNotificationChannel(CHANNEL)?.name?.toString() != name)
                nm.createNotificationChannel(NotificationChannel(CHANNEL, name, NotificationManager.IMPORTANCE_LOW))
        }

        fun fmtDuration(ms: Long): String {
            val s = ms / 1000
            return if (s >= 3600) "%d:%02d:%02d".format(Locale.ROOT, s / 3600, (s % 3600) / 60, s % 60) else "%d:%02d".format(Locale.ROOT, s / 60, s % 60)
        }
    }
}
