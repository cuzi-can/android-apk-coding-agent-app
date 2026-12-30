package dev.pocketagent

import android.app.Application
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch

/** Keeps the app alive while Claude works in the background, and says when it needs the user. */
class AgentService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val app = application as App
        ServiceCompat.startForeground(this, WORKING, notification(app, WORK_CHANNEL, "Working"),
            if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0)
        val manager = getSystemService(NotificationManager::class.java)
        scope.launch {
            app.agent.state.map { it.approval }.distinctUntilChanged().collect { approval ->
                if (approval != null && !app.visible) manager.notify(ATTENTION, notification(app, ALERT_CHANNEL, "Claude needs your approval to continue"))
                else manager.cancel(ATTENTION)
            }
        }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // The run may have finished before the service came up.
        if (!(application as App).agent.state.value.running) stopSelf()
        return START_NOT_STICKY
    }

    override fun onTimeout(startId: Int, fgsType: Int) = stopSelf()

    override fun onDestroy() {
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        private const val WORKING = 1
        private const val ATTENTION = 2
        private const val WORK_CHANNEL = "working"
        private const val ALERT_CHANNEL = "attention"

        fun start(app: Application) {
            val manager = app.getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(NotificationChannel(WORK_CHANNEL, "Working in the background", NotificationManager.IMPORTANCE_LOW))
            manager.createNotificationChannel(NotificationChannel(ALERT_CHANNEL, "Approvals and finished tasks", NotificationManager.IMPORTANCE_HIGH))
            // Refused only when started from the background; the run then simply continues without protection.
            runCatching { app.startForegroundService(Intent(app, AgentService::class.java)) }
        }

        fun stop(app: Application) {
            // Through startService rather than stopService: stopping before startForeground() has run would crash the app.
            runCatching { app.startService(Intent(app, AgentService::class.java)) }
            if (!(app as App).visible) {
                app.getSystemService(NotificationManager::class.java).notify(ATTENTION, notification(app, ALERT_CHANNEL, "Claude has finished"))
            }
        }

        private fun notification(app: Application, channel: String, text: String): Notification {
            val open = PendingIntent.getActivity(app, 0, Intent(app, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
            return NotificationCompat.Builder(app, channel)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle(app.getString(R.string.app_name))
                .setContentText(text)
                .setContentIntent(open)
                .setAutoCancel(channel == ALERT_CHANNEL)
                .setOngoing(channel == WORK_CHANNEL)
                .build()
        }
    }
}
