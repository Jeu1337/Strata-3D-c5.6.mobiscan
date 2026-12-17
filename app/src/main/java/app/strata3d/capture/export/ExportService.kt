package app.strata3d.capture.export

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import android.os.PowerManager
import android.util.Log
import androidx.core.content.ContextCompat
import app.strata3d.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.MainScope
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch

/**
 * Runs exports so they finish even when their screen closes or the app goes to the background (issue #7): the work
 * runs in an app-wide scope rather than the screen's, and [ExportService] keeps the app in the foreground (a
 * notification, a partial wake lock) while any export is running, so the system doesn't stop it half-way.
 */
object ExportJobs {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val _running = MutableStateFlow(0)
    /** Exports running now. */
    val running: StateFlow<Int> = _running.asStateFlow()

    /** Starts [block] in the background and returns its result; cancelling the caller's await doesn't stop it. */
    fun <T> start(context: Context, block: suspend CoroutineScope.() -> T): Deferred<T> {
        _running.update { it + 1 }   // before the service starts, so it sees this export
        ExportService.start(context.applicationContext)
        return scope.async {
            try { block() } finally { _running.update { it - 1 } }
        }
    }
}

/** The foreground service behind [ExportJobs]: holds the app in the foreground until no export is running. */
class ExportService : Service() {

    private var scope: CoroutineScope? = null
    private var wake: PowerManager.WakeLock? = null
    private var lastStartId = 0

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        try {
            val n = notification()
            if (Build.VERSION.SDK_INT >= 29) startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
            else startForeground(NOTIFICATION_ID, n)
        } catch (e: Exception) {
            // Not allowed now (for example started from the background): the export still runs, unprotected.
            Log.w(TAG, "could not start in the foreground", e)
            stopSelf()
            return START_NOT_STICKY
        }
        lastStartId = startId
        if (scope == null) {
            wake = (getSystemService(Context.POWER_SERVICE) as PowerManager)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "strata3d:export").apply { acquire(MAX_MS) }
            scope = MainScope().apply {
                launch {
                    // Stop once nothing runs; stopSelfResult refuses while a newer start is still to be delivered,
                    // so an export started just now keeps the service (and that start gets its startForeground).
                    while (true) {
                        ExportJobs.running.first { it == 0 }
                        if (stopSelfResult(lastStartId)) break
                        delay(200)
                    }
                }
            }
        }
        return START_NOT_STICKY
    }

    /** Android 15+: the time allowed for a data-sync service is used up; the export carries on unprotected. */
    override fun onTimeout(startId: Int, fgsType: Int) {
        Log.w(TAG, "foreground time limit reached")
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        scope?.cancel(); scope = null
        wake?.let { if (it.isHeld) it.release() }; wake = null
        super.onDestroy()
    }

    private fun notification(): Notification {
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CHANNEL) == null) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, getString(R.string.export_channel), NotificationManager.IMPORTANCE_LOW))
        }
        return Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat_recon)
            .setContentTitle(getString(R.string.export_notification))
            .setProgress(0, 0, true)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .build()
    }

    companion object {
        private const val TAG = "ExportService"
        private const val CHANNEL = "exports"
        private const val NOTIFICATION_ID = 3101
        /** Upper bound for the wake lock (a very large capture to a slow card). */
        private const val MAX_MS = 60 * 60 * 1000L

        fun start(context: Context) {
            try {
                ContextCompat.startForegroundService(context, Intent(context, ExportService::class.java))
            } catch (e: Exception) {
                // Android 12+ refuses from the background; the export still runs.
                Log.w(TAG, "could not start", e)
            }
        }
    }
}
