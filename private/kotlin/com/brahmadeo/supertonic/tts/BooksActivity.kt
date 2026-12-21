package com.brahmadeo.supertonic.tts

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import androidx.activity.ComponentActivity
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.clickable
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import com.brahmadeo.supertonic.tts.books.BookLibrary
import com.brahmadeo.supertonic.tts.books.BookMatcher
import com.brahmadeo.supertonic.tts.books.BookPackage
import com.brahmadeo.supertonic.tts.books.BookVoices
import com.brahmadeo.supertonic.tts.books.BookVoiceRef
import com.brahmadeo.supertonic.tts.books.BookVoiceCatalog
import com.brahmadeo.supertonic.tts.books.prepare.BookPreparation
import com.brahmadeo.supertonic.tts.books.prepare.BookQueue
import com.brahmadeo.supertonic.tts.books.prepare.PreparationCache
import androidx.lifecycle.repeatOnLifecycle
import com.brahmadeo.supertonic.tts.books.prepare.BookCloudPolicy
import com.brahmadeo.supertonic.tts.books.prepare.PreparationGuard
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.ui.text.input.KeyboardType
import com.brahmadeo.supertonic.tts.books.cloud.CloudBookSync
import com.brahmadeo.supertonic.tts.books.cloud.CloudLibrarySettings
import com.brahmadeo.supertonic.tts.books.cloud.CloudLibraryClient
import com.brahmadeo.supertonic.tts.llm.BookLive
import com.brahmadeo.supertonic.tts.llm.VoicePreview
import com.brahmadeo.supertonic.tts.llm.VoiceRole
import com.brahmadeo.supertonic.tts.ui.VoiceRoleChoice
import com.brahmadeo.supertonic.tts.ui.theme.SupertonicTheme
import com.brahmadeo.supertonic.tts.utils.AssetManager
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.io.File

/** Prepared books (`.mytts-book`): import, list, share, delete; shows which book reading recognised. */
class BooksActivity : ComponentActivity() {
    private var resumeRevision by mutableIntStateOf(0)
    override fun onResume() {
        super.onResume()
        resumeRevision++
    }
    private lateinit var voicePreview: VoicePreview

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        voicePreview = VoicePreview(this)
        // Новая версия базы звуков (вышла на GitHub) скачивается сама, в фоне и с уведомлением.
        com.brahmadeo.supertonic.tts.ambience.SoundBank.autoUpdate(this)
        setContent {
            SupertonicTheme {
                val previewState by voicePreview.state.collectAsState()
                var openBook by remember { mutableStateOf<Long?>(null) }
                var voiceRevision by remember { mutableIntStateOf(0) }
                var books by remember { mutableStateOf(emptyList<BookLibrary.Entry>()) }
                var busy by remember { mutableStateOf(false) }
                var message by remember { mutableStateOf("") }
                val position by BookMatcher.recognised.collectAsState()
                val scope = rememberCoroutineScope()
                val preparation by BookPreparation.state.collectAsState()
                var elapsedSeconds by remember { mutableLongStateOf(0L) }
                LaunchedEffect(preparation.running, preparation.startedAt) {
                    while (preparation.running) {
                        elapsedSeconds = ((System.currentTimeMillis() - preparation.startedAt) / 1000).coerceAtLeast(0)
                        kotlinx.coroutines.delay(1000)
                    }
                }
                var cloudEnabled by remember { mutableStateOf(CloudLibrarySettings.enabled(this@BooksActivity)) }
                var sharing by remember { mutableStateOf(CloudLibrarySettings.sharing(this@BooksActivity)) }
                var cloudMessage by remember { mutableStateOf("") }
                val prepPrefs = remember { getSharedPreferences("book_preparation", MODE_PRIVATE) }
                var designedVoices by remember { mutableStateOf(prepPrefs.getBoolean("designed_voices", true)) }
                var packDownloadMessage by remember { mutableStateOf("") }
                var packRetry by remember { mutableIntStateOf(0) }
                LaunchedEffect(designedVoices, packRetry) {
                    if (designedVoices) try {
                        com.brahmadeo.supertonic.tts.pocket.PocketDesignedVoices.ensure(this@BooksActivity) { stage, _ ->
                            scope.launch { packDownloadMessage = stage }
                        }
                        packDownloadMessage = "Русский пак установлен · 206 голосов"
                    } catch (e: kotlinx.coroutines.CancellationException) { throw e }
                      catch (_: Exception) { packDownloadMessage = "Не удалось скачать русский пак. Проверьте интернет и повторите." }
                }
                var thinking by remember { mutableStateOf(prepPrefs.getBoolean("thinking", true)) }
                var useGliner by remember { mutableStateOf(prepPrefs.getBoolean(PreparationGuard.GLINER_KEY, true)) }
                var limitMinutes by remember { mutableIntStateOf(prepPrefs.getInt(PreparationGuard.LIMIT_KEY, 0)) }
                var editLimit by remember { mutableStateOf(false) }
                if (editLimit) {
                    var input by remember { mutableStateOf(limitMinutes.toString()) }
                    val minutes = PreparationGuard.parseMinutes(input)
                    AlertDialog(
                        onDismissRequest = { editLimit = false },
                        title = { Text("Лимит подготовки книги") },
                        text = {
                            OutlinedTextField(value = input, onValueChange = { input = it },
                                label = { Text("Минуты") }, singleLine = true,
                                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Number),
                                isError = minutes == null,
                                supportingText = { Text(if (minutes == null) "Введите целое число от 0 до 2147483647."
                                    else "0 — без общего лимита. Контроль зависания остаётся включён.") })
                        },
                        confirmButton = { TextButton(enabled = minutes != null && !preparation.running, onClick = {
                            minutes?.let {
                                limitMinutes = it
                                prepPrefs.edit().putInt(PreparationGuard.LIMIT_KEY, it).apply()
                                editLimit = false
                            }
                        }) { Text("Сохранить") } },
                        dismissButton = { TextButton(onClick = { editLimit = false }) { Text("Отмена") } }
                    )
                }
                var localFirst by remember { mutableStateOf(prepPrefs.getBoolean(BookPreparation.LOCAL_FIRST, true)) }
                var repliesOn by remember { mutableStateOf(prepPrefs.getBoolean("replies", true)) }
                var smartOn by remember { mutableStateOf(prepPrefs.getBoolean("smart", false)) }
                var scenesOn by remember { mutableStateOf(prepPrefs.getBoolean("scenes", false)) }
                var soundsOn by remember { mutableStateOf(prepPrefs.getBoolean("scenes_sounds", false)) }
                var textOn by remember { mutableStateOf(prepPrefs.getBoolean("text", false)) }
                var nightQueue by remember { mutableStateOf(com.brahmadeo.supertonic.tts.books.prepare.BookQueue.nightOn(this@BooksActivity)) }
                val queue by com.brahmadeo.supertonic.tts.books.prepare.BookQueue.entries.collectAsState()
                var cache by remember { mutableStateOf<PreparationCache?>(null) }
                LaunchedEffect(preparation.running) {
                    lifecycle.repeatOnLifecycle(androidx.lifecycle.Lifecycle.State.STARTED) {
                        PreparationCache.changes.collect {
                            cache = withContext(Dispatchers.IO) {
                                PreparationCache.read(BookPreparation.cacheRoot(this@BooksActivity))
                            }
                            // Conflate bursts of small writes instead of walking the directory for every reply.
                            if (preparation.running) kotlinx.coroutines.delay(5000L)
                        }
                    }
                }
                LaunchedEffect(Unit) { withContext(Dispatchers.IO) {
                    com.brahmadeo.supertonic.tts.books.prepare.BookQueue.refresh(this@BooksActivity)
                    // Кэш подготовки живёт 14 дней; книги на паузе продолжатся по таймеру (и после перезагрузки).
                    com.brahmadeo.supertonic.tts.books.prepare.BookPreparation.expireCache(this@BooksActivity)
                    com.brahmadeo.supertonic.tts.books.prepare.BookResumeJob.schedule(this@BooksActivity)
                } }
                var pendingSource by remember { mutableStateOf<BookPreparation.Source?>(null) }
                var pendingUris by remember { mutableStateOf(emptyList<Uri>()) }
                var pendingEntry by remember { mutableStateOf<BookQueue.Entry?>(null) }
                var enqueue by remember { mutableStateOf(false) }
                fun choose(uris: List<Uri>, batch: Boolean, entry: BookQueue.Entry? = null) {
                    if (uris.isEmpty()) return
                    scope.launch {
                        val source = withContext(Dispatchers.IO) {
                            runCatching { BookPreparation.source(this@BooksActivity, allowLibrary = cloudEnabled)
                                .withThinking(entry?.thinking ?: thinking) }.getOrNull()
                        }
                        if (source == null) {
                            message = "Не выбрана модель. Откройте настройки LLM или включите поиск в базе Skaz."
                        } else {
                            pendingUris = uris
                            pendingEntry = entry
                            enqueue = batch
                            pendingSource = source
                        }
                    }
                }
                val queuePicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenMultipleDocuments()) {
                    choose(it, true)
                }
                val ambience by com.brahmadeo.supertonic.tts.ambience.AmbienceGeneration.state.collectAsState()
                var extractBook by remember { mutableStateOf<BookLibrary.Entry?>(null) }
                var soundsFor by remember { mutableStateOf<Long?>(null) }
                soundsFor?.let { id -> AlertDialog(
                    onDismissRequest = { soundsFor = null },
                    title = { Text("Создать фоновые звуки") },
                    text = { Column(Modifier.verticalScroll(rememberScrollState())) { MemoryNote(this@BooksActivity) } },
                    confirmButton = { TextButton(onClick = {
                        soundsFor = null
                        com.brahmadeo.supertonic.tts.ambience.AmbienceGeneration.start(this@BooksActivity, id); allowBackground()
                    }) { Text("Начать") } },
                    dismissButton = { TextButton(onClick = { soundsFor = null }) { Text("Отмена") } }) }
                val extractPicker = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/octet-stream")) { uri ->
                    val book = extractBook; extractBook = null
                    if (uri != null && book != null) scope.launch {
                        message = try {
                            withContext(Dispatchers.IO) {
                                val sha = requireNotNull(BookLibrary.contentSha(this@BooksActivity, book.id))
                                val file = requireNotNull(com.brahmadeo.supertonic.tts.books.BookFiles.source(this@BooksActivity, sha)) { "в книге нет исходного файла" }
                                contentResolver.openOutputStream(uri, "w")?.use { out -> file.inputStream().use { it.copyTo(out) } } ?: error("не удалось записать")
                            }
                            "Файл книги сохранён: откройте его в читалке"
                        } catch (t: Exception) { "Не удалось извлечь файл книги: ${t.message.orEmpty()}" }
                    }
                }
                var repliesBook by remember { mutableStateOf<Long?>(null) }
                var pendingReplies by remember { mutableStateOf<Triple<Uri, Long, BookPreparation.Source>?>(null) }
                val repliesPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    val id = repliesBook; repliesBook = null
                    if (uri != null && id != null) scope.launch {
                        try {
                            val source = withContext(Dispatchers.IO) { BookPreparation.source(this@BooksActivity) }
                            pendingReplies = Triple(uri, id, source.primaryOnly())
                        } catch (_: Exception) { message = "Для разметки реплик настройте облачную модель и ключ в настройках LLM." }
                    }
                }
                pendingReplies?.let { (uri, id, source) ->
                    AlertDialog(onDismissRequest = { pendingReplies = null },
                        title = { Text("Разметить реплики") },
                        text = { Text("Модель ${source.label} получит абзацы с диалогами и контекст из книги. Эта команда не ищет готовую разметку в базе Skaz.") },
                        confirmButton = { TextButton(enabled = !preparation.running, onClick = {
                            pendingReplies = null
                            try {
                                if (BookPreparation.start(this@BooksActivity, uri, source, replies = true, repliesFor = id)) allowBackground()
                                else message = "Подготовка другой книги уже идёт."
                            } catch (_: Exception) { message = "Не удалось запустить разметку реплик." }
                        }) { Text("Разметить через LLM") } },
                        dismissButton = { TextButton(onClick = { pendingReplies = null }) { Text("Отмена") } })
                }
                var sourceLabel by remember { mutableStateOf("") }
                suspend fun reload() { books = withContext(Dispatchers.IO) { BookLibrary.list(this@BooksActivity) } }
                LaunchedEffect(cloudEnabled, sharing, preparation.running) {
                    if (cloudEnabled && !preparation.running) {
                        do {
                            cloudMessage = withContext(Dispatchers.IO) {
                                runCatching { CloudBookSync.backfill(this@BooksActivity) }
                                    .getOrElse { "Синхронизация пока недоступна. Skaz попробует позже." }
                            }
                            reload()
                            val retry = CloudLibraryClient.backoffRemainingMs()
                            if (retry !in 1..60_000 || !cloudEnabled || preparation.running) break
                            kotlinx.coroutines.delay(retry + 1000)
                        } while (cloudEnabled && !preparation.running)
                    } else if (!cloudEnabled) cloudMessage = ""
                }
                LaunchedEffect(preparation.bookId) { reload() }
                LaunchedEffect(resumeRevision, cloudEnabled) {
                    sourceLabel = withContext(Dispatchers.IO) {
                        runCatching { "Модель для подготовки: " + BookPreparation.source(this@BooksActivity).label }
                            .getOrDefault(if (cloudEnabled) "LLM не настроена. Доступен поиск готовой разметки."
                                else "Выберите модель в настройках LLM.")
                    }
                }
                val epubPicker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    if (uri != null) choose(listOf(uri), false)
                }
                pendingSource?.let { selected ->
                    val entry = pendingEntry
                    val uris = pendingUris
                    val canGenerate = selected.provider != "library"
                    var useLlm by remember(selected) { mutableStateOf(!cloudEnabled || (entry != null && canGenerate)) }
                    AlertDialog(
                        onDismissRequest = { pendingSource = null },
                        title = { Text(if (enqueue) "В очередь: ${uris.size}" else "Подготовить книгу") },
                        text = { Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                            if (entry != null) Text(entry.name)
                            if (cloudEnabled) {
                                Text("Сначала Skaz ищет готовую разметку по отпечатку книги. При совпадении запросы к LLM для разметки не нужны.")
                                if (canGenerate) BookToggle("Если разметки нет или база недоступна, подготовить через LLM", useLlm) { useLlm = it }
                            }
                            if (canGenerate && useLlm) {
                                Text(selected.label, style = MaterialTheme.typography.titleSmall)
                                Text("Модель получит список имён и примеры из книги. " +
                                    (if (entry?.replies ?: repliesOn) "Для реплик — абзацы с диалогами. " else "") +
                                    (if (entry?.scenes ?: scenesOn) "Для сцен — весь текст по частям. Дополнительные проходы — по настройкам фоновой музыки. " else "") +
                                    (if (entry?.smart ?: smartOn) "Для кратких содержаний — текст каждого раздела. " else "") +
                                    (if (entry?.text ?: textOn) "Для подготовки текста — до всей книги по частям. " else "") +
                                    "Рассуждение для состава: ${selected.reasoningFor(selected.provider, selected.thinking)}.")
                                if (!cloudEnabled && !enqueue && entry == null && selected.providers.size > 1)
                                    Text("Резервные модели: " + selected.providers.drop(1).joinToString { selected.labelFor(it) })
                            } else Text("Только поиск. Если готовой разметки нет, книга останется в очереди. Без подтверждения текст не уйдёт в LLM.")
                            if (entry?.scenes ?: scenesOn) MemoryNote(this@BooksActivity)
                        } },
                        confirmButton = { TextButton(enabled = !preparation.running, onClick = {
                            val source = when {
                                !useLlm || !canGenerate -> selected.searchOnly()
                                cloudEnabled || enqueue || entry != null -> selected.primaryOnly()
                                else -> selected
                            }
                            pendingSource = null
                            if (enqueue) {
                                val replies = repliesOn; val smart = smartOn; val scenes = scenesOn
                                val think = thinking; val text = textOn; val voices = designedVoices; val sounds = soundsOn
                                val permission = BookCloudPolicy.consent(source)
                                busy = true
                                scope.launch {
                                    val added = withContext(Dispatchers.IO) { uris.count { u ->
                                        runCatching { BookQueue.add(this@BooksActivity, u, replies, smart, scenes,
                                            think, text, voices, sounds, permission) }.isSuccess
                                    } }
                                    busy = false
                                    message = "В очередь добавлено книг: $added из ${uris.size}. Подготовка ночью на зарядке."
                                    if (added > 0) allowBackground()
                                }
                            } else try {
                                val started = if (entry != null) BookQueue.confirm(this@BooksActivity, entry, source)
                                    else BookPreparation.start(this@BooksActivity, uris.first(), source,
                                        replies = repliesOn, smart = smartOn, scenes = scenesOn, text = textOn,
                                        withSounds = soundsOn, designedVoices = designedVoices)
                                if (started) allowBackground() else message = "Не удалось начать. Проверьте очередь."
                            } catch (e: Exception) { message = "Не удалось запустить подготовку. Выберите книгу снова." }
                        }) { Text(if (enqueue) "Добавить" else if (useLlm && canGenerate) "Подготовить" else "Только поиск") } },
                        dismissButton = { TextButton(onClick = { pendingSource = null }) { Text("Отмена") } }
                    )
                }
                val picker = rememberLauncherForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
                    if (uri != null) {
                        busy = true; message = "Загрузка книги…"
                        scope.launch {
                            message = try {
                                val title = withContext(Dispatchers.IO) { import(uri) }
                                reload()
                                "Книга «$title» добавлена. Откройте её в читалке — Skaz узнает её по тексту."
                            } catch (t: Exception) { "Не удалось загрузить файл: ${t.message.orEmpty()}" }
                            busy = false
                        }
                    }
                }
                val pageScroll = rememberScrollState()
                LaunchedEffect(preparation.running) {
                    if (preparation.running) pageScroll.scrollTo(0)
                }
                Surface(Modifier.fillMaxSize()) {
                    Column(Modifier.fillMaxSize().safeDrawingPadding().verticalScroll(pageScroll).padding(20.dp),
                        verticalArrangement = Arrangement.spacedBy(14.dp)) {
                        Text("Книги с голосами персонажей", style = MaterialTheme.typography.headlineMedium)
                        if (preparation.running) PreparationProgress(preparation, elapsedSeconds, cache)
                        else if (preparation.message.isNotBlank()) Text(preparation.message)
                        ElevatedCard(Modifier.fillMaxWidth()) {
                            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                Text("Подготовить книгу", style = MaterialTheme.typography.titleLarge)
                                BookToggle("Искать готовую разметку в базе Skaz", cloudEnabled) {
                                    CloudLibrarySettings.setEnabled(this@BooksActivity, it)
                                    cloudEnabled = it
                                    if (!it) sharing = false
                                }
                                if (cloudEnabled) {
                                    Text("Для поиска ключ LLM не нужен. При выборе файла можно разрешить подготовку через свою модель, если готового варианта нет.", style = MaterialTheme.typography.bodySmall)
                                    BookToggle("Делиться разметкой с сообществом", sharing) {
                                        CloudLibrarySettings.setSharing(this@BooksActivity, it)
                                        sharing = it
                                    }
                                    Text("Обмен включает отправку и проверку разметки, в том числе ранее подготовленных книг. Только для публикации нужен подтверждённый ключ DeepSeek или Ollama Cloud. Проверка может расходовать токены.", style = MaterialTheme.typography.bodySmall)
                                }
                                if (cloudMessage.isNotBlank()) Text(cloudMessage, style = MaterialTheme.typography.bodySmall)
                                Text("EPUB · FB2 · FB2.ZIP", style = MaterialTheme.typography.bodySmall)
                                Text("Выберите EPUB или FB2 — Skaz найдёт персонажей и подготовит файл голосов для чтения.")
                                if (sourceLabel.isNotBlank()) Text(sourceLabel, style = MaterialTheme.typography.bodySmall)
                                TextButton(enabled = !preparation.running, onClick = { startActivity(LlmSettingsActivity.intent(this@BooksActivity, LlmSettingsActivity.Section.MODELS)) }) {
                                    Text("Настройки LLM")
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                        Text("Режим размышления")
                                        Text("Для состава персонажей. Для сцен и реплик Skaz запрашивает минимум. На своём сервере уровень @effort в имени модели важнее этого переключателя.", style = MaterialTheme.typography.bodySmall)
                                    }
                                    Switch(checked = thinking, enabled = !preparation.running, onCheckedChange = {
                                        thinking = it; prepPrefs.edit().putBoolean("thinking", it).apply()
                                    })
                                }
                                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                        Text("Локальный анализ GLiNER")
                                        Text("Ищет персонажей и места по всему тексту до запросов LLM. На большой книге это может занять несколько часов. Если выключить, модель не загружается и не запускается.", style = MaterialTheme.typography.bodySmall)
                                    }
                                    Switch(checked = useGliner, enabled = !preparation.running, onCheckedChange = {
                                        useGliner = it
                                        prepPrefs.edit().putBoolean(PreparationGuard.GLINER_KEY, it).apply()
                                    })
                                }
                                OutlinedButton(enabled = !preparation.running, onClick = { editLimit = true }) {
                                    Text("Лимит подготовки: " + if (limitMinutes == 0) "без лимита (0)" else "$limitMinutes мин")
                                }
                                Text("Настройки действуют со следующего запуска, в том числе из очереди. Если ${PreparationGuard.STALL_MINUTES} минут нет прогресса, Skaz запросит остановку. Ограничения Android действуют отдельно.", style = MaterialTheme.typography.bodySmall)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                        Text("Сначала на телефоне")
                                        Text("Телефон сопоставляет имена по правилам и применяет словари для ударений. Облако проверяет состав персонажей и спорные слова. Эти правила работают и без GLiNER.",
                                            style = MaterialTheme.typography.bodySmall)
                                    }
                                    Switch(checked = localFirst, enabled = !preparation.running, onCheckedChange = {
                                        localFirst = it; prepPrefs.edit().putBoolean(BookPreparation.LOCAL_FIRST, it).apply()
                                    })
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                        Text("Разметить реплики")
                                        Text("Кто говорит каждую реплику — записывается в файл книги. Голоса персонажей в любой читалке сразу, без LLM при чтении. Добавляет около 10 минут на роман.", style = MaterialTheme.typography.bodySmall)
                                    }
                                    Switch(checked = repliesOn, enabled = !preparation.running, onCheckedChange = {
                                        repliesOn = it; prepPrefs.edit().putBoolean("replies", it).apply()
                                    })
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                        Text("Умная книга")
                                        Text("Сохраняет текст книги в файле и делает краткое содержание каждого раздела. В панели быстрого " +
                                            "чтения появятся «Ранее в книге», «Эта глава» и «Чем закончится». Добавляет по запросу на раздел " +
                                            "(около 5–10 с каждый); файл книги станет больше на размер её текста.", style = MaterialTheme.typography.bodySmall)
                                    }
                                    Switch(checked = smartOn, enabled = !preparation.running, onCheckedChange = {
                                        smartOn = it; prepPrefs.edit().putBoolean("smart", it).apply()
                                    })
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                        Text("Локации и фоновые звуки · эксперимент")
                                        Text("Нейросеть размечает места действия (вагон, трактир, улица), телефон создаёт для каждого 2–3 звука " +
                                            "по 30 с с одинаковой громкостью. Звуки хранятся в файле книги. Весь текст уходит в облако по частям " +
                                            "(около 1 запроса на 6 000 знаков); звуки — около 3 с на 30 с звука с NPU, 6–8 с без него. " +
                                            "Нужен генератор из раздела «Фоновая музыка».", style = MaterialTheme.typography.bodySmall)
                                    }
                                    Switch(checked = scenesOn, enabled = !preparation.running, onCheckedChange = {
                                        scenesOn = it; prepPrefs.edit().putBoolean("scenes", it).apply()
                                    })
                                }
                                if (scenesOn) Row(Modifier.fillMaxWidth().padding(start = 16.dp), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                        Text("Создать звуки сразу")
                                        Text("Около шести минут на повесть: 30 мест по 3 варианта и музыка настроений. " +
                                            "Если выключено, книга готовится за пару минут, а звуки делает кнопка " +
                                            "«Создать фоновые звуки» на карточке книги — можно ночью.", style = MaterialTheme.typography.bodySmall)
                                    }
                                    Switch(checked = soundsOn, enabled = !preparation.running, onCheckedChange = {
                                        soundsOn = it; prepPrefs.edit().putBoolean("scenes_sounds", it).apply()
                                    })
                                }
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                        Text("Готовить текст с ударениями")
                                        Text("Ударения, буква ё и пунктуация считаются для всей книги заранее и сохраняются в её файле. " +
                                            "Потом при чтении этой книги нейросеть не нужна вовсе: текст берётся из файла, и без интернета " +
                                            "ничего не теряется. В облако уходит весь текст книги частями по 2400 знаков — это долго: " +
                                            "около 5–8 с на пакет. Несовпавшие куски читаются словарями, а при интернете — облаком.", style = MaterialTheme.typography.bodySmall)
                                    }
                                    Switch(checked = textOn, enabled = !preparation.running, onCheckedChange = {
                                        textOn = it; prepPrefs.edit().putBoolean("text", it).apply()
                                    })
                                }
                                BookToggle("Использовать русский пак Shtorm · 206 голосов", designedVoices) { on ->
                                    designedVoices = on; prepPrefs.edit().putBoolean("designed_voices", on).apply()
                                }
                                if (packDownloadMessage.isNotBlank()) Text(packDownloadMessage, style = MaterialTheme.typography.bodySmall)
                                if (designedVoices && packDownloadMessage.startsWith("Не удалось")) TextButton(onClick = { packRetry++ }) { Text("Повторить загрузку пака") }
                                Text("Персонажи получают голоса по полу и возрасту. Избранные ★ имеют приоритет внутри подходящей группы. " +
                                    "Пак скачивается одним архивом (~19 МБ); нужна установленная модель Shtorm. Выбор сохраняется с книгой.", style = MaterialTheme.typography.bodySmall)
                                Text("Время зависит от объёма книги и выбранной модели. Продолжается в фоне и при выключенном экране. " +
                                    "Запросы к LLM выполняются строго по одному.", style = MaterialTheme.typography.bodySmall)
                                Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                                    Column(Modifier.weight(1f).padding(end = 12.dp)) {
                                        Text("Подготовить ночью")
                                        Text("Книги встают в очередь (можно выбрать сразу несколько) с текущими настройками и готовятся " +
                                            "по одной с 00:00 до 06:00, когда телефон на зарядке и им не пользуются. Начатая книга " +
                                            "доделывается и после 6 утра; без зарядки следующая не начинается.", style = MaterialTheme.typography.bodySmall)
                                    }
                                    Switch(checked = nightQueue, onCheckedChange = {
                                        nightQueue = it; com.brahmadeo.supertonic.tts.books.prepare.BookQueue.setNight(this@BooksActivity, it)
                                    })
                                }
                                if (queue.isNotEmpty()) {
                                    Text("В очереди: ${queue.size}", style = MaterialTheme.typography.titleSmall)
                                    for (e in queue) Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                                        Text(e.name + (if (e.needsApproval.isNotBlank()) " · ${e.needsApproval}" else if (e.stopped) " · остановлено, запуск вручную" else if (e.paused && e.androidPause) " · пауза Android, продолжу автоматически" else if (e.paused) " · пауза: ${e.pausedReason}; продолжу в " +
                                                java.text.SimpleDateFormat("HH:mm", java.util.Locale.getDefault()).format(java.util.Date(e.resumeAt))
                                            else "") + (if (e.failures > 0) " · не удалось ${e.failures} раз" else ""), Modifier.weight(1f),
                                            style = MaterialTheme.typography.bodySmall)
                                        if (e.needsApproval.isNotEmpty() && !preparation.running) TextButton(onClick = {
                                            choose(listOf(Uri.fromFile(e.file)), false, e)
                                        }) { Text("Подготовить…") }
                                        if (e.paused && !preparation.running) TextButton(onClick = {
                                            if (!com.brahmadeo.supertonic.tts.books.prepare.BookQueue.resumePaused(this@BooksActivity, now = true))
                                                message = "Не удалось продолжить: проверьте облачную LLM в настройках." else allowBackground()
                                        }) { Text("Продолжить сейчас") }
                                        TextButton(onClick = { scope.launch { withContext(Dispatchers.IO) {
                                            com.brahmadeo.supertonic.tts.books.prepare.BookQueue.remove(this@BooksActivity, e.id) } } }) { Text("Убрать") }
                                    }
                                    if (!preparation.running && queue.any { it.canStart(true) }) OutlinedButton(onClick = {
                                        if (!com.brahmadeo.supertonic.tts.books.prepare.BookQueue.startAll(this@BooksActivity))
                                            message = "Не удалось начать: проверьте облачную LLM в настройках." else allowBackground()
                                    }) { Text("Подготовить очередь сейчас") }
                                }
                                Text((cache?.label ?: "Кэш подготовки: считаю…") + ". Ответы LLM хранятся " +
                                    "${com.brahmadeo.supertonic.tts.books.prepare.BookPreparation.CACHE_DAYS} дней и после удаления книги: " +
                                    "при смене сервера готовые ответы на те же запросы используются повторно. Чтобы полностью пересчитать разметку, очистите кэш.",
                                    style = MaterialTheme.typography.bodySmall)
                                if (!preparation.running && (cache?.files ?: 0) > 0) OutlinedButton(onClick = { scope.launch {
                                    val ok = withContext(Dispatchers.IO) { com.brahmadeo.supertonic.tts.books.prepare.BookPreparation.clearCache(this@BooksActivity) }
                                    message = if (ok) "Кэш подготовки очищен" else "Кэш не очищен полностью. Дождитесь окончания подготовки и повторите."
                                } }) { Text("Очистить кэш подготовки") }
                                if (preparation.running) {
                                    Text("Подготовка идёт. Прогресс — в начале экрана.", style = MaterialTheme.typography.bodySmall)
                                } else if (nightQueue) Button(enabled = !busy, onClick = { queuePicker.launch(arrayOf("application/epub+zip", "application/x-fictionbook+xml", "application/xml", "text/xml", "application/zip", "*/*")) }) { Text("Добавить книги в очередь") }
                                else Button(enabled = !busy, onClick = { epubPicker.launch(arrayOf("application/epub+zip", "application/x-fictionbook+xml", "application/xml", "text/xml", "application/zip", "*/*")) }) { Text("Выбрать книгу") }
                            }
                        }
                        Text("Файл подготовленной книги (.mytts-book) — обычный ZIP: персонажи с именами и полом по разделам, " +
                            "отпечатки предложений, исходный EPUB/FB2 и звуки локаций; текст для «Умной книги» — если она включена. Им можно делиться. " +
                            "Во время чтения в любой читалке Skaz узнаёт книгу и раздел по тексту и включает набор персонажей.")
                        val reading by androidx.compose.runtime.produceState(initialValue = "Сейчас читаемая книга не узнана", position, books) {
                            value = position?.let { p ->
                                withContext(Dispatchers.IO) {
                                    val pkg = runCatching { BookLibrary.get(this@BooksActivity, p.book) }.getOrNull()
                                    "Сейчас читается: «${pkg?.title ?: "книга ${p.book}"}», раздел «${pkg?.sections?.firstOrNull { it.id == p.section }?.title ?: p.section}»"
                                }
                            } ?: "Сейчас читаемая книга не узнана"
                        }
                        Text(reading, style = MaterialTheme.typography.bodySmall)
                        Button(enabled = !busy, onClick = { picker.launch(arrayOf("*/*")) }) { Text("Загрузить файл книги") }
                        if (busy) LinearProgressIndicator(Modifier.fillMaxWidth())
                        if (message.isNotBlank()) Text(message)
                        HorizontalDivider()
                        if (books.isEmpty()) Text("Подготовленных книг пока нет.")
                        for (book in books) {
                            ElevatedCard(Modifier.fillMaxWidth()) {
                                Column(Modifier.padding(14.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                                    Column(Modifier.fillMaxWidth().clickable {
                                        voicePreview.stop(); openBook = if (openBook == book.id) null else book.id
                                    }.padding(vertical = 6.dp)) {
                                        Text((if (openBook == book.id) "▾ " else "▸ ") + book.title, style = MaterialTheme.typography.titleMedium)
                                        val marked by androidx.compose.runtime.produceState(initialValue = false, book.id, preparation.bookId) {
                                            value = withContext(Dispatchers.IO) {
                                                runCatching { BookLibrary.replies(this@BooksActivity, book.id).size > 0 }.getOrDefault(false)
                                            }
                                        }
                                        Text(listOf(book.author, "персонажей ${book.characters}", "разделов ${book.sections}", if (marked) "реплики размечены" else "")
                                            .filter { it.isNotBlank() }.joinToString(" · "), style = MaterialTheme.typography.bodySmall)
                                    }
                                    if (openBook == book.id) {
                                        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                                            OutlinedButton(enabled = !busy, onClick = {
                                                busy = true; message = "Упаковка книги…"
                                                scope.launch {
                                                    val packed = withContext(Dispatchers.IO) { runCatching { pack(book) } }
                                                    busy = false; message = ""
                                                    val file = packed.getOrNull()
                                                    if (file != null) share(file)
                                                    else message = "Не удалось упаковать книгу" + (packed.exceptionOrNull()?.message?.let { ": $it" } ?: "")
                                                }
                                            }) { Text("Поделиться") }
                                            OutlinedButton(enabled = !busy, onClick = {
                                                scope.launch {
                                                    withContext(Dispatchers.IO) { BookLibrary.remove(this@BooksActivity, book.id)
                                                        com.brahmadeo.supertonic.tts.books.prepare.BookPreparation.forgetCache(this@BooksActivity) }
                                                    changed(); reload(); message = "Книга «${book.title}» удалена"
                                                }
                                            }) { Text("Удалить") }
                                        }
                                        OutlinedButton(enabled = !busy && !preparation.running, modifier = Modifier.fillMaxWidth(), onClick = {
                                            repliesBook = book.id; repliesPicker.launch(arrayOf("*/*"))
                                        }) { Text("Разметить реплики — выбрать исходный EPUB/FB2") }
                                        val sha = remember(book.id, preparation.bookId) { BookLibrary.contentSha(this@BooksActivity, book.id) }
                                        val hasSource = remember(book.id, preparation.bookId) { sha != null && com.brahmadeo.supertonic.tts.books.BookFiles.source(this@BooksActivity, sha) != null }
                                        if (hasSource) OutlinedButton(enabled = !busy, modifier = Modifier.fillMaxWidth(), onClick = {
                                            extractBook = book; extractPicker.launch(com.brahmadeo.supertonic.tts.books.BookFiles.sourceName(this@BooksActivity, sha!!))
                                        }) { Text("Извлечь файл книги") }
                                        val scenes = remember(book.id, preparation.bookId) { BookLibrary.scenes(this@BooksActivity, book.id) }
                                        if ((scenes.locations.isNotEmpty() || scenes.moods.moods.isNotEmpty()) && sha != null) {
                                            // Проверяем файлы без изменения манифеста: другая подготовка может сохранять новую версию;
                                            // в главном потоке это зависание экрана и ANR на книгах со звуками.
                                            val missing by androidx.compose.runtime.produceState(initialValue = -1, book.id, preparation.bookId, ambience.running, preparation.running) {
                                                value = withContext(Dispatchers.IO) {
                                                    runCatching { com.brahmadeo.supertonic.tts.ambience.AmbienceBook.countMissing(this@BooksActivity, sha, scenes) }.getOrDefault(0)
                                                }
                                            }
                                            // Виды событий с одной-двумя записями: их можно добрать из баз и интернета без генератора.
                                            val thin by androidx.compose.runtime.produceState(initialValue = 0, book.id, preparation.bookId, ambience.running) {
                                                value = withContext(Dispatchers.IO) {
                                                    runCatching { com.brahmadeo.supertonic.tts.ambience.AmbienceBook.thin(this@BooksActivity, sha, scenes).size }.getOrDefault(0)
                                                }
                                            }
                                            Text("Локации: ${scenes.locations.size} (${scenes.locations.take(6).joinToString(", ") { it.name }}${if (scenes.locations.size > 6) "…" else ""}). " +
                                                (if (scenes.moods.moods.isNotEmpty()) "Настроения: ${scenes.moods.moods.joinToString(", ") { it.name }}. " else "") +
                                                (if (scenes.events.events.isNotEmpty()) "Событий: ${scenes.events.events.size}. " else "") +
                                                when { missing < 0 -> "Звуки: проверяю…"; missing == 0 -> "Звуки готовы."; else -> "Без звуков: $missing." }, style = MaterialTheme.typography.bodySmall)
                                            if (ambience.running && ambience.book == book.id) {
                                                Text("Звуки: ${ambience.done}/${ambience.total}${if (ambience.place.isNotEmpty()) " · ${ambience.place}" else ""}", style = MaterialTheme.typography.bodySmall)
                                                if (ambience.total > 0) LinearProgressIndicator(progress = { ambience.done.toFloat() / ambience.total }, modifier = Modifier.fillMaxWidth())
                                                else LinearProgressIndicator(Modifier.fillMaxWidth())
                                                OutlinedButton(onClick = com.brahmadeo.supertonic.tts.ambience.AmbienceGeneration::stop) { Text("Остановить") }
                                            } else if (missing <= 0 && thin > 0) OutlinedButton(enabled = !busy && !ambience.running,
                                                modifier = Modifier.fillMaxWidth(), onClick = {
                                                    com.brahmadeo.supertonic.tts.ambience.AmbienceGeneration.start(this@BooksActivity, book.id); allowBackground()
                                                }) { Text("Добрать звуки из базы и интернета ($thin видов)") }
                                            else if (missing > 0) OutlinedButton(enabled = !busy && !ambience.running && com.brahmadeo.supertonic.tts.ambience.AmbienceModel.ready(this@BooksActivity),
                                                modifier = Modifier.fillMaxWidth(), onClick = {
                                                    if ((com.brahmadeo.supertonic.tts.ambience.AmbienceModel.memoryStatus(this@BooksActivity)?.shortMb ?: 0L) > 0L) soundsFor = book.id
                                                    else { com.brahmadeo.supertonic.tts.ambience.AmbienceGeneration.start(this@BooksActivity, book.id); allowBackground() }
                                                }) { Text("Создать фоновые звуки") }
                                            if (ambience.book == book.id && ambience.message.isNotBlank()) Text(ambience.message, style = MaterialTheme.typography.bodySmall)
                                        }
                                        CharacterVoices(book.id, voiceRevision, previewState) { voiceRevision++ }
                                    }
                                }
                            }
                        }
                    }
                }
            }
        }
    }

    /** Preparation runs for minutes with the screen off. OnePlus (Hans) freezes an app and drops its network when
     * the screen goes off unless it may run without battery restrictions — the cloud request then hangs until the
     * screen is on again. Ask once with the system dialog; reading aloud never needed it (playing audio is exempt). */
    private fun allowBackground() {
        val power = getSystemService(android.os.PowerManager::class.java)
        if (power?.isIgnoringBatteryOptimizations(packageName) != false) return
        runCatching {
            startActivity(Intent(android.provider.Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:$packageName")))
        }
    }

    /** Narrator, «прочие» and every character with its voice: the same picker and «Прослушать» as the multi-voice
     * role voices. Everything is automatic (narrator first, then characters, «прочие» from the rest); a voice chosen
     * here overrides it for this book. */
    @Composable private fun CharacterVoices(book: Long, revision: Int, preview: VoicePreview.State, changed: () -> Unit) {
        val pkg = remember(book) { runCatching { BookLibrary.get(this, book) }.getOrNull() } ?: return
        val scope = rememberCoroutineScope()
        var saving by remember(book) { mutableStateOf(false) }
        var status by remember(book) { mutableStateOf("") }
        val models = remember(book, revision) { BookVoices.models(this, book) }
        val voices = remember(book, revision) { BookVoices.available(this, book) }
        // Один голос — один герой: занятые в книге голоса в меню не показываем, кроме уже выбранного здесь.
        val taken = remember(book, revision) { BookVoices.taken(this, book, pkg) }
        val free = { current: String? -> voices.filter { it == current || it !in taken } }
        val packOn = remember(book, revision) { BookVoices.packEnabled(this, book) }
        val activeModels = BookVoices.activeModels(models, packOn)
        BookToggle("Русский пак Shtorm · 206 голосов", packOn) { on ->
            if (!saving) scope.launch {
                saving = true; voicePreview.stop()
                try {
                    if (on) {
                        if (!BookVoiceCatalog.ready(this@BooksActivity, AssetManager.POCKET_MODEL))
                            AssetManager.download(com.brahmadeo.supertonic.tts.utils.ModelContext(this@BooksActivity, AssetManager.POCKET_MODEL)) { stage, _ -> scope.launch { status = stage } }
                        com.brahmadeo.supertonic.tts.pocket.PocketDesignedVoices.ensure(this@BooksActivity) { stage, _ ->
                            scope.launch { status = stage }
                        }
                    }
                    withContext(Dispatchers.IO) { BookVoices.setPackEnabled(this@BooksActivity, book, on) }
                    changed(); status = "Выбор пака сохранён. Голоса распределены заново."
                } catch (e: Exception) { status = e.message ?: "Не удалось подключить пак" }
                finally { saving = false }
            }
        }
        Text("Поиск, возраст, пол и ★ избранные доступны в окне выбора каждого голоса. Избранные получают приоритет " +
            "после «Расставить голоса»; уже закреплённые голоса сами не меняются.", style = MaterialTheme.typography.bodySmall)
        Text("Модели для этой книги", style = MaterialTheme.typography.titleMedium)
        Text("Включите одну или несколько моделей. Выбор действует только для этой книги. " +
            "Голоса разных моделей можно назначать автору и персонажам.", style = MaterialTheme.typography.bodySmall)
        for ((model, title) in BookVoiceRef.models) {
            val ready = remember(model, revision) { BookVoiceCatalog.ready(this, model) }
            val requiredByPack = packOn && model == AssetManager.POCKET_MODEL
            Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
                Column(Modifier.weight(1f)) {
                    Text(title)
                    if (requiredByPack && ready) Text("Включено русским паком Shtorm. Чтобы отключить модель, сначала выключите пакет выше.",
                        style = MaterialTheme.typography.bodySmall)
                    Text(if (ready) "${AssetManager.russianVoices(com.brahmadeo.supertonic.tts.utils.ModelContext(this@BooksActivity, model)).size} голосов" else "Модель не скачана",
                        style = MaterialTheme.typography.bodySmall)
                }
                if (!ready) TextButton(enabled = !saving, onClick = {
                    saving = true; voicePreview.stop()
                    scope.launch {
                        try {
                            AssetManager.download(com.brahmadeo.supertonic.tts.utils.ModelContext(this@BooksActivity, model)) { text, _ -> status = text }
                            status = "$title готова"; changed()
                        } catch (_: Exception) { status = "Не удалось скачать $title. Попробуйте ещё раз." }
                        finally { saving = false }
                    }
                }) { Text("Скачать") }
                Switch(checked = ready && model in activeModels, enabled = ready && !saving && !requiredByPack && (model !in models || models.size > 1), onCheckedChange = { on ->
                    saving = true; voicePreview.stop()
                    scope.launch {
                        try { withContext(Dispatchers.IO) {
                            BookVoices.setModels(this@BooksActivity, book,
                                (if (on) models + model else models - model).filter { BookVoiceCatalog.ready(this@BooksActivity, it) })
                        }; changed(); status = "Модели выбраны. Нажмите «Расставить голоса», чтобы распределить их заново." }
                        catch (_: Exception) { status = "Не удалось выбрать модели. Оставьте хотя бы одну скачанную модель." }
                        finally { saving = false }
                    }
                })
            }
        }
        var showGenders by remember(book) { mutableStateOf(false) }
        OutlinedButton(onClick = { showGenders = !showGenders }) { Text(if (showGenders) "Скрыть пол голосов" else "Пол голосов — задать вручную") }
        if (showGenders) {
            Text("Можно указать пол каждого голоса во всех скачанных моделях. Этот выбор общий для книг. " +
                "«Не определён» исключает голос из автоматического распределения. После изменения нажмите «Расставить голоса».", style = MaterialTheme.typography.bodySmall)
            for ((model, title) in BookVoiceRef.models) if (BookVoiceCatalog.ready(this, model)) {
                Text(title, style = MaterialTheme.typography.titleSmall)
                for (name in AssetManager.russianVoices(com.brahmadeo.supertonic.tts.utils.ModelContext(this, model))) {
                    val ref = BookVoiceRef(model, name).key
                    var open by remember(book, ref) { mutableStateOf(false) }
                    Row(Modifier.fillMaxWidth()) {
                        Column(Modifier.weight(1f)) {
                            Text(BookVoiceCatalog.label(this@BooksActivity, ref), style = MaterialTheme.typography.bodySmall)
                            Box {
                                TextButton(enabled = !saving, onClick = { open = true }) { Text("Указать пол") }
                                DropdownMenu(open, { open = false }) {
                                    for ((value, caption) in listOf("m" to "Мужской", "f" to "Женский", "?" to "Не определён", "" to "Вернуть исходный")) {
                                        DropdownMenuItem(text = { Text(caption) }, onClick = {
                                            open = false; voicePreview.stop()
                                            com.brahmadeo.supertonic.tts.books.VoiceGenderSettings.save(this@BooksActivity, ref, value.ifEmpty { null }); changed()
                                        })
                                    }
                                }
                            }
                        }
                        TextButton(onClick = { voicePreview.toggle(ref) }) { Text(if (preview.activeVoice == ref) "Остановить" else "Прослушать") }
                    }
                }
            }
        }
        Text(BookVoiceRef.memoryCaption(activeModels, com.brahmadeo.supertonic.tts.kokoro.KokoroDownload.fullEnabled(this)), style = MaterialTheme.typography.bodySmall)
        Button(enabled = !saving && voices.isNotEmpty(), onClick = {
            saving = true; voicePreview.stop()
            scope.launch {
                try { withContext(Dispatchers.IO) { BookVoices.redistribute(this@BooksActivity, book) }; changed(); status = "Голоса расставлены из выбранных моделей." }
                catch (_: Exception) { status = "Не удалось расставить голоса. Проверьте, что выбранные модели скачаны." }
                finally { saving = false }
            }
        }) { Text("Расставить голоса") }
        Text("Распределяет голоса персонажей заново, заменяя ручной выбор. Голос автора и выбранные голоса прочих сохраняются. " +
            "Повторная обработка книги через LLM не нужна.", style = MaterialTheme.typography.bodySmall)
        if (status.isNotBlank()) Text(status, style = MaterialTheme.typography.bodySmall)
        HorizontalDivider()
        // A novel prepared by chapters has a cast per group of chapters with the same characters: one list for it.
        val groups = pkg.groups
        val assignments = remember(book, revision) { groups.map { BookVoices.assignment(this, book, pkg, it.first()) } }
        val first = assignments.firstOrNull()
        val author = remember(book, revision) { BookVoices.author(this, book) }
        val ownAuthor = remember(book, revision) { BookVoices.ownRole(this, book, VoiceRole.AUTHOR) != null }
        val ownOthers = remember(book, revision) { listOf(VoiceRole.MALE, VoiceRole.FEMALE).any { BookVoices.ownRole(this, book, it) != null } }
        val male = BookVoices.roleVoice(this, book, VoiceRole.MALE, first)
        val female = BookVoices.roleVoice(this, book, VoiceRole.FEMALE, first)
        Text("Голоса раздаются автоматически: сначала автор (он читает больше всего текста — голос автора из настроек " +
            "мультиголоса), затем главные персонажи по полу, «прочие» получают оставшиеся голоса. Любой голос можно " +
            "сменить и прослушать. Голоса, уже занятые в книге, в списке не показываются: один голос не может " +
            "звучать за двоих.", style = MaterialTheme.typography.bodySmall)
        BookToggle("Голос автора — выбрать для этой книги", ownAuthor) { on ->
            voicePreview.stop(); BookVoices.chooseRole(this, book, VoiceRole.AUTHOR, if (on) author else null); changed()
        }
        VoiceRoleChoice(if (ownAuthor) "Голос автора в этой книге" else "Голос автора (автоматически)", author, free(author), preview, voicePreview::toggle, model = AssetManager.getModelType(this)) {
            voicePreview.stop(); BookVoices.chooseRole(this, book, VoiceRole.AUTHOR, it); changed()
        }
        BookToggle("Голоса прочих — выбрать для этой книги", ownOthers) { on ->
            voicePreview.stop()
            BookVoices.chooseRole(this, book, VoiceRole.MALE, if (on) male else null)
            BookVoices.chooseRole(this, book, VoiceRole.FEMALE, if (on) female else null); changed()
        }
        val auto = if (ownOthers) "" else " (автоматически)"
        if (groups.size <= 1 || ownOthers) {
            VoiceRoleChoice("Прочие мужчины$auto", male, free(male), preview, voicePreview::toggle, model = AssetManager.getModelType(this)) {
                voicePreview.stop(); BookVoices.chooseRole(this, book, VoiceRole.MALE, it); changed()
            }
            VoiceRoleChoice("Прочие женщины$auto", female, free(female), preview, voicePreview::toggle, model = AssetManager.getModelType(this)) {
                voicePreview.stop(); BookVoices.chooseRole(this, book, VoiceRole.FEMALE, it); changed()
            }
        } else Text("Голоса прочих подбираются в каждом рассказе из оставшихся; включите переключатель, чтобы задать " +
            "одни на всю книгу.", style = MaterialTheme.typography.bodySmall)
        val ownFirstPerson = remember(book, revision) { BookVoices.firstPerson(this, book) }
        val globalFirstPerson = remember(book, revision) { com.brahmadeo.supertonic.tts.llm.LlmSettings.firstPerson(this) }
        BookToggle("Текст от первого лица", ownFirstPerson ?: globalFirstPerson) { on ->
            voicePreview.stop(); BookVoices.setFirstPerson(this, book, on); changed()
        }
        Text("При подготовке реплик включите, чтобы слова «я» в диалоге читал автор. Выключите, чтобы модель выбрала голос персонажа, если узнает рассказчика в этой главе. Готовая разметка не меняется. " +
            (if (ownFirstPerson == null) "Сейчас — как в настройках мультиголоса." else "Выбрано для этой книги."), style = MaterialTheme.typography.bodySmall)
        if (ownFirstPerson != null) TextButton(onClick = { voicePreview.stop(); BookVoices.setFirstPerson(this, book, null); changed() }) {
            Text("Как в настройках мультиголоса")
        }
        HorizontalDivider()
        val hasManualCharacters = remember(book, revision) {
            groups.indices.any { idx -> pkg.groupCast(idx).characters.any { BookVoices.manual(this, book, it.id) != null } }
        }
        if (hasManualCharacters) OutlinedButton(
            onClick = {
                voicePreview.stop()
                groups.indices.forEach { idx -> pkg.groupCast(idx).characters.forEach { BookVoices.choose(this, book, it.id, null) } }
                changed()
            },
            modifier = Modifier.fillMaxWidth()
        ) { Text("Сбросить ручные голоса и подобрать по возрасту") }
        groups.indices.forEach { index ->
            val cast = pkg.groupCast(index)
            if (cast.characters.isEmpty()) return@forEach
            val assignment = assignments[index]
            if (groups.size > 1) Text(cast.sections.mapNotNull { id -> pkg.sections.firstOrNull { it.id == id }?.title }.joinToString(", "),
                style = MaterialTheme.typography.titleSmall)
            for (ch in cast.characters) {
                val own = assignment.characters[ch.id]
                val manual = remember(book, ch.id, revision) { BookVoices.manual(this, book, ch.id) != null }
                val gender = when (ch.gender) { "m" -> "мужской"; "f" -> "женский"; else -> "пол неизвестен" }
                val note = when { own == null -> " · голос прочих"; manual -> " · выбран вручную"; else -> "" }
                val fallback = when (ch.gender) {
                    "m" -> BookVoices.roleVoice(this, book, VoiceRole.MALE, assignment)
                    "f" -> BookVoices.roleVoice(this, book, VoiceRole.FEMALE, assignment)
                    else -> author
                }
                VoiceRoleChoice("${ch.name} · $gender · ${com.brahmadeo.supertonic.tts.books.VoiceAge.labels[ch.ageGroup]} · реплик ${ch.speaker}$note", own ?: fallback, free(own ?: fallback), preview, voicePreview::toggle, model = AssetManager.getModelType(this)) { voice ->
                    voicePreview.stop(); BookVoices.choose(this, book, ch.id, voice); changed()
                }
                if (manual) TextButton(onClick = { voicePreview.stop(); BookVoices.choose(this, book, ch.id, null); changed() }) {
                    Text("Вернуть автоматический голос")
                }
            }
        }
        if (preview.message.isNotBlank()) Text(preview.message, style = MaterialTheme.typography.bodySmall)
    }

    @Composable private fun PreparationProgress(state: BookPreparation.State, elapsed: Long, cache: PreparationCache?) {
        val stageSeconds = remember(elapsed, state.stageAt) {
            ((android.os.SystemClock.elapsedRealtime() - state.stageAt) / 1000).coerceAtLeast(0)
        }
        val status by BookLive.status.collectAsState()
        val live = status?.takeUnless { state.stage.startsWith("Остановка") }
            ?.let { BookLive.elapsed(it, android.os.SystemClock.elapsedRealtime()) }
        val requests by BookPreparation.requests.collectAsState()
        ElevatedCard(Modifier.fillMaxWidth()) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text(state.stage, style = MaterialTheme.typography.titleMedium)
                Text("На этапе: ${stageSeconds / 60} мин ${stageSeconds % 60} с", style = MaterialTheme.typography.bodySmall)
                if (live != null) {
                    Text(live.phase, color = MaterialTheme.colorScheme.primary, style = MaterialTheme.typography.titleSmall)
                    if (live.total > 0) {
                        LinearProgressIndicator(progress = { live.done.toFloat() / live.total }, modifier = Modifier.fillMaxWidth())
                        Text(live.progress, style = MaterialTheme.typography.titleMedium)
                        Text("В текущем ответе, не во всей книге", style = MaterialTheme.typography.bodySmall)
                    }
                    if (live.timeout > 0) {
                        Text("Ответ: ${live.chars} зн. · ${live.detail}", style = MaterialTheme.typography.bodySmall)
                    }
                }
                if (live == null || live.total == 0) {
                    if (state.total > 1 || (state.total == 1 && live == null)) {
                        LinearProgressIndicator(progress = { state.done.toFloat() / state.total }, modifier = Modifier.fillMaxWidth())
                    } else LinearProgressIndicator(Modifier.fillMaxWidth())
                }
                if (state.total > 0 && (state.total > 1 || live == null)) {
                    val caption = if (state.stage.startsWith("Проверка обращений ")) "Готово пакетов обращения" else "Готово на этапе"
                    Text("$caption: ${state.done}/${state.total}", style = MaterialTheme.typography.bodySmall)
                }
                if (requests.isNotBlank()) {
                    val corrected = requests.substringAfter("\nИсправлено повторной попыткой:", "")
                    Text(requests.substringBefore("\nИсправлено повторной попыткой:"), style = MaterialTheme.typography.bodySmall)
                    if (corrected.isNotEmpty()) Text("Исправлено повторной попыткой:$corrected",
                        color = if (androidx.compose.foundation.isSystemInDarkTheme()) androidx.compose.ui.graphics.Color(0xFF81C995)
                            else androidx.compose.ui.graphics.Color(0xFF137333), style = MaterialTheme.typography.bodySmall)
                }
                val results by BookPreparation.soundResults.collectAsState()
                if (results.isNotBlank()) Text("С учётом кэша\n$results", style = MaterialTheme.typography.bodySmall)
                cache?.let { Text(it.label, style = MaterialTheme.typography.bodySmall) }
                val usage = com.brahmadeo.supertonic.tts.llm.LlmProviders.bookUsage()
                if (usage.isNotBlank()) Text(usage, style = MaterialTheme.typography.bodySmall)
                if (state.sounds.isNotEmpty()) Text("Параллельно: " + state.sounds, style = MaterialTheme.typography.bodySmall)
                Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.SpaceBetween) {
                    Text("Прошло: ${elapsed / 60} мин ${elapsed % 60} с", style = MaterialTheme.typography.bodySmall)
                    OutlinedButton(onClick = BookPreparation::stop) { Text("Остановить") }
                }
            }
        }
    }

    @Composable private fun BookToggle(label: String, checked: Boolean, change: (Boolean) -> Unit) {
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween) {
            Text(label, Modifier.weight(1f).padding(end = 12.dp)); Switch(checked, change)
        }
    }

    override fun onPause() {
        super.onPause()
        if (::voicePreview.isInitialized) voicePreview.stop()
    }

    override fun onDestroy() {
        if (::voicePreview.isInitialized) voicePreview.close()
        super.onDestroy()
    }

    private fun import(uri: Uri): String {
        val maxBytes = com.brahmadeo.supertonic.tts.books.BookArchive.MAX_BYTES
        val size = contentResolver.openAssetFileDescriptor(uri, "r")?.use { it.length } ?: -1L
        require(size <= maxBytes) { "файл больше ${maxBytes / 1024 / 1024} МБ" }
        val temp = File.createTempFile("book-import-", ".mytts-book", cacheDir)
        try {
            contentResolver.openInputStream(uri)?.use { input ->
                temp.outputStream().use { out ->
                    val buf = ByteArray(65_536)
                    var total = 0L
                    while (true) {
                        val n = input.read(buf)
                        if (n <= 0) break
                        total += n
                        require(total <= maxBytes) { "файл больше ${maxBytes / 1024 / 1024} МБ" }
                        out.write(buf, 0, n)
                    }
                }
            } ?: error("файл не читается")
            val id = com.brahmadeo.supertonic.tts.books.BookArchive.import(this, temp)
            changed()
            return BookLibrary.get(this, id)?.title.orEmpty()
        } finally { temp.delete() }
    }

    /** Paragraphs prepared before the change would keep old voices: prepared text, roles and audio are redone. */
    private fun changed() {
        BookMatcher.forgetAll()
        com.brahmadeo.supertonic.tts.books.BookVoices.clear()
        com.brahmadeo.supertonic.tts.utils.SpeechPreparationCache.clear()
    }

    /** The book's .mytts-book container in cache/books (one at a time), or null. */
    private fun pack(book: BookLibrary.Entry): File? {
        val dir = File(cacheDir, "books").apply { mkdirs(); listFiles()?.forEach { it.delete() } }
        val file = File(dir, book.title.replace(Regex("[^\\p{L}\\p{N}._-]+"), "_").take(80) + ".mytts-book")
        return file.takeIf { com.brahmadeo.supertonic.tts.books.BookArchive.export(this, book.id, it) }
    }

    private fun share(file: File) {
        val uri = FileProvider.getUriForFile(this, "$packageName.fileprovider", file)
        startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).apply {
            type = "application/octet-stream"
            putExtra(Intent.EXTRA_STREAM, uri)
            addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        }, "Поделиться книгой"))
    }
}

/** Перед созданием звуков книги: хватит ли памяти, чтобы считать их на NPU. Не хватает — сколько, что делать и одна
 * кнопка «Освободить память» (Shizuku или root закрывают фоновые приложения, как смахнуть их из «Недавних»). */
@Composable
internal fun MemoryNote(context: android.content.Context) {
    val scope = rememberCoroutineScope()
    var status by remember { mutableStateOf(com.brahmadeo.supertonic.tts.ambience.AmbienceModel.memoryStatus(context)) }
    var freeing by remember { mutableStateOf(false) }
    var result by remember { mutableStateOf("") }
    val way = remember { com.brahmadeo.supertonic.tts.utils.MemoryRelief.way() }
    val st = status ?: return
    fun gb(mb: Long) = "%.1f".format(mb / 1024.0)
    Column(verticalArrangement = Arrangement.spacedBy(6.dp)) {
        if (st.shortMb == 0L) {
            Text("Память: свободно ${gb(st.availMb)} ГБ (+ ${gb(st.swapFreeMb)} ГБ подкачки) — для звуков на NPU (${st.what}) хватает.",
                style = MaterialTheme.typography.bodySmall)
            if (result.isNotEmpty()) Text(result, style = MaterialTheme.typography.bodySmall)
            return@Column
        }
        Text("⚠ Мало памяти для быстрой генерации звуков", style = MaterialTheme.typography.titleSmall)
        Text("Свободно ${gb(st.availMb)} ГБ (+ ${gb(st.swapFreeMb)} ГБ подкачки), ${st.what} на NPU нужно ${gb(st.needMb)} ГБ — " +
            "не хватает ~${gb(st.shortMb)} ГБ. Без этого звуки посчитает процессор: в 5–10 раз медленнее и горячее.",
            style = MaterialTheme.typography.bodySmall)
        Text(when (way) {
            com.brahmadeo.supertonic.tts.utils.MemoryRelief.Way.SHIZUKU ->
                "Нажмите «Освободить память» — Skaz через Shizuku закроет фоновые приложения."
            com.brahmadeo.supertonic.tts.utils.MemoryRelief.Way.ROOT ->
                "Нажмите «Освободить память» — Skaz через root закроет фоновые приложения. В первый раз Magisk спросит доступ — " +
                    "разрешите Skaz; в KernelSU или APatch заранее выдайте Skaz доступ root в их приложении."
            com.brahmadeo.supertonic.tts.utils.MemoryRelief.Way.MANUAL ->
                "Смахните ненужные приложения из «Недавних» и нажмите «Проверить снова». Чтобы это делалось одной кнопкой, " +
                    "установите Shizuku или выдайте Skaz root (в Magisk, KernelSU или APatch)."
        } + " Закрываются только фоновые: открытое приложение, музыка и всё с постоянным уведомлением остаются. Закрытые " +
            "останутся в «Недавних» и откроются с того же места; после генерации Skaz покажет их список.",
            style = MaterialTheme.typography.bodySmall)
        if (result.isNotEmpty()) Text(result, style = MaterialTheme.typography.bodySmall)
        Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            if (way != com.brahmadeo.supertonic.tts.utils.MemoryRelief.Way.MANUAL)
                Button(enabled = !freeing, onClick = {
                    freeing = true
                    scope.launch {
                        val ok = withContext(Dispatchers.IO) {
                            com.brahmadeo.supertonic.tts.utils.MemoryRelief.free(context).also { Thread.sleep(2000) } }
                        val names = com.brahmadeo.supertonic.tts.utils.MemoryRelief.closedNames(context)
                        result = if (!ok) com.brahmadeo.supertonic.tts.utils.MemoryRelief.lastError.orEmpty()
                            else if (names.isEmpty()) "Фоновых приложений для закрытия не нашлось."
                            else "Закрыто: ${names.take(10).joinToString(", ")}${if (names.size > 10) " и ещё ${names.size - 10}" else ""}."
                        status = com.brahmadeo.supertonic.tts.ambience.AmbienceModel.memoryStatus(context); freeing = false
                    }
                }) { Text(if (freeing) "Освобождаю…" else "Освободить память") }
            TextButton(onClick = { status = com.brahmadeo.supertonic.tts.ambience.AmbienceModel.memoryStatus(context) }) { Text("Проверить снова") }
        }
    }
}
