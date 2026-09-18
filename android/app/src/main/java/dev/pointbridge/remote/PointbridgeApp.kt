package dev.pointbridge.remote

import android.app.Application
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.core.app.NotificationManagerCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.ProcessLifecycleOwner
import dev.pointbridge.remote.net.Link
import dev.pointbridge.remote.net.Remote
import dev.pointbridge.remote.net.RemoteEvent
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch

class PointbridgeApp : Application() {
    lateinit var remote: Remote
        private set
    lateinit var prefs: Prefs
        private set

    /** The chat the user has open in the foreground, so its messages don't notify. */
    @Volatile var openChat: String? = null

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

    override fun onCreate() {
        super.onCreate()
        instance = this
        recordCrashes()
        remote = Remote(this)
        prefs = Prefs(this)
        channels()
        scope.launch { remote.events.collect(::notify) }
    }

    /** Writes any crash to a file so the next launch can show it with a Copy button. */
    private fun recordCrashes() {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, e ->
            runCatching {
                java.io.File(filesDir, CRASH_FILE).writeText(buildString {
                    appendLine("Pointbridge ${BuildConfig.VERSION_NAME} (${BuildConfig.VERSION_CODE})")
                    appendLine("Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT}), ${Build.MANUFACTURER} ${Build.MODEL}")
                    appendLine("Thread ${thread.name}, ${java.time.Instant.now()}")
                    append(e.stackTraceToString())
                })
            }
            previous?.uncaughtException(thread, e)
        }
    }

    /** The last crash's report, once: reading it removes the file. */
    fun takeCrashReport(): String? {
        val file = java.io.File(filesDir, CRASH_FILE)
        if (!file.exists()) return null
        return runCatching { file.readText() }.getOrNull().also { file.delete() }
    }

    private fun channels() {
        val nm = getSystemService(NotificationManager::class.java)
        nm.createNotificationChannels(listOf(
            NotificationChannel(CHANNEL_MESSAGES, "Agent messages", NotificationManager.IMPORTANCE_HIGH).apply { description = "Replies and reports from your agents" },
            NotificationChannel(CHANNEL_RUNS, "Runs", NotificationManager.IMPORTANCE_DEFAULT).apply { description = "When a team run starts or finishes" },
            NotificationChannel(CHANNEL_CONNECTION, "Connection", NotificationManager.IMPORTANCE_MIN).apply { description = "Shown while the app stays connected in the background"; setShowBadge(false) },
        ))
    }

    private fun notify(event: RemoteEvent) {
        if (Build.VERSION.SDK_INT >= 33 && ContextCompat.checkSelfPermission(this, android.Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) return
        // A question that closed takes its notification with it, whether or not new ones may be posted.
        if (event is RemoteEvent.QuestionEnded) {
            runCatching { NotificationManagerCompat.from(this).cancel(questionNotification(event.id)) }
            return
        }
        if (!prefs.notifications.value) return
        val foreground = ProcessLifecycleOwner.get().lifecycle.currentState.isAtLeast(Lifecycle.State.STARTED)
        val nm = NotificationManagerCompat.from(this)
        val snap = remote.snapshot.value
        when (event) {
            is RemoteEvent.Messages -> {
                if (foreground) return
                val fromAgents = event.messages.filter { it.author != "user" && !it.service }
                if (fromAgents.isEmpty()) return
                val title = snap?.chats?.firstOrNull { it.key == event.key }?.title ?: "Pointbridge"
                val group = event.key.startsWith("bubble:")
                val style = NotificationCompat.InboxStyle()
                fromAgents.takeLast(5).forEach { style.addLine(line(it.authorName, it, group)) }
                val last = fromAgents.last()
                val notification = NotificationCompat.Builder(this, CHANNEL_MESSAGES)
                    .setSmallIcon(R.drawable.ic_message_square)
                    .setContentTitle(title)
                    .setContentText(line(last.authorName, last, group))
                    .setStyle(style)
                    .setAutoCancel(true)
                    .setContentIntent(open(event.key))
                    .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                    .build()
                runCatching { nm.notify(event.key.hashCode(), notification) }
            }
            is RemoteEvent.RunChanged -> {
                if (event.busy || foreground) return
                val notification = NotificationCompat.Builder(this, CHANNEL_RUNS)
                    .setSmallIcon(R.drawable.ic_activity)
                    .setContentTitle("Run finished")
                    .setContentText(event.status.ifBlank { "The team is done." } + (snap?.project?.name?.let { " in $it" } ?: ""))
                    .setAutoCancel(true)
                    .setContentIntent(open(null))
                    .build()
                runCatching { nm.notify(RUN_NOTIFICATION, notification) }
            }
            is RemoteEvent.Question -> {
                // The whole point of the phone: the agent is stuck on a question and the user is away from the PC.
                if (foreground) return
                val ask = event.ask
                val who = snap?.team?.agent(ask.from)?.name ?: "An agent"
                val notification = NotificationCompat.Builder(this, CHANNEL_MESSAGES)
                    .setSmallIcon(R.drawable.ic_messages_square)
                    .setContentTitle("$who is asking you")
                    .setContentText(ask.headline.take(240))
                    .setStyle(NotificationCompat.BigTextStyle().bigText(ask.question.take(600)))
                    .setAutoCancel(true)
                    .setContentIntent(open(event.key))
                    .setCategory(NotificationCompat.CATEGORY_MESSAGE)
                    .setPriority(NotificationCompat.PRIORITY_HIGH)
                    .build()
                runCatching { nm.notify(questionNotification(ask.id), notification) }
            }
            is RemoteEvent.QuestionEnded -> Unit
            is RemoteEvent.BuildDone -> {
                if (foreground || event.result.stopped) return
                val r = event.result
                val secs = ((r.endedAt - r.startedAt) / 1000).coerceAtLeast(0)
                val took = if (secs >= 60) "${secs / 60}:${(secs % 60).toString().padStart(2, '0')}" else "$secs s"
                val notification = NotificationCompat.Builder(this, CHANNEL_RUNS)
                    .setSmallIcon(R.drawable.ic_hammer)
                    .setContentTitle(r.name + if (r.ok) " succeeded" else " failed")
                    .setContentText(if (r.ok) "Finished in $took" else (if (r.problems > 0) "${r.problems} " + (if (r.problems == 1) "problem" else "problems") + " after $took" else "Exit code ${r.exit} after $took"))
                    .setAutoCancel(true)
                    .setContentIntent(open(null))
                    .build()
                runCatching { nm.notify(BUILD_NOTIFICATION, notification) }
            }
        }
    }

    /** One notification per open question, so answering it anywhere takes the notification away. */
    private fun questionNotification(id: Int): Int = QUESTION_NOTIFICATION + id

    private fun line(author: String, message: dev.pointbridge.remote.net.Message, group: Boolean): String {
        val clean = dev.pointbridge.remote.ui.chats.preview(message).take(240)
        return if (group) "$author: $clean" else clean
    }

    private fun open(chat: String?): PendingIntent {
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
            if (chat != null) putExtra(MainActivity.EXTRA_CHAT, chat)
        }
        return PendingIntent.getActivity(this, chat?.hashCode() ?: 0, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
    }

    /** Starts or stops the background connection to match the pairing and the setting. */
    fun syncService() {
        val want = prefs.background.value && remote.pairing.value != null && remote.link.value !is Link.Refused
        val intent = Intent(this, RemoteService::class.java)
        if (want) runCatching { ContextCompat.startForegroundService(this, intent) } else stopService(intent)
    }

    companion object {
        const val CHANNEL_MESSAGES = "messages"
        const val CHANNEL_RUNS = "runs"
        const val CHANNEL_CONNECTION = "connection"
        const val RUN_NOTIFICATION = 2
        const val BUILD_NOTIFICATION = 3
        /** Question notifications count up from here (one per ask id). */
        const val QUESTION_NOTIFICATION = 1000
        const val CRASH_FILE = "last-crash.txt"
        lateinit var instance: PointbridgeApp
            private set
    }
}
