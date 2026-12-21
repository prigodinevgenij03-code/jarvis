package com.jarvis.assistant.accessibility

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.content.ActivityNotFoundException
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.app.KeyguardManager
import com.jarvis.assistant.apps.ScreenItem
import com.jarvis.assistant.apps.YouTubeAction
import com.jarvis.assistant.agent.SensitiveActions
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.annotation.RequiresApi
import com.jarvis.assistant.Settings
import com.jarvis.assistant.service.JarvisService
import java.io.ByteArrayOutputStream
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

/**
 * The agent's hands and eyes. Android only lets an accessibility service read other apps'
 * screens and inject taps, so every phone action goes through here.
 */
class JarvisAccessibilityService : AccessibilityService() {

    @Volatile private var snapshot: ScreenSnapshot? = null

    private data class ReviewedClick(val node: AccessibilityNodeInfo, val clicked: CountDownLatch = CountDownLatch(1))
    @Volatile private var review: ReviewedClick? = null

    /** The task island shown at the top of the screen while Jarvis works. */
    val island by lazy { com.jarvis.assistant.ui.TaskIsland(this) }

    /** The floating bubble shown over other apps (tap to talk). */
    val bubble by lazy { com.jarvis.assistant.ui.FloatingBubble(this) }

    private val bubbleSetting = android.content.SharedPreferences.OnSharedPreferenceChangeListener { _, key ->
        if (key == "bubble") bubble.refresh()
    }

    /** Hides the bubble when the screen goes off and brings it back after unlocking. */
    private val lockWatcher = object : android.content.BroadcastReceiver() {
        override fun onReceive(context: android.content.Context, intent: Intent) {
            // The keyguard may lock a few seconds after the screen goes off, so the bubble waits for an unlock.
            bubble.awaitingUnlock = intent.action == Intent.ACTION_SCREEN_OFF
            bubble.refresh()
        }
    }

    override fun onCreate() {
        super.onCreate()
        getSharedPreferences("jarvis", MODE_PRIVATE).registerOnSharedPreferenceChangeListener(bubbleSetting)
        androidx.core.content.ContextCompat.registerReceiver(
            this, lockWatcher,
            android.content.IntentFilter().apply { addAction(Intent.ACTION_SCREEN_OFF); addAction(Intent.ACTION_USER_PRESENT) },
            androidx.core.content.ContextCompat.RECEIVER_NOT_EXPORTED,
        )
    }

    override fun onServiceConnected() {
        instance = this
        // An enabled accessibility service is a good moment to make sure the listener is running.
        if (Settings(this).wakeWordEnabled) runCatching { JarvisService.startIfSwitchedOn(this) }
        bubble.foreground = foregroundApp()
        bubble.refresh()
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        // A new screen or app: the bubble hides inside Jarvis and shows elsewhere.
        if ((event?.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED || event?.eventType == AccessibilityEvent.TYPE_WINDOWS_CHANGED) &&
            Settings(this).showBubble) {
            val app = foregroundApp()
            if (app != null && app != bubble.foreground) { bubble.foreground = app; bubble.refresh() }
        }
        val pending = review ?: return
        if (event?.eventType == AccessibilityEvent.TYPE_VIEW_CLICKED &&
            event.windowId == pending.node.windowId && event.source == pending.node) pending.clicked.countDown()
    }
    override fun onInterrupt() = Unit

    override fun onDestroy() {
        runCatching { island.hide() }
        runCatching { bubble.hide() }
        runCatching { getSharedPreferences("jarvis", MODE_PRIVATE).unregisterOnSharedPreferenceChangeListener(bubbleSetting) }
        runCatching { unregisterReceiver(lockWatcher) }
        if (instance === this) instance = null
        super.onDestroy()
    }

    /** The package of the app window that has focus (not the keyboard, the shade or an overlay). */
    private fun foregroundApp(): String? = runCatching {
        windows.firstOrNull { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_APPLICATION && it.isFocused }
            ?.root?.packageName?.toString()
    }.getOrNull()

    // ---- Observation ----

    private fun requireUnlocked() {
        check(!getSystemService(KeyguardManager::class.java).isKeyguardLocked) { "Разблокируйте телефон, чтобы продолжить." }
    }

    fun readScreen(maxElements: Int = 300): ScreenSnapshot {
        requireUnlocked()
        return ScreenReader.capture(this, maxElements).also { snapshot = it }
    }

    private fun element(id: Int): AccessibilityNodeInfo {
        requireUnlocked()
        val seen = snapshot ?: error("Read the screen again.")
        val node = seen.elements[id] ?: error("Element unavailable.")
        check(node.refresh() && node.isVisibleToUser) { "The screen changed. Use the new screen list." }
        return node
    }

    /** The text or description of element [id] on the last screen read ("" if unknown). */
    fun labelOf(id: Int): String {
        val n = snapshot?.elements?.get(id) ?: return ""
        return (n.text ?: n.contentDescription)?.toString().orEmpty()
    }

    /** Screenshot as JPEG, scaled so its width is at most [maxWidth]. Returns bytes and the scale used. */
    @RequiresApi(Build.VERSION_CODES.R)
    fun screenshot(maxWidth: Int = 720): Pair<ByteArray, Float> {
        requireUnlocked()
        check(Settings(this).allowScreenshots) { "Снимки экрана отключены в настройках." }
        // A screenshot contains pixels, not just accessible labels. Fail closed if any visible window
        // contains a password, verification code, card/account number or other value flagged as private.
        val windowsToInspect = runCatching {
            windows.filterNot { window ->
                window.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_ACCESSIBILITY_OVERLAY
            }
        }.getOrElse { throw IllegalStateException("Не удалось безопасно проверить видимые окна.") }
        check(windowsToInspect.isNotEmpty()) { "Снимок экрана заблокирован: не удалось безопасно проверить содержимое дисплея." }
        val privateContentVisible = windowsToInspect.any { window ->
            runCatching {
                val root = window.root ?: return@runCatching true
                ScreenReader.containsSensitiveContent(root, failClosedOnLimit = true, blockNonEmptyEditable = true)
            }.getOrDefault(true)
        }
        check(!privateContentVisible) { "Снимок экрана заблокирован, пока на экране видна личная информация." }
        val latch = CountDownLatch(1)
        var result: Pair<ByteArray, Float>? = null
        var error: String? = null
        // The whole display, like the element list, so dialogs and the keyboard are in the picture too.
        takeScreenshot(android.view.Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(shot: ScreenshotResult) {
                val hw = Bitmap.wrapHardwareBuffer(shot.hardwareBuffer, shot.colorSpace)
                val full = hw?.copy(Bitmap.Config.ARGB_8888, false)
                shot.hardwareBuffer.close()
                if (full == null) { error = "Не удалось обработать снимок экрана."; latch.countDown(); return }
                val scale = (maxWidth.toFloat() / full.width).coerceAtMost(1f)
                val scaled = Bitmap.createScaledBitmap(full, (full.width * scale).toInt(), (full.height * scale).toInt(), true)
                val bytes = ByteArrayOutputStream().also { scaled.compress(Bitmap.CompressFormat.JPEG, 70, it) }.toByteArray()
                result = bytes to scale
                latch.countDown()
            }

            override fun onFailure(errorCode: Int) {
                error = "Не удалось сделать снимок экрана (код $errorCode)."
                latch.countDown()
            }
        })
        latch.await(5, TimeUnit.SECONDS)
        return result ?: throw IllegalStateException(error ?: "Время ожидания снимка экрана истекло.")
    }

    // ---- Actions ----

    /**
     * Taps element [id]. Sensitive actions, unlabeled controls, switches and checkboxes always require the person
     * to review the displayed control and perform the final tap physically. There is no caller-supplied bypass.
     */
    fun tap(id: Int, canAct: () -> Boolean): String {
        val node = element(id)
        if (!canAct()) return "Задача остановлена."
        if (node.isEditable) {
            return if (node.performAction(AccessibilityNodeInfo.ACTION_FOCUS) || node.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                "Поле ввода выбрано." else "Не удалось активировать поле ввода."
        }

        // Resolve the actual clickable ancestor before deciding whether the tap is safe. A benign child
        // label must not hide a sensitive parent action such as "Transfer" or "Send".
        var target: AccessibilityNodeInfo? = node
        val labels = mutableListOf<String>()
        while (target != null) {
            labels += (target.text ?: target.contentDescription)?.toString().orEmpty()
            if (target.isClickable) break
            target = target.parent
        }
        val displayLabel = labels.filter { it.isNotBlank() }.distinct().joinToString(" / ").ifBlank { "неизвестный элемент" }
        val checkable = node.isCheckable || target?.isCheckable == true
        if (SensitiveActions.needsManualReview(labels, checkable)) {
            return waitForUserTap(target ?: node, displayLabel, canAct)
        }
        if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) return "Tapped [$id]."

        // Do not fall back to coordinate gestures: their effect cannot be reliably reviewed.
        return SensitiveActions.MANUAL
    }

    /** The label of the smallest listed element under the point (x, y), for checking what a tap there would press. */
    fun labelAt(x: Float, y: Float): String {
        val r = Rect()
        val hit = snapshot?.elements?.values?.filter { n -> n.getBoundsInScreen(r); r.contains(x.toInt(), y.toInt()) }
            ?.minByOrNull { n -> n.getBoundsInScreen(r); r.width().toLong() * r.height() } ?: return ""
        return (hit.text ?: hit.contentDescription)?.toString().orEmpty()
    }

    /** Taps the screen point (x, y), for things the element list doesn't show (seen in a screenshot). */
    fun tapPoint(x: Float, y: Float): String = SensitiveActions.MANUAL

    fun longPress(id: Int): String {
        element(id) // Verify the requested element is still present, but do not perform an unreviewed long press.
        return SensitiveActions.MANUAL
    }

    fun swipe(x1: Float, y1: Float, x2: Float, y2: Float, durationMs: Long): Boolean {
        requireUnlocked()
        // Raw swipes can archive, delete, or trigger other irreversible actions in third-party apps.
        return false
    }


    /** The person performs the final click. A matching event resumes observation exactly once. */
    private fun waitForUserTap(node: AccessibilityNodeInfo, label: String, canAct: () -> Boolean): String {
        var target = node
        while (!target.isClickable) target = target.parent ?: return SensitiveActions.MANUAL
        val pending = ReviewedClick(target)
        review = pending
        try {
            android.os.Handler(mainLooper).post {
                if (canAct() && review === pending) android.widget.Toast.makeText(this,
                    "Проверьте экран и нажмите «${label.take(60).ifBlank { "этот элемент" }}», чтобы продолжить.", android.widget.Toast.LENGTH_LONG).show()
            }
            val end = SystemClock.elapsedRealtime() + 30_000
            while (canAct() && SystemClock.elapsedRealtime() < end) {
                requireUnlocked()
                if (pending.clicked.await(150, TimeUnit.MILLISECONDS)) return "Tapped by you."
                if (rootInActiveWindow?.windowId != node.windowId) break
            }
            return SensitiveActions.MANUAL
        } finally {
            review = null
        }
    }

    fun tapVideoResult(id: Int, title: String): String {
        val node = element(id)
        val item = ScreenItem(id, (node.contentDescription ?: node.text)?.toString().orEmpty(), node.isClickable)
        check(node.packageName == YouTubeAction.packageName && YouTubeAction.pickResult(listOf(item)) == item &&
            YouTubeAction.titleOf(item) == title) { "Результат YouTube изменился." }
        return if (node.performAction(AccessibilityNodeInfo.ACTION_CLICK)) "Видео открыто." else "Не удалось открыть видео."
    }

    /**
     * Types [text] into element [id] (or the focused field). [submit] presses Enter, which is done for search boxes only:
     * in a chat, Enter can send the message, which needs the person's confirmation like the Send button.
     */
    fun typeText(id: Int?, text: String, submit: Boolean): String {
        val target = id ?: readScreen().elements.entries.firstOrNull { it.value.isFocused && it.value.isEditable }?.key
            ?: findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { focused -> snapshot?.elements?.entries?.firstOrNull { it.value == focused }?.key }
            ?: error("Не выбрано поле ввода. Сначала нажмите на поле или укажите его идентификатор.")
        val node = element(target)
        check(node.isEditable) { "Элемент [$target] не является полем ввода." }
        if (com.jarvis.assistant.memory.SensitiveFilter.isSensitiveInput(text)) {
            return "Похоже, это пароль, код подтверждения или финансовые данные. Введите их самостоятельно на телефоне."
        }
        if (!node.isFocused) node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply { putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text) }
        if (!node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args)) return "Не удалось ввести текст в этот элемент."
        if (!submit) return "Typed text."
        if (!SensitiveActions.isSearchField(node)) {
            return "Текст введён. Клавиша Enter не нажата, поскольку она может отправить сообщение. Нажмите кнопку поиска вручную."
        }
        val entered = Build.VERSION.SDK_INT >= Build.VERSION_CODES.R &&
            node.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id)
        return if (entered) "Текст введён, поиск запущен." else "Текст введён, но поиск не запущен. Нажмите кнопку поиска вручную."
    }

    fun scroll(id: Int?, direction: String): String {
        if (id != null) {
            var target: AccessibilityNodeInfo? = element(id)
            while (target != null && !target.isScrollable) target = target.parent
            val action = if (direction == "down" || direction == "right") AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            if (target != null && target.performAction(action)) return "Scrolled $direction."
        }
        val scrollable = readScreen().elements.values.firstOrNull { it.isScrollable }
        val action = if (direction in setOf("down", "right")) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
        if (scrollable?.performAction(action) == true) return "Scrolled $direction."
        // Raw touch swipes are disabled because their effect cannot be reliably reviewed.
        return "Прокрутка недоступна в этом окне. Используйте видимые элементы прокрутки приложения."
    }

    fun pressKey(key: String): String {
        requireUnlocked()
        val action = when (key) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            "screenshot" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_TAKE_SCREENSHOT else return "Голосовое создание снимков экрана доступно начиная с Android 9."
            "lock" -> if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) GLOBAL_ACTION_LOCK_SCREEN else return "Голосовая блокировка экрана доступна начиная с Android 9."
            else -> return "Неизвестная клавиша: '$key'."
        }
        return if (performGlobalAction(action)) "Команда выполнена: $key." else "Не удалось выполнить команду: $key."
    }

    /** Launches the best-matching installed app by its visible name (or package name). */
    fun openApp(name: String): String {
        requireUnlocked()
        val pm = packageManager
        val launcher = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        val apps = pm.queryIntentActivities(launcher, PackageManager.MATCH_ALL)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
            .distinctBy { it.second }
        val q = name.trim().lowercase()
        val match = apps.firstOrNull { it.first.lowercase() == q || it.second.lowercase() == q }
            ?: apps.firstOrNull { it.first.lowercase().startsWith(q) }
            ?: apps.firstOrNull { it.first.lowercase().contains(q) || q.contains(it.first.lowercase()) }
            ?: return "Не найдено установленное приложение «$name». Среди установленных приложений: " +
                apps.map { it.first }.sorted().take(80).joinToString(", ")
        val intent = pm.getLaunchIntentForPackage(match.second)
            ?: return "У приложения «${match.first}» нет доступного экрана запуска."
        // Accessibility services are allowed to start activities from the background.
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
        return "Открыл приложение «${match.first}»."
    }

    /** Starts [intent] from the background (accessibility services are allowed to). False if nothing can handle it. */
    fun launch(intent: Intent): Boolean = try {
        requireUnlocked()
        startActivity(intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
        true
    } catch (_: ActivityNotFoundException) {
        false
    } catch (_: SecurityException) {
        false
    } catch (_: RuntimeException) {
        false
    }

    /**
     * Launches an app. Uses its launcher activity when that is known (works for apps without a default launch intent,
     * cloned apps and some manufacturer apps), otherwise the package's default launch intent.
     * True if Android accepted the launch (see [waitForForeground] to confirm).
     */
    fun openPackage(packageName: String, activity: String? = null): Boolean {
        if (activity != null) {
            val direct = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                .setClassName(packageName, activity).addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED)
            if (launch(direct)) return true
        }
        val intent = packageManager.getLaunchIntentForPackage(packageName) ?: return false
        return launch(intent.addFlags(Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED))
    }

    /** Waits until [packageName] is the app in front, up to [timeoutMs]. Must not be called on the main thread. */
    fun waitForForeground(packageName: String, timeoutMs: Long): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        while (SystemClock.elapsedRealtime() < deadline) {
            if (rootInActiveWindow?.packageName?.toString() == packageName) return true
            Thread.sleep(150)
        }
        return false
    }

    /** Taps the visible element whose text or description is [text]. */
    fun tapByText(text: String, canAct: () -> Boolean): String {
        val seen = readScreen()
        val matches = seen.elements.filterValues { (it.text ?: it.contentDescription)?.toString().equals(text, ignoreCase = true) }
        val id = matches.keys.singleOrNull() ?: return "Выберите нужный элемент непосредственно на телефоне."
        // A request to tap a control is not confirmation of the consequential action behind it.
        // Sensitive controls still require the separate on-screen manual confirmation path.
        return tap(id, canAct)
    }

    companion object {
        @Volatile var instance: JarvisAccessibilityService? = null
            private set
    }
}
