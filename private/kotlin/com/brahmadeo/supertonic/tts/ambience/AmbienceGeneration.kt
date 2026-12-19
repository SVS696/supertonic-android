package com.brahmadeo.supertonic.tts.ambience

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.os.IBinder
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import androidx.core.content.ContextCompat
import com.brahmadeo.supertonic.tts.BooksActivity
import com.brahmadeo.supertonic.tts.books.BookLibrary
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * «Создать фоновые звуки», «Своя музыка» и подготовка NPU считаются в отдельном процессе (":soundgen") и там же
 * умирают вместе с сервисом. Причина — память: средняя модель вместе с декодером на NPU берёт ~4,8 ГБ dmabuf, и пока
 * это жило в процессе чтения, OnePlus убивал именно читалку. В основном процессе здесь остаётся только состояние для
 * экранов (StateFlow), прогресс приходит широковещательными сообщениями из рабочего процесса.
 */
object AmbienceGeneration {
    data class State(val running: Boolean = false, val book: Long? = null, val done: Int = 0, val total: Int = 0,
                     val place: String = "", val message: String = "", val backgroundRestricted: Boolean = false)

    internal fun restricted() = State(message = "Android ограничил фоновую работу. Готовые клипы сохранены.",
        backgroundRestricted = true)

    const val ACTION_BOOK = "com.brahmadeo.supertonic.tts.ambience.BOOK"
    const val ACTION_PACKAGE = "com.brahmadeo.supertonic.tts.ambience.PACKAGE"
    const val ACTION_MUSIC = "com.brahmadeo.supertonic.tts.ambience.MUSIC"
    const val ACTION_COMPILE = "com.brahmadeo.supertonic.tts.ambience.COMPILE"
    const val ACTION_STOP = "com.brahmadeo.supertonic.tts.ambience.STOP"
    private const val ACTION_STATE = "com.brahmadeo.supertonic.tts.ambience.STATE"

    private val mutable = MutableStateFlow(State())
    val state = mutable.asStateFlow()
    @Volatile private var app: Context? = null
    @Volatile private var listening = false

    /** Called once from the application (main process): brings the worker's progress into [state]. */
    fun attach(context: Context) {
        if (listening) return
        listening = true
        val ctx = context.applicationContext
        app = ctx
        val receiver = object : BroadcastReceiver() {
            override fun onReceive(c: Context?, intent: Intent?) {
                if (intent == null) return
                val running = intent.getBooleanExtra("running", false)
                val book = intent.getLongExtra("book", -1L)
                mutable.value = State(running, book.takeIf { it >= 0 }, intent.getIntExtra("done", 0), intent.getIntExtra("total", 0),
                    intent.getStringExtra("place").orEmpty(), intent.getStringExtra("message").orEmpty(),
                    intent.getBooleanExtra("backgroundRestricted", false))
                // The night book queue waited for this NPU compilation: it goes on now.
                if (!running && intent.getBooleanExtra("compiled", false)) com.brahmadeo.supertonic.tts.books.prepare.BookQueue.resume(ctx)
                // A record of what reached the main process (the log is cut by the firmware): proves the screens get it.
                runCatching {
                    if (!com.brahmadeo.supertonic.tts.utils.DiagLog.files) return@runCatching
                    val f = java.io.File(ctx.cacheDir, "ambience-state.txt")
                    val lines = if (f.isFile) f.readLines().takeLast(19) else emptyList()
                    val line = "${java.text.SimpleDateFormat("dd.MM HH:mm:ss", java.util.Locale.US).format(java.util.Date())} running=$running " +
                        "book=${book.takeIf { it >= 0 }} done=${intent.getIntExtra("done", 0)}/${intent.getIntExtra("total", 0)} " +
                        "${intent.getStringExtra("place").orEmpty()} ${intent.getStringExtra("message").orEmpty()}"
                    f.writeText((lines + line).joinToString("\n") + "\n")
                }
            }
        }
        ContextCompat.registerReceiver(ctx, receiver, IntentFilter(ACTION_STATE), ContextCompat.RECEIVER_NOT_EXPORTED)
    }

    // Android может убить :soundgen без onDestroy и последнего сообщения. Проверяем
    // наличие своей службы, а не скорость кодека. Долгую живую задачу не прерываем.
    private var monitor: Job? = null
    private fun watchService(ctx: Context) {
        monitor?.cancel()
        monitor = CoroutineScope(Dispatchers.IO).launch {
            val manager = ctx.getSystemService(Context.ACTIVITY_SERVICE) as android.app.ActivityManager
            var missed = 0
            while (mutable.value.running) {
                delay(15_000)
                val current = mutable.value
                if (!current.running) break
                @Suppress("DEPRECATION")
                val alive = runCatching { manager.getRunningServices(Int.MAX_VALUE).any {
                    it.service.packageName == ctx.packageName &&
                        it.service.className == AmbienceGenerationService::class.java.name
                } }.getOrDefault(true)
                missed = if (alive) 0 else missed + 1
                if (missed >= 2 && isActive) {
                    mutable.compareAndSet(current, State(book = current.book,
                        message = "Служба звуков остановилась. Запустите ещё раз: готовые клипы сохраняются."))
                }
            }
        }
    }

    private fun launch(context: Context, intent: Intent): Boolean {
        val ctx = context.applicationContext
        app = ctx
        return try {
            ContextCompat.startForegroundService(ctx, Intent(ctx, AmbienceGenerationService::class.java).setAction(intent.action).also { it.putExtras(intent) })
            watchService(ctx)
            true
        } catch (e: Exception) {
            android.util.Log.w("AmbienceGen", "startForegroundService failed: ${e.javaClass.simpleName}: ${e.message}")
            mutable.value = if (e is IllegalStateException) restricted()
                else State(message = "Не удалось запустить фоновую службу")
            false
        }
    }

    @Synchronized fun start(context: Context, book: Long): Boolean {
        if (mutable.value.running) return false
        mutable.value = State(true, book, place = "Подготовка")
        return launch(context, Intent(ACTION_BOOK).putExtra("book", book))
    }

    /** Подготовка книги: генерация звуков в изолированном процессе ":soundgen", чтобы 2–3 ГБ буферов SA3/NPU
     * не жили в основном процессе и полностью освобождались по завершении. */
    @Synchronized fun startPackage(context: Context, sha: String, scenesFile: String): Boolean {
        if (mutable.value.running) return false
        mutable.value = State(true, null, place = "Подготовка")
        return launch(context, Intent(ACTION_PACKAGE).putExtra("sha", sha).putExtra("scenes_file", scenesFile))
    }

    /** «Своя музыка»: one track from a description, generated in the worker process (its own model, own memory). */
    @Synchronized fun startMusic(context: Context, description: String, seconds: Int): Boolean {
        if (mutable.value.running) return false
        mutable.value = State(true, null, place = "Подготовка")
        return launch(context, Intent(ACTION_MUSIC).putExtra("description", description).putExtra("seconds", seconds))
    }

    @Synchronized fun startNpuCompile(context: Context): Boolean {
        if (mutable.value.running) return false
        mutable.value = State(true, null, place = "Подготовка NPU")
        return launch(context, Intent(ACTION_COMPILE))
    }

    fun stop() {
        val ctx = app ?: return
        // Never start (or promote) a dataSync service just to cancel it. The quota may be exhausted.
        if (!mutable.value.running) return
        runCatching { ctx.stopService(Intent(ctx, AmbienceGenerationService::class.java)) }
            .onFailure { android.util.Log.w("AmbienceGen", "stopService: ${it.javaClass.simpleName}") }
    }

    /** The service reports here from its own process: nothing is shared but these extras. */
    internal fun publish(context: Context, state: State, compiled: Boolean = false) {
        runCatching {
            context.sendBroadcast(Intent(ACTION_STATE).setPackage(context.packageName)
                .putExtra("running", state.running).putExtra("book", state.book ?: -1L)
                .putExtra("done", state.done).putExtra("total", state.total)
                .putExtra("backgroundRestricted", state.backgroundRestricted)
                .putExtra("place", state.place).putExtra("message", state.message).putExtra("compiled", compiled))
        }
    }
}

class AmbienceGenerationService : Service() {
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var wake: PowerManager.WakeLock? = null
    private var job: Job? = null
    private val reports = SoundReportGate()
    @Volatile private var stopped = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (intent == null) { stopSelf(); return START_NOT_STICKY }
        if (intent.action == AmbienceGeneration.ACTION_STOP) {
            // PendingIntent.getService from an existing notification; no new foreground start.
            stopped = true
            report(AmbienceGeneration.State(message = "Остановлено; готовое сохранено"))
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
            return START_NOT_STICKY
        }
        val manager = getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(NotificationChannel("ambience_generation", "Фоновые звуки", NotificationManager.IMPORTANCE_LOW))
        try {
            startForeground(4208, notification(AmbienceGeneration.State(true, null, place = "Подготовка")))
        } catch (e: IllegalStateException) {
            // ForegroundServiceStartNotAllowedException can arrive here, after the caller returned.
            android.util.Log.w("AmbienceGen", "startForeground: ${e.javaClass.simpleName}")
            restricted()
            return START_NOT_STICKY
        }
        // Экран погаснет — прошивка (Huawei, OnePlus…) не заморозит генерацию, пока играет беззвучная дорожка.
        if (!keepAlive) { keepAlive = true; com.brahmadeo.supertonic.tts.utils.SilentKeepAlive.start() }
        holdWake()
        if (job?.isActive == true) {
            // This process already owns the generator: a second start is a duplicate (the main process may have
            // restarted and lost the running state).
            return START_NOT_STICKY
        }
        stopped = false
        if (!GeneratorSlot.tryAcquire()) {
            report(AmbienceGeneration.State(message = "Генератор уже занят другим запуском — дождитесь его окончания"))
            stopForeground(STOP_FOREGROUND_REMOVE); stopSelf(); return START_NOT_STICKY
        }
        job = scope.launch {
            try {
                com.brahmadeo.supertonic.tts.utils.HtpGate.attach(this@AmbienceGenerationService)
                when (intent.action) {
                    AmbienceGeneration.ACTION_BOOK -> book(intent.getLongExtra("book", -1L))
                    AmbienceGeneration.ACTION_PACKAGE -> packageBook(
                        intent.getStringExtra("sha").orEmpty(),
                        intent.getStringExtra("scenes_file").orEmpty())
                    AmbienceGeneration.ACTION_MUSIC -> music(intent.getStringExtra("description").orEmpty(), intent.getIntExtra("seconds", 30))
                    AmbienceGeneration.ACTION_COMPILE -> compile()
                    else -> error("Неизвестная задача генератора: ${intent.action}")
                }
            } catch (_: InterruptedException) {
                report(AmbienceGeneration.State(message = "Остановлено; готовое сохранено"))
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("Ambience", "generation failed: ${e.javaClass.simpleName}: ${e.message}")
                report(AmbienceGeneration.State(message = "Не удалось: ${e.message ?: e.javaClass.simpleName}"))
            } finally {
                GeneratorSlot.release()
                if (wake?.isHeld == true) wake?.release()
                wake = null
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
                // The process exists for the models' sake: once the job is over it must go, and take every NPU/dmabuf
                // buffer with it (the janitor would do the same a minute later — this is immediate).
                Thread {
                    Thread.sleep(1500)
                    if (!GeneratorSlot.taken) {
                        android.util.Log.i("Ambience", "generator process done: ${com.brahmadeo.supertonic.tts.utils.Npu.footprint(this@AmbienceGenerationService)}")
                        android.os.Process.killProcess(android.os.Process.myPid())
                    }
                }.apply { isDaemon = true }.start()
            }
        }
        return START_NOT_STICKY
    }

    private fun report(state: AmbienceGeneration.State, compiled: Boolean = false) {
        reports.send(state.running) {
            AmbienceGeneration.publish(this, state, compiled)
            if (state.running) getSystemService(NotificationManager::class.java).notify(4208, notification(state))
        }
    }

    private suspend fun book(book: Long) {
        val sha = requireNotNull(BookLibrary.contentSha(this, book)) { "Книга не найдена" }
        val scenes = BookLibrary.scenes(this, book)
        require(scenes.locations.isNotEmpty() || scenes.moods.moods.isNotEmpty()) { "В книге нет локаций: подготовьте её с «Локации и фоновые звуки»" }
        AmbienceBook.generate(this, sha, scenes, downloadMusic = true, topUp = true, progress = { done, total, place -> report(AmbienceGeneration.State(true, book, done, total, place)) },
            cancelled = { stopped })
        report(AmbienceGeneration.State(book = book, message = AmbienceBook.summary(this, sha, scenes)))
        NpuNightJob.schedule(this)
    }

    private suspend fun packageBook(sha: String, scenesFile: String) {
        val file = java.io.File(scenesFile)
        try {
            require(sha.isNotBlank() && file.isFile) { "Сцены книги не переданы" }
            val scenes = com.brahmadeo.supertonic.tts.books.SceneIndex.parse(org.json.JSONObject(file.readText()))
            require(scenes.locations.isNotEmpty() || scenes.moods.moods.isNotEmpty()) { "В книге нет локаций" }
            AmbienceBook.generate(this, sha, scenes, downloadMusic = AmbienceModel.ready(this),
                progress = { done, total, place -> report(AmbienceGeneration.State(true, null, done, total, place)) },
                cancelled = { stopped })
            NpuNightJob.schedule(this)
            report(AmbienceGeneration.State(message = AmbienceBook.summary(this, sha, scenes)))
        } finally {
            runCatching { file.delete() }
        }
    }

    private suspend fun music(description: String, seconds: Int) {
        if (!AmbienceModel.musicReady(this)) AmbienceModel.downloadMusic(this) { text, _ -> report(AmbienceGeneration.State(true, null, place = text)) }
        val track = com.brahmadeo.supertonic.tts.music.GeneratedMusic.create(this, description, seconds,
            { report(AmbienceGeneration.State(true, null, place = it)) }, { stopped })
        report(AmbienceGeneration.State(message = "Музыка «${track.title}» готова — выберите её в списке треков"))
    }

    private suspend fun compile() {
        val done = AmbienceModel.compileMissing(this, { stopped || !NpuNightJob.charging(this) }) {
            report(AmbienceGeneration.State(true, null, place = it))
        }
        report(AmbienceGeneration.State(message = if (done) "NPU подготовлен: звуки и музыка создаются на NPU"
            else "Подготовка NPU продолжится при следующей зарядке"), compiled = true)
        NpuNightJob.schedule(this)
    }

    private fun holdWake() {
        // Без подсчёта ссылок: повторный onStartCommand не должен оставлять снимок висеть до часа после работы.
        if (wake == null) wake = (getSystemService(POWER_SERVICE) as PowerManager).newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "Skaz:Ambience")
            .apply { setReferenceCounted(false) }
        wake!!.acquire(60 * 60 * 1000L)
    }

    private fun notification(state: AmbienceGeneration.State): android.app.Notification {
        val open = PendingIntent.getActivity(this, 0, Intent(this, BooksActivity::class.java), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 0, Intent(this, AmbienceGenerationService::class.java).setAction(AmbienceGeneration.ACTION_STOP),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
        return NotificationCompat.Builder(this, "ambience_generation").setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Skaz: фоновые звуки").setContentText(state.place.ifEmpty { "Подготовка генератора" })
            .setContentIntent(open).setOngoing(true).setOnlyAlertOnce(true)
            .setProgress(state.total, state.done, state.total == 0)
            .addAction(android.R.drawable.ic_media_pause, "Остановить", stop).build()
    }

    override fun onTimeout(startId: Int, fgsType: Int) = restricted()

    private fun restricted() {
        // Publish before the worker sees cancellation, otherwise it may win with a manual stop.
        report(AmbienceGeneration.restricted())
        stopped = true
        stopSelf()
    }

    private var keepAlive = false

    override fun onDestroy() {
        stopped = true
        report(AmbienceGeneration.State(message = "Остановлено; готовое сохранено"))
        if (keepAlive) { keepAlive = false; com.brahmadeo.supertonic.tts.utils.SilentKeepAlive.stop() }
        job?.cancel()
        scope.cancel()
        if (wake?.isHeld == true) wake?.release()
        wake = null
        super.onDestroy()
        // The service is the only component of ":soundgen": ending it must take the process (and the NPU buffers the
        // kernel still caches for it) with it. Finished clips are on disk, so the next start continues.
        com.brahmadeo.supertonic.tts.utils.HtpGate.detach("job finished")
    }
}
