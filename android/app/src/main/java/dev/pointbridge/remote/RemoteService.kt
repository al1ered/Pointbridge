package dev.pointbridge.remote

import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.IBinder
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import dev.pointbridge.remote.net.Link
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.launch

/** Keeps the event stream open in the background so agent replies and finished runs can notify. */
class RemoteService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val app get() = application as PointbridgeApp

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == ACTION_STOP) {
            app.prefs.setBackground(false)
            stopSelf()
            return START_NOT_STICKY
        }
        show(app.remote.link.value, null)
        app.remote.hold(HOLDER)
        return START_STICKY
    }

    override fun onCreate() {
        super.onCreate()
        scope.launch {
            combine(app.remote.link, app.remote.snapshot) { link, snap -> link to snap?.project?.name }.collect { (link, project) ->
                if (link is Link.Unpaired || link is Link.Refused) stopSelf() else show(link, project)
            }
        }
    }

    private fun show(link: Link, project: String?) {
        val name = app.remote.pairing.value?.name ?: "your PC"
        val text = when (link) {
            is Link.Online -> "Connected to $name" + (project?.let { " ($it)" } ?: "")
            is Link.Connecting -> "Reconnecting to $name"
            else -> "Not connected"
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, RemoteService::class.java).setAction(ACTION_STOP), PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, PointbridgeApp.CHANNEL_CONNECTION)
            .setSmallIcon(R.drawable.ic_smartphone)
            .setContentTitle("Pointbridge")
            .setContentText(text)
            .setOngoing(true)
            .setSilent(true)
            .setContentIntent(open)
            .addAction(0, "Disconnect in background", stop)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 34) ServiceInfo.FOREGROUND_SERVICE_TYPE_REMOTE_MESSAGING else 0
        runCatching { ServiceCompat.startForeground(this, NOTIFICATION, notification, type) }
    }

    override fun onDestroy() {
        app.remote.release(HOLDER)
        scope.cancel()
        super.onDestroy()
    }

    companion object {
        const val HOLDER = "service"
        const val ACTION_STOP = "dev.pointbridge.remote.STOP"
        const val NOTIFICATION = 1
    }
}
