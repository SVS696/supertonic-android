package com.brahmadeo.supertonic.tts.books.prepare

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.os.IBinder
import android.os.PowerManager
import android.os.SystemClock
import androidx.core.app.NotificationCompat
import com.brahmadeo.supertonic.tts.BooksActivity
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.combine
import com.brahmadeo.supertonic.tts.llm.BookLive
import com.brahmadeo.supertonic.tts.llm.BookLiveStatus

/** Dedicated foreground service: long preparation does not depend on an Activity or the screen.
 * Android can redeliver the document intent after reclaiming the process; completed cloud responses
 * are reused. A force-stop by the user is respected. */
class BookPreparationService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private var wake: PowerManager.WakeLock? = null
    private var keepAlive = false
    private var observer: Job? = null
    private var limit: Job? = null
    private var cancellation: com.brahmadeo.supertonic.tts.llm.LlmProviders.CloudCancellation? = null
    override fun onBind(intent: Intent?): IBinder? = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent?.action == "stop") {
            if (BookPreparation.state.value.running) BookPreparation.stop() else stopSelf()
            return START_NOT_STICKY
        }
        if (intent == null) { stopSelf(); return START_NOT_STICKY }
        val uri = intent.data ?: intent.getStringExtra("queue_file")?.let { android.net.Uri.fromFile(java.io.File(it)) }
            ?: run { stopSelf(); return START_NOT_STICKY }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("book_preparation", "Подготовка книг", NotificationManager.IMPORTANCE_LOW))
        try {
            startForeground(4207, notification(BookPreparation.State(true, "Подготовка книги")))
        } catch (e: RuntimeException) {
            if (!AndroidBookPause.restricted(e)) throw e
            execute(uri, intent, denied = true)
            stopSelf(startId)
            return START_NOT_STICKY
        }
        if (wake?.isHeld != true) wake = (getSystemService(POWER_SERVICE) as PowerManager)
            .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Skaz:BookPreparation").apply { setReferenceCounted(false); acquire(20 * PreparationGuard.MINUTE) }
        if (!keepAlive) { keepAlive = true; com.brahmadeo.supertonic.tts.utils.SilentKeepAlive.start() }
        if (observer == null) observer = scope.launch {
            BookPreparation.state.combine(BookLive.status) { state, live -> state to live }.collect { (state, live) ->
                // StateFlow keeps only the latest state: one update a second, under Android's 5/s limit
                // (above it the system drops updates and the notification lags behind).
                if (state.running) { manager.notify(4207, notification(state, live)); delay(1000) }
            }
        }
        execute(uri, intent)
        cancellation = BookPreparation.cancellationScope()
        if (limit == null) limit = scope.launch {
            val minutes = getSharedPreferences("book_preparation", MODE_PRIVATE)
                .getInt(PreparationGuard.LIMIT_KEY, 0)
            val started = SystemClock.elapsedRealtime()
            val guard = PreparationGuard(started, minutes)
            var renewed = started
            while (isActive && cancellation?.isCancelled == false) {
                val state = BookPreparation.state.value
                if (!state.running) break
                val now = SystemClock.elapsedRealtime()
                val reason = when (guard.check(now, PreparationGuard.Progress(
                    state.stage, state.done, state.sounds, BookPreparation.completedRequests,
                    BookLive.activity.get(), BookPreparation.startedRequests))) {
                    PreparationGuard.Stop.LIMIT -> "Истёк лимит подготовки: $minutes мин."
                    PreparationGuard.Stop.STALLED -> "Нет прогресса ${PreparationGuard.STALL_MINUTES} мин. Этап: ${state.stage}."
                    null -> null
                }
                if (reason != null) {
                    BookPreparation.stopWithReason(reason, cancellation)
                    break
                }
                // A finite lease also protects the battery if the main loop itself locks up.
                if (now - renewed >= 10 * PreparationGuard.MINUTE) {
                    wake?.acquire(20 * PreparationGuard.MINUTE)
                    renewed = now
                }
                delay(5000L)
            }
        }
        return START_REDELIVER_INTENT
    }

    private fun execute(uri: android.net.Uri, intent: Intent, denied: Boolean = false) {
        BookPreparation.execute(this, uri, intent.getBooleanExtra("thinking", true), intent.getBooleanExtra("replies", true),
            intent.getLongExtra("replies_for", -1), intent.getBooleanExtra("smart", false), intent.getBooleanExtra("scenes", false),
            intent.getBooleanExtra("text", false), intent.getBooleanExtra("sounds", true), intent.getBooleanExtra("designed_voices", false),
            intent.getStringExtra("book_consent").orEmpty(), denied = denied)
    }

    private fun notification(state: BookPreparation.State, live: BookLiveStatus? = null): android.app.Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, BooksActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 0, Intent(this, BookPreparationService::class.java).setAction("stop"), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val current = live?.takeUnless { state.stage.startsWith("Остановка") }
        val text = current?.notification ?: state.stage
        val measured = current?.takeIf { it.total > 0 }
        val total = measured?.total ?: state.total
        val done = measured?.done ?: state.done
        val stage = state.stage + if (state.total > 1) " · готово ${state.done}/${state.total}" else ""
        return NotificationCompat.Builder(this, "book_preparation").setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Skaz: подготовка книги").setContentText(text)
            .apply { if (current != null) setStyle(NotificationCompat.BigTextStyle().bigText("$stage\n$text")) }
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .setProgress(total, done, total == 0)
            .addAction(android.R.drawable.ic_media_pause, "Остановить", stop).build()
    }
    override fun onTimeout(startId: Int, fgsType: Int) { BookPreparation.androidLimit(cancellation); stopSelf() }
    override fun onDestroy() {
        BookPreparation.stopWithReason("Служба подготовки остановлена.", cancellation)
        scope.cancel()
        if (wake?.isHeld == true) wake?.release()
        if (keepAlive) { keepAlive = false; com.brahmadeo.supertonic.tts.utils.SilentKeepAlive.stop() }
        wake = null
        super.onDestroy()
    }
}
