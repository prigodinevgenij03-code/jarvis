package com.jarvis.assistant.router

import android.annotation.SuppressLint
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.BatteryManager
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.provider.AlarmClock
import android.provider.MediaStore
import android.util.Log
import android.view.KeyEvent
import com.jarvis.assistant.R
import com.jarvis.assistant.Settings
import com.jarvis.assistant.accessibility.JarvisAccessibilityService
import com.jarvis.assistant.agent.SensitiveActions
import com.jarvis.assistant.ai.AiMode
import com.jarvis.assistant.ai.Connectivity
import com.jarvis.assistant.apps.AppAction
import com.jarvis.assistant.apps.ScreenItem
import com.jarvis.assistant.apps.YouTubeAction
import com.jarvis.assistant.contacts.ContactEntry
import com.jarvis.assistant.contacts.ContactMatcher
import com.jarvis.assistant.contacts.ContactResolver
import com.jarvis.assistant.contacts.PermissionActivity
import com.jarvis.assistant.contacts.PhoneNumber
import com.jarvis.assistant.memory.MemoryStore
import com.jarvis.assistant.memory.SensitiveFilter
import com.jarvis.assistant.runtime.EmbeddedRuntime
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import kotlin.math.roundToInt
import android.provider.Settings as AndroidSettings

/**
 * Runs [FastCommand]s with direct Android APIs: intents, AudioManager, the camera flash, media keys and the
 * accessibility service. No language model is involved. Each action reports what actually happened, and checks the
 * result where Android lets it (app in front, volume level, torch state, music playing) before saying it worked.
 *
 * Call [execute] from a worker thread: some actions wait briefly to verify the outcome.
 */
class FastActionExecutor(
    context: Context,
    private val settings: Settings,
    private val memory: () -> MemoryStore?,
) {
    /**
     * [handled] false means "not something I can do directly": the caller should hand the request to the model.
     * [app] and [how] tell which app was opened and how it was matched.
     */
    data class Result(
        val handled: Boolean,
        val success: Boolean,
        val message: String,
        val app: AppEntry? = null,
        val how: String = "",
        /** True when the action cannot be taken back (a call was placed). */
        val irreversible: Boolean = false,
    )

    private val app = context.applicationContext
    private val a11y get() = JarvisAccessibilityService.instance

    @Volatile private var appCache: Pair<Long, List<AppEntry>>? = null

    @Volatile private var torchOn = false
    @Volatile private var torchWatching = false
    private val torchCallback = object : CameraManager.TorchCallback() {
        override fun onTorchModeChanged(cameraId: String, enabled: Boolean) {
            torchOn = enabled
        }
    }

    private val resolver by lazy { ContactResolver(app) }

    /**
     * [asker] speaks a question and returns what the user answers (null if nothing). It is used for "which one?" and
     * "call her?" questions. Without it, actions that need an answer do nothing risky.
     */
    fun execute(cmd: FastCommand, asker: ((String) -> String?)? = null): Result = execute(cmd, {}, { true }, asker)

    fun execute(cmd: FastCommand, recordStep: (String) -> Unit, canAct: () -> Boolean = { true }, asker: ((String) -> String?)?): Result = try {
        if (!canAct()) Result(true, false, "Задача остановлена.") else run(cmd, recordStep, canAct, asker)
    } catch (e: SecurityException) {
        Log.w(TAG, "${cmd.javaClass.simpleName} not permitted", e)
        Result(true, false, "Android не разрешил выполнить действие.")
    } catch (e: Exception) {
        Log.w(TAG, "${cmd.javaClass.simpleName} failed", e)
        Result(true, false, "Не получилось выполнить команду.")
    }

    private fun run(cmd: FastCommand, recordStep: (String) -> Unit, canAct: () -> Boolean, asker: ((String) -> String?)?): Result = when (cmd) {
        is FastCommand.OpenApp -> openApp(cmd.query, canAct, asker)
        is FastCommand.OpenInstalledApp -> {
            val entry = installedApps().firstOrNull { it.packageName == cmd.packageName }
            if (entry == null) Result(true, false, app.getString(R.string.routine_app_missing))
            else launchApp(entry, "package", canAct, requireForeground = true)
        }
        is FastCommand.Press -> press(cmd.key)
        is FastCommand.Scroll -> withPhoneControl { svc ->
            val msg = svc.scroll(null, cmd.direction)
            Result(true, msg.startsWith("Scrolled"), if (msg.startsWith("Scrolled")) "Прокрутка выполнена." else msg)
        }
        is FastCommand.Volume -> volume(cmd)
        is FastCommand.Flashlight -> flashlight(cmd)
        is FastCommand.Media -> media(cmd.action)
        is FastCommand.WebSearch -> webSearch(cmd)
        is FastCommand.Guide -> {
            if (cmd.topic == null) Result(true, true, app.getString(R.string.guide_topics))
            else withPhoneControl { svc ->
                val target = if (cmd.topic != GuideTopic.NOTIFICATIONS) null else {
                    val apps = installedApps()
                    if (cmd.appName == "this app") {
                        val foreground = svc.rootInActiveWindow?.packageName?.toString()
                        val home = app.packageManager.resolveActivity(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_HOME),
                            PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName
                        apps.singleOrNull { it.packageName == foreground && it.packageName != home }
                    }
                    else apps.singleOrNull { Lexicon.normalize(it.label) == cmd.appName }
                }
                if (cmd.topic == GuideTopic.NOTIFICATIONS && target == null) Result(true, false, app.getString(R.string.guide_name_app))
                else {
                    val outcome = com.jarvis.assistant.accessibility.SettingsGuide(svc).run(cmd.topic, target?.packageName, canAct)
                    Result(true, outcome == R.string.guide_changed, app.getString(outcome))
                }
            }
        }
        is FastCommand.OpenSettings -> openSettings(cmd)
        FastCommand.OpenCamera -> {
            val ok = startIntent(Intent(MediaStore.INTENT_ACTION_STILL_IMAGE_CAMERA))
            Result(true, ok, if (ok) "Открываю камеру." else "Не удалось открыть камеру.")
        }
        is FastCommand.SetAlarm -> setAlarm(cmd)
        is FastCommand.SetTimer -> setTimer(cmd)
        is FastCommand.Dial -> {
            val ok = startIntent(Intent(Intent.ACTION_DIAL, Uri.parse("tel:" + Uri.encode(cmd.number))))
            Result(true, ok, if (ok) "Открыл набор номера. Нажмите кнопку вызова, чтобы позвонить." else "Не удалось открыть набор номера.")
        }
        is FastCommand.CallContact -> callContact(cmd.name, canAct, asker)
        is FastCommand.PlayYouTube -> if (settings.aiMode == AiMode.OFFLINE) Result(true, false, "Поиск YouTube доступен только в режиме онлайн или автоматически.") else playYouTube(cmd.query, recordStep, canAct)
        is FastCommand.TapText -> withPhoneControl { svc ->
            val msg = svc.tapByText(cmd.text, canAct)
            Result(true, msg.startsWith("Tapped"), if (msg.startsWith("Tapped")) "Элемент на экране нажат." else msg, irreversible = msg == "Tapped by you.")
        }
        is FastCommand.TypeText -> withPhoneControl { svc ->
            val msg = try { svc.typeText(null, cmd.text, false) } catch (e: IllegalStateException) { e.message ?: "Не выбрано поле ввода. Сначала нажмите на нужное поле." }
            Result(true, msg.startsWith("Typed"), if (msg.startsWith("Typed")) "Текст введён." else msg)
        }
        FastCommand.Screenshot -> withPhoneControl { svc ->
            val msg = svc.pressKey("screenshot")
            Result(true, msg.startsWith("Команда выполнена:"), if (msg.startsWith("Команда выполнена:")) "Делаю снимок экрана." else msg)
        }
        FastCommand.LockScreen -> withPhoneControl { svc ->
            val msg = svc.pressKey("lock")
            Result(true, msg.startsWith("Команда выполнена:"), if (msg.startsWith("Команда выполнена:")) "Блокирую экран." else msg)
        }
        is FastCommand.Ask -> ask(cmd.kind)
        is FastCommand.SetMode -> setMode(cmd.mode)
        is FastCommand.SetLanguage -> setLanguage(cmd.lang)
        is FastCommand.RuntimeControl -> runtimeControl(cmd.action)
    }

    // ---- Apps ----

    /** Launchable apps, cached for a short time so repeated commands are instant. */
    fun installedApps(): List<AppEntry> {
        val now = SystemClock.elapsedRealtime()
        appCache?.let { if (now - it.first < APP_CACHE_MS) return it.second }
        val pm = app.packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val list = pm.queryIntentActivities(launcher, PackageManager.MATCH_ALL)
            .map { AppEntry(it.loadLabel(pm).toString(), it.activityInfo.packageName, it.activityInfo.name) }
            .distinctBy { it.packageName }
        appCache = now to list
        return list
    }

    private fun openApp(query: String, canAct: () -> Boolean, asker: ((String) -> String?)?): Result {
        val m = AppMatcher.match(query, installedApps()) { phrase -> runCatching { memory()?.appAlias(phrase) }.getOrNull() }
        val entry = m.app
        if (entry == null) {
            if (m.ambiguous.isNotEmpty()) {
                return Result(true, false, "Какое приложение открыть: ${m.ambiguous.joinToString(" или ") { it.label }}? Назовите полное название.")
            }
            m.notInstalled?.let { return Result(true, false, "Приложение «${it}» не установлено на этом телефоне.") }
            return Result(false, false, "")
        }
        // A match that only "sounds like" the name is confirmed first. A yes teaches Jarvis the name for next time.
        if (m.how == "sound" && asker != null) {
            val answer = asker("Вы имели в виду «${entry.label}»?")
            if (!SensitiveActions.isYes(answer)) return Result(true, true, "Хорошо, не буду открывать это приложение.")
            if (!canAct()) return Result(true, false, "Задача остановлена.")
            learnAlias(query, entry)
        }
        return launchApp(entry, m.how, canAct)
    }

    private fun launchApp(entry: AppEntry, how: String, canAct: () -> Boolean, requireForeground: Boolean = false): Result {
        val svc = a11y
        if (!canAct()) return Result(true, false, "Задача остановлена.")
        val started = if (svc != null) svc.openPackage(entry.packageName, entry.activity) else startLaunchIntent(entry.packageName)
        if (!started) return Result(true, false, "Не удалось открыть приложение «${entry.label}».", entry, how)
        if (svc == null) {
            return Result(true, false, "Я попытался открыть «${entry.label}». Включите управление телефоном в приложении Джарвис, чтобы я мог надёжно запускать приложения.", entry, how)
        }
        val shown = svc.waitForForeground(entry.packageName, FOREGROUND_WAIT_MS)
        val msg = if (shown) "Открыл приложение «${entry.label}»." else "Попросил Android открыть «${entry.label}», но не смог подтвердить, что оно вышло на передний план."
        return Result(true, shown || !requireForeground, msg, entry, how)
    }

    private fun startLaunchIntent(pkg: String): Boolean {
        val intent = app.packageManager.getLaunchIntentForPackage(pkg) ?: return false
        return startIntent(intent)
    }

    // ---- Navigation and screen ----

    private fun press(key: String): Result = withPhoneControl { svc ->
        val msg = svc.pressKey(key)
        val ok = msg.startsWith("Команда выполнена:")
        val say = when (key) {
            "back" -> "Возвращаюсь назад."
            "home" -> "Главный экран."
            "recents" -> "Последние приложения."
            "notifications" -> "Уведомления."
            "quick_settings" -> "Быстрые настройки."
            else -> "Готово."
        }
        Result(true, ok, if (ok) say else "Не удалось выполнить действие.")
    }

    private inline fun withPhoneControl(block: (JarvisAccessibilityService) -> Result): Result {
        val svc = a11y ?: return Result(true, false, "Сначала включите управление телефоном в приложении Джарвис.")
        return block(svc)
    }

    // ---- Sound, flashlight, media ----

    private fun volume(cmd: FastCommand.Volume): Result {
        val am = app.getSystemService(AudioManager::class.java)
        val stream = AudioManager.STREAM_MUSIC
        val max = am.getStreamMaxVolume(stream).coerceAtLeast(1)
        when (cmd.change) {
            VolumeChange.UP -> am.adjustStreamVolume(stream, AudioManager.ADJUST_RAISE, AudioManager.FLAG_SHOW_UI)
            VolumeChange.DOWN -> am.adjustStreamVolume(stream, AudioManager.ADJUST_LOWER, AudioManager.FLAG_SHOW_UI)
            VolumeChange.MUTE -> am.adjustStreamVolume(stream, AudioManager.ADJUST_MUTE, AudioManager.FLAG_SHOW_UI)
            VolumeChange.UNMUTE -> am.adjustStreamVolume(stream, AudioManager.ADJUST_UNMUTE, AudioManager.FLAG_SHOW_UI)
            VolumeChange.SET -> {
                val level = ((cmd.percent ?: 50) * max / 100f).roundToInt().coerceIn(0, max)
                am.setStreamVolume(stream, level, AudioManager.FLAG_SHOW_UI)
                if (am.getStreamVolume(stream) != level) return Result(true, false, app.getString(R.string.routine_volume_failed))
            }
        }
        val percent = (am.getStreamVolume(stream) * 100f / max).roundToInt()
        return Result(true, true, if (am.isStreamMute(stream)) "Звук выключен." else "Громкость — $percent%.")
    }

    private fun flashlight(cmd: FastCommand.Flashlight): Result {
        val cm = app.getSystemService(CameraManager::class.java)
        val cameraId = cm.cameraIdList.firstOrNull { id ->
            val c = cm.getCameraCharacteristics(id)
            c.get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true &&
                c.get(CameraCharacteristics.LENS_FACING) == CameraCharacteristics.LENS_FACING_BACK
        } ?: return Result(true, false, "На этом телефоне нет доступного фонарика.")
        if (!torchWatching) {
            cm.registerTorchCallback(torchCallback, Handler(Looper.getMainLooper()))
            torchWatching = true
            Thread.sleep(200) // the callback reports the current state shortly after registering
        }
        val want = cmd.on ?: !torchOn
        cm.setTorchMode(cameraId, want)
        waitUntil(800) { torchOn == want }
        return if (torchOn == want) Result(true, true, if (want) "Фонарик включён." else "Фонарик выключен.")
        else Result(true, false, "Не удалось ${if (want) "включить" else "выключить"} фонарик.")
    }

    private fun media(action: MediaAction): Result {
        val am = app.getSystemService(AudioManager::class.java)
        val playing = am.isMusicActive
        if (!playing && action != MediaAction.PLAY) {
            return Result(true, action == MediaAction.PAUSE, "Сейчас ничего не воспроизводится.")
        }
        val code = when (action) {
            MediaAction.PLAY -> KeyEvent.KEYCODE_MEDIA_PLAY
            MediaAction.PAUSE -> KeyEvent.KEYCODE_MEDIA_PAUSE
            MediaAction.NEXT -> KeyEvent.KEYCODE_MEDIA_NEXT
            MediaAction.PREVIOUS -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
        }
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
        return when (action) {
            MediaAction.PAUSE ->
                if (waitUntil(900) { !am.isMusicActive }) Result(true, true, "Воспроизведение приостановлено.")
                else Result(true, false, "Отправил команду паузы, но музыка всё ещё играет.")
            MediaAction.PLAY ->
                if (playing || waitUntil(1500) { am.isMusicActive }) Result(true, true, "Воспроизведение запущено.")
                else Result(true, false, "Отправил команду воспроизведения, но ничего не запустилось. Сначала откройте музыкальное приложение.")
            MediaAction.NEXT -> Result(true, true, "Следующий трек.")
            MediaAction.PREVIOUS -> Result(true, true, "Предыдущий трек.")
        }
    }

    private fun waitUntil(ms: Long, condition: () -> Boolean): Boolean {
        val end = SystemClock.elapsedRealtime() + ms
        while (true) {
            if (condition()) return true
            if (SystemClock.elapsedRealtime() >= end) return false
            Thread.sleep(60)
        }
    }

    // ---- Search, settings, clock ----

    private fun webSearch(cmd: FastCommand.WebSearch): Result {
        if (settings.aiMode == AiMode.OFFLINE) return Result(true, false, "Поиск в интернете доступен только в режиме онлайн или автоматически.")
        val q = URLEncoder.encode(cmd.query, "UTF-8")
        val youtube = cmd.site == "youtube"
        val url = if (youtube) "https://www.youtube.com/results?search_query=$q" else "https://www.google.com/search?q=$q"
        val ok = startIntent(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
        val where = if (youtube) "YouTube" else "Google"
        return Result(true, ok, if (ok) "Ищу «${cmd.query}» в сервисе $where." else "Не удалось начать поиск.")
    }

    private fun openSettings(cmd: FastCommand.OpenSettings): Result {
        val action = when (cmd.page) {
            "wifi" -> AndroidSettings.ACTION_WIFI_SETTINGS
            "bluetooth" -> AndroidSettings.ACTION_BLUETOOTH_SETTINGS
            "battery" -> AndroidSettings.ACTION_BATTERY_SAVER_SETTINGS
            "display" -> AndroidSettings.ACTION_DISPLAY_SETTINGS
            "sound" -> AndroidSettings.ACTION_SOUND_SETTINGS
            "location" -> AndroidSettings.ACTION_LOCATION_SOURCE_SETTINGS
            "airplane" -> AndroidSettings.ACTION_AIRPLANE_MODE_SETTINGS
            "hotspot", "data" -> AndroidSettings.ACTION_WIRELESS_SETTINGS
            "apps" -> AndroidSettings.ACTION_APPLICATION_SETTINGS
            "storage" -> AndroidSettings.ACTION_INTERNAL_STORAGE_SETTINGS
            "accessibility" -> AndroidSettings.ACTION_ACCESSIBILITY_SETTINGS
            "developer" -> AndroidSettings.ACTION_APPLICATION_DEVELOPMENT_SETTINGS
            "date" -> AndroidSettings.ACTION_DATE_SETTINGS
            "language" -> AndroidSettings.ACTION_LOCALE_SETTINGS
            "notification" -> "android.settings.ALL_APPS_NOTIFICATION_SETTINGS"
            else -> AndroidSettings.ACTION_SETTINGS
        }
        val ok = startIntent(Intent(action)) || startIntent(Intent(AndroidSettings.ACTION_SETTINGS))
        val name = when (cmd.page) {
            "wifi" -> "Wi-Fi"
            "bluetooth" -> "Bluetooth"
            "battery" -> "батарея"
            "display" -> "экран"
            "sound" -> "звук"
            "location" -> "геолокация"
            "airplane" -> "авиарежим"
            "hotspot" -> "точка доступа"
            "data" -> "мобильные данные"
            "apps" -> "приложения"
            "storage" -> "хранилище"
            "accessibility" -> "специальные возможности"
            "developer" -> "для разработчиков"
            "date" -> "дата и время"
            "language" -> "язык"
            "notification" -> "уведомления"
            else -> "общие"
        }
        return when {
            !ok -> Result(true, false, "Не удалось открыть настройки.")
            cmd.toggleRequested -> Result(true, true, "Android не позволяет приложениям менять параметр «$name» напрямую, поэтому я открыл его настройки.")
            else -> Result(true, true, "Открываю настройки: $name.")
        }
    }

    private fun setAlarm(cmd: FastCommand.SetAlarm): Result {
        val intent = Intent(AlarmClock.ACTION_SET_ALARM)
            .putExtra(AlarmClock.EXTRA_HOUR, cmd.hour)
            .putExtra(AlarmClock.EXTRA_MINUTES, cmd.minute)
            .putExtra(AlarmClock.EXTRA_MESSAGE, "Джарвис")
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        val ok = startIntent(intent)
        val label = "%02d:%02d".format(Locale.ROOT, cmd.hour, cmd.minute)
        return Result(true, ok, if (ok) "Будильник установлен на $label." else "Не удалось найти приложение часов, чтобы установить будильник.")
    }

    private fun setTimer(cmd: FastCommand.SetTimer): Result {
        val intent = Intent(AlarmClock.ACTION_SET_TIMER)
            .putExtra(AlarmClock.EXTRA_LENGTH, cmd.seconds)
            .putExtra(AlarmClock.EXTRA_MESSAGE, "Джарвис")
            .putExtra(AlarmClock.EXTRA_SKIP_UI, true)
        val ok = startIntent(intent)
        val label = durationLabelRu(cmd.seconds)
        return Result(true, ok, if (ok) "Таймер установлен на $label." else "Не удалось найти приложение часов, чтобы установить таймер.")
    }

    private fun durationLabelRu(seconds: Int): String {
        val hours = seconds / 3600
        val minutes = seconds / 60
        return when {
            seconds % 3600 == 0 -> "$hours ${pluralRu(hours, "час", "часа", "часов")}"
            minutes > 0 && seconds % 60 == 0 -> "$minutes ${pluralRu(minutes, "минута", "минуты", "минут")}"
            else -> "$seconds ${pluralRu(seconds, "секунда", "секунды", "секунд")}"
        }
    }

    private fun pluralRu(value: Int, one: String, few: String, many: String): String {
        val n = value % 100
        return when {
            n in 11..14 -> many
            value % 10 == 1 -> one
            value % 10 in 2..4 -> few
            else -> many
        }
    }

    // ---- Actions inside other apps ----

    /**
     * Searches YouTube in the YouTube app, taps the first real video result and checks whether sound starts. It reports
     * what it could confirm: a result picked, and audio playing. YouTube may show an ad first, ask to sign in, or change
     * its screens; in those cases the answer says so instead of claiming playback.
     */
    private fun playYouTube(rawQuery: String, recordStep: (String) -> Unit, canAct: () -> Boolean): Result {
        val query = YouTubeAction.cleanQuery(rawQuery)
        val svc = a11y ?: return Result(true, false, "Сначала включите управление телефоном в приложении Джарвис.")
        val installed = installedApps().any { it.packageName == YouTubeAction.packageName }
        if (!installed) {
            val url = "https://www.youtube.com/results?search_query=" + URLEncoder.encode(query, "UTF-8")
            val ok = startIntent(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
            return Result(true, ok, if (ok) "YouTube не установлен. Я нашёл «$query» в браузере, но не могу запустить там воспроизведение." else "Не удалось открыть YouTube.")
        }
        val search = Intent(Intent.ACTION_SEARCH).setPackage(YouTubeAction.packageName).putExtra(android.app.SearchManager.QUERY, query)
        if (!svc.launch(search)) return Result(true, false, "Не удалось открыть поиск YouTube.")
        recordStep("Requested a search in YouTube.")
        if (!svc.waitForForeground(YouTubeAction.packageName, 6_000)) {
            return Result(true, false, "Попросил YouTube найти «$query», но не смог подтвердить, что поиск открылся.")
        }
        recordStep("Opened YouTube.")
        val pick = waitForResult(svc, YouTubeAction, 8_000)
            ?: return Result(true, false, "YouTube показывает результаты по запросу «$query», но я не смог выбрать видео. Результаты уже на экране.")
        recordStep("Found a video in the search results.")
        if (!canAct()) return Result(true, false, "Задача остановлена.")
        val tapped = svc.tapVideoResult(pick.first, pick.second)
        if (tapped != "Видео открыто.") return Result(true, false, tapped)
        val am = app.getSystemService(AudioManager::class.java)
        recordStep("Tapped the video.")
        val title = pick.second
        return if (waitUntil(9_000) { am.isMusicActive }) Result(true, true, "Воспроизводится «$title».")
        else Result(true, false, "Открыл «$title», но не могу подтвердить воспроизведение. Возможно, видео загружается или показывает рекламу.")
    }

    /** Reads the screen every half second until [action] finds a result to tap. Returns the element id and a title. */
    private fun waitForResult(svc: JarvisAccessibilityService, action: AppAction, timeoutMs: Long): Pair<Int, String>? {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            val shot = svc.readScreen(150)
            if (shot.foregroundPackage == action.packageName) {
                val items = shot.elements.map { (id, node) ->
                    ScreenItem(id, (node.contentDescription ?: node.text)?.toString().orEmpty(), node.isClickable)
                }
                action.pickResult(items)?.let { return it.id to action.titleOf(it) }
            }
            Thread.sleep(500)
        }
        return null
    }

    // ---- Calling ----

    private fun askForPermissions() {
        startIntent(PermissionActivity.intent(app))
    }

    private fun callContact(name: String, canAct: () -> Boolean, asker: ((String) -> String?)?): Result {
        if (!resolver.hasContactsPermission()) {
            askForPermissions()
            return Result(true, false, "Чтобы позвонить контакту «$name», нужен доступ к контактам. Я открыл экран разрешений.")
        }
        val match = ContactMatcher.find(name, resolver.contacts())
        val contact: ContactEntry = when {
            match.matches.isEmpty() -> return Result(true, false, "Не нашёл контакт «$name» в адресной книге.")
            match.ambiguous -> {
                val options = match.matches.joinToString(" or ") { it.name }
                if (asker == null) return Result(true, false, "Контакту «$name» соответствуют варианты: $options. Назовите полное имя.")
                val answer = asker("Какой контакт выбрать: $options?")
                ContactMatcher.pick(answer.orEmpty(), match.matches)
                    ?: return Result(true, false, "Не уверен, кого вы имеете в виду, поэтому никому не звонил.")
            }
            else -> match.matches.single()
        }
        val number = ContactMatcher.bestNumber(contact) ?: return Result(true, false, "У контакта «${contact.name}» не сохранён номер телефона.")

        // A call is never placed on a guess: sound-alike matches are always confirmed, and so is everything else unless
        // the user turned confirmations off. Without a way to ask, the dialer is opened instead of calling.
        val weak = match.how in setOf("fuzzy", "sound", "prefix")
        if (settings.confirmSensitive || weak) {
            if (asker == null) return dialInstead(contact, number)
            val answer = asker("Call ${ContactMatcher.describe(contact, number)} at ${number.number}?")
            if (!SensitiveActions.isYes(answer)) return Result(true, true, "Хорошо, не буду звонить.")
        }
        if (!canAct()) return Result(true, false, "Задача остановлена.")
        return placeCall(contact, number)
    }

    private fun uriFor(n: PhoneNumber) = Uri.parse("tel:" + Uri.encode(n.number.filter { it.isDigit() || it == '+' }))

    private fun dialInstead(contact: ContactEntry, number: PhoneNumber): Result {
        val ok = startIntent(Intent(Intent.ACTION_DIAL, uriFor(number)))
        return Result(true, ok, if (ok) "Открыл набор номера контакта «${contact.name}». Нажмите кнопку вызова, чтобы позвонить." else "Не удалось открыть набор номера.")
    }

    // CALL_PHONE is checked through ContactResolver.hasCallPermission() just below; lint cannot see through that.
    @SuppressLint("MissingPermission")
    private fun placeCall(contact: ContactEntry, number: PhoneNumber): Result {
        if (!resolver.hasCallPermission()) {
            askForPermissions()
            val r = dialInstead(contact, number)
            return r.copy(message = if (r.success) "Пока нет разрешения на автоматический вызов, поэтому я открыл набор номера контакта «${contact.name}». Нажмите кнопку вызова самостоятельно." else r.message)
        }
        if (!startIntent(Intent(Intent.ACTION_CALL, uriFor(number)))) return Result(true, false, "Не удалось начать вызов контакта «${contact.name}».")
        if (!resolver.hasPhoneStatePermission()) {
            return Result(true, true, "Попросил Android позвонить контакту «${contact.name}», но не могу подтвердить соединение.", irreversible = true)
        }
        return if (waitUntil(7_000) { resolver.inCall() }) Result(true, true, "Звоню контакту «${contact.name}».", irreversible = true)
        else Result(true, false, "Попросил Android позвонить контакту «${contact.name}», но вызов не начался.", irreversible = true)
    }

    // ---- Things Jarvis can answer itself ----

    private fun ask(kind: QueryKind): Result = when (kind) {
        QueryKind.TIME -> Result(true, true, "Сейчас ${SimpleDateFormat("HH:mm", Locale.forLanguageTag("ru-RU")).format(Date())}.")
        QueryKind.DATE -> Result(true, true, "Сегодня ${SimpleDateFormat("EEEE, d MMMM", Locale.forLanguageTag("ru-RU")).format(Date())}.")
        QueryKind.BATTERY -> {
            val bm = app.getSystemService(BatteryManager::class.java)
            val level = bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
            Result(true, true, "Заряд аккумулятора — $level%${if (bm.isCharging) ", телефон заряжается" else ""}.")
        }
    }

    private fun setMode(mode: AiMode): Result {
        settings.aiMode = mode
        val msg = when (mode) {
            AiMode.AUTO -> "Автоматический режим. Для каждого запроса я сам выберу локальную или облачную модель."
            AiMode.ONLINE -> "Онлайн-режим. В первую очередь будут использоваться облачные модели."
            AiMode.OFFLINE -> "Автономный режим. Отвечать будет только локальная модель."
        }
        return Result(true, true, msg)
    }

    private fun runtimeControl(action: RuntimeAction): Result {
        val rt = EmbeddedRuntime.get(app)
        if (!rt.isSupported()) return Result(true, false, "В этой сборке нет встроенного движка локальной модели.")
        val s = rt.status
        return when (action) {
            RuntimeAction.DOWNLOAD -> when {
                rt.hasModel() -> Result(true, true, "Локальная модель уже установлена.")
                s.phase == EmbeddedRuntime.Phase.DOWNLOADING -> Result(true, true, "Модель уже скачивается${if (s.percent >= 0) ", готово ${s.percent}%" else ""}.")
                else -> {
                    val allowMobileData = settings.downloadModelOnMobile
                    rt.startDownloadIfNeeded(allowMobileData = allowMobileData)
                    when {
                        !Connectivity.isOnline(app) ->
                            Result(true, false, "Не удалось начать загрузку. Подключитесь к интернету и повторите команду.")
                        Connectivity.isMetered(app) && !allowMobileData ->
                            Result(true, false, "Не начал загрузку модели размером около 1 ГБ: загрузка через мобильную сеть отключена. Подключитесь к Wi-Fi или разрешите загрузку через мобильную сеть в настройках.")
                        else ->
                            Result(true, true, "Начинаю загрузку локальной модели размером около 1 ГБ. Сообщу, когда она будет готова.")
                    }
                }
            }
            RuntimeAction.STATUS -> Result(true, true, when (s.phase) {
                EmbeddedRuntime.Phase.RUNNING -> "Локальная модель работает."
                EmbeddedRuntime.Phase.STARTING -> "Запускаю локальную модель."
                EmbeddedRuntime.Phase.DOWNLOADING -> "Скачиваю локальную модель${if (s.percent >= 0) ": ${s.percent}%" else ""}."
                EmbeddedRuntime.Phase.NO_MODEL -> "Локальная модель ещё не скачана. Скажите: «Скачай локальную модель»."
                EmbeddedRuntime.Phase.FAILED -> "Проблема с локальной моделью. ${s.detail}"
                EmbeddedRuntime.Phase.STOPPED -> "Локальная модель установлена и запустится при необходимости."
                EmbeddedRuntime.Phase.NO_BINARY -> "В этой сборке нет встроенного движка локальной модели."
            })
        }
    }

    private fun setLanguage(lang: String): Result {
        settings.speechLanguage = lang
        return when (lang) {
            "hi" -> Result(true, true, "В этой версии доступен только русский язык. Распознавание команд работает локально на телефоне.")
            "ru" -> Result(true, true, "Русский язык включён. Распознавание речи работает локально на телефоне.")
            else -> Result(true, true, "В этой версии доступен только русский язык. Распознавание команд работает локально на телефоне.")
        }
    }

    // ---- Memory ----

    /** Carries out a memory request. Only called for sentences the user spoke. */
    fun handleMemory(intent: MemoryIntent): Result {
        val store = memory() ?: return Result(true, false, "Память сейчас недоступна.")
        return when (intent) {
            is MemoryIntent.TeachApp -> teach(store, intent)
            is MemoryIntent.TeachPhrase -> {
                if (SensitiveFilter.isSensitiveScreenText(intent.phrase) || SensitiveFilter.isSensitiveScreenText(intent.meaning)) Result(true, false, SensitiveFilter.REFUSAL)
                else {
                    store.addPhraseCorrection(intent.phrase, intent.meaning)
                    Result(true, true, "Запомнил. Когда услышу «${intent.phrase}», буду понимать «${intent.meaning}».")
                }
            }
            is MemoryIntent.Remember -> {
                if (SensitiveFilter.isSensitiveScreenText(intent.text)) return Result(true, false, SensitiveFilter.REFUSAL)
                val id = store.addFact(intent.text, intent.style)
                if (id >= 0) Result(true, true, if (intent.style) "Хорошо, учту это." else "Хорошо, запомню.")
                else Result(true, false, "Не удалось сохранить запись.")
            }
            is MemoryIntent.Forget -> {
                val n = store.forget(intent.what)
                if (n > 0) Result(true, true, "Удалил $n ${pluralRu(n, "запись", "записи", "записей")} из памяти.")
                else Result(true, true, "У меня нет сохранённых сведений об этом.")
            }
            MemoryIntent.ListAll -> {
                val items = store.all()
                if (items.isEmpty()) Result(true, true, "Пока я ничего не сохранил.")
                else Result(true, true, "В памяти сохранено ${items.size} ${pluralRu(items.size, "запись", "записи", "записей")}. " +
                    "Последние записи: ${items.take(3).joinToString("; ") { it.title }}. Откройте раздел «Память» в Джарвисе, чтобы посмотреть или изменить их.")
            }
        }
    }

    private fun teach(store: MemoryStore, t: MemoryIntent.TeachApp): Result {
        if (SensitiveFilter.isSensitiveScreenText(t.phrase) || SensitiveFilter.isSensitiveScreenText(t.target)) {
            return Result(true, false, SensitiveFilter.REFUSAL)
        }
        val apps = installedApps()
        val target = AppMatcher.match(t.target, apps)
        val entry = target.app
        if (entry == null) {
            return if (target.ambiguous.isNotEmpty()) {
                Result(true, false, "Запрос «${t.target}» подходит к нескольким приложениям: ${target.ambiguous.joinToString(" и ") { it.label }}. Назовите приложение полностью.")
            } else {
                Result(true, false, "Не нашёл приложение «${t.target}», поэтому не сохранил эту команду.")
            }
        }
        val already = AppMatcher.match(t.phrase, apps) { runCatching { store.appAlias(it) }.getOrNull() }.app
        if (already?.packageName == entry.packageName) {
            return Result(true, true, "Я уже понимаю «${t.phrase}» как «${entry.label}».")
        }
        store.addAlias(t.phrase, entry.packageName, entry.label)
        return Result(true, true, "Запомнил. Когда вы скажете «${t.phrase}», я открою «${entry.label}».")
    }

    /** Saves "[phrase] -> [entry]" after the user repeated a failed command with the right name. */
    fun learnAlias(phrase: String, entry: AppEntry) {
        runCatching { memory()?.addAlias(phrase, entry.packageName, entry.label) }
    }

    // ---- helpers ----

    private fun startIntent(intent: Intent): Boolean {
        a11y?.let { return it.launch(intent) }
        return try {
            app.startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            true
        } catch (_: ActivityNotFoundException) {
            false
        } catch (_: RuntimeException) {
            false
        }
    }

    companion object {
        private const val TAG = "FastAction"
        private const val APP_CACHE_MS = 30_000L
        private const val FOREGROUND_WAIT_MS = 3_000L
    }
}
