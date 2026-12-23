package com.jarvis.assistant.runtime

import android.annotation.SuppressLint
import android.content.Context
import android.os.SystemClock
import android.util.Log
import com.jarvis.assistant.BuildConfig
import com.jarvis.assistant.Settings
import com.jarvis.assistant.ai.Connectivity
import com.jarvis.assistant.ai.ServerHealth
import java.io.File
import java.net.Proxy
import java.util.UUID
import java.util.concurrent.TimeUnit
import okhttp3.OkHttpClient
import okhttp3.Request
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Runs the on-device model server (llama-server) as a child process of the app and keeps it healthy: starts it on
 * demand, reuses one that is already answering, restarts it after a crash or a hang (with a growing pause and a limit),
 * and stops it after a while without use to give the memory back. The binary ships inside the APK; the model file is
 * downloaded once, with progress, resume and verification.
 *
 * Android does not promise that any background process survives. This is a supervisor inside the app's own process,
 * shared by the assistant service and foreground text requests. The last owner releases the child.
 * Call the blocking methods from a worker thread.
 */
class EmbeddedRuntime private constructor(context: Context) {
    enum class Phase { NO_BINARY, NO_MODEL, DOWNLOADING, STOPPED, STARTING, RUNNING, FAILED }

    data class Status(val phase: Phase, val detail: String = "", val percent: Int = -1)

    private val app = context.applicationContext
    private val settings = Settings(app)
    private val lock = Any()
    private val downloadRunning = AtomicBoolean(false)
    @Volatile private var bundledInstallCancelled = false

    @Volatile private var process: Process? = null
    @Volatile private var socketFile: File? = null
    private val owners = mutableSetOf<Any>()
    private val socketFactory = RuntimeSocketFactory { socketFile?.path?.takeIf { process?.isAlive == true } }
    internal val client = OkHttpClient.Builder()
        .proxy(Proxy.NO_PROXY)
        .dns(object : okhttp3.Dns {
            override fun lookup(hostname: String) = listOf(java.net.InetAddress.getLoopbackAddress())
        })
        .socketFactory(socketFactory)
        .followRedirects(false)
        .retryOnConnectionFailure(false)
        .build()

    fun attach(owner: Any) { synchronized(lock) { owners.add(owner) } }

    fun detach(owner: Any) {
        synchronized(lock) {
            if (owners.remove(owner) && owners.isEmpty()) stop("last owner finished")
        }
    }

    @Volatile private var supervisor: Thread? = null
    @Volatile private var lastUse = SystemClock.elapsedRealtime()
    @Volatile private var crashes = 0
    @Volatile private var downloader: GgufDownloader? = null

    /** True while the model transfer is active; used by the foreground download service. */
    val isDownloadRunning: Boolean get() = downloadRunning.get()

    @Volatile var status: Status = Status(if (binary() == null) Phase.NO_BINARY else if (hasModel()) Phase.STOPPED else Phase.NO_MODEL)
        private set

    @Volatile var onStatus: ((Status) -> Unit)? = null

    private fun set(s: Status) {
        status = s
        onStatus?.invoke(s)
    }

    // ---- what is installed ----

    fun binary(): File? = File(app.applicationInfo.nativeLibraryDir, RuntimeConfig.BINARY).takeIf { it.isFile }

    fun isSupported(): Boolean = binary() != null

    fun modelFile(): File = File(File(app.filesDir, "models"), RuntimeConfig.MODEL_FILE)

    fun hasModel(): Boolean = GgufDownloader(
        "https://invalid.example/",
        modelFile(),
        expectedSha256 = RuntimeConfig.MODEL_SHA256,
    ).isComplete()

    fun baseUrl(): String = "http://localhost/v1"

    @Synchronized fun apiKey(): String = settings.runtimeApiKey.ifBlank { RuntimeConfig.newApiKey().also { settings.runtimeApiKey = it } }

    /** Marks the runtime as in use now, so the idle timer starts over. */
    fun touch() {
        lastUse = SystemClock.elapsedRealtime()
    }

    @SuppressLint("UsableSpace")
    private fun allocatableSpace(directory: File): Long = runCatching {
        val storage = app.getSystemService(android.os.storage.StorageManager::class.java)
        storage.getAllocatableBytes(storage.getUuidForPath(directory))
    }.getOrElse { directory.usableSpace }

    // ---- model download ----

    /**
     * Downloads the model if it is missing. Returns at once; progress arrives through [onStatus]. Does nothing if a
     * download is already running, the model is present, or there is no usable connection. On mobile data it waits
     * for [allowMobileData] (the user's choice) because the file is about 1 GB.
     */
    fun startDownloadIfNeeded(allowMobileData: Boolean) {
        if (hasModel()) { if (status.phase == Phase.NO_MODEL) set(Status(Phase.STOPPED)); return }

        // The preloaded APK contains the exact model asset. Install it locally without network access.
        if (BuildConfig.BUNDLED_QWEN) {
            if (!downloadRunning.compareAndSet(false, true)) return
            bundledInstallCancelled = false
            Thread({
                try {
                    installBundledModel()
                } finally {
                    downloadRunning.set(false)
                }
            }, "jarvis-bundled-qwen-install").apply { isDaemon = true }.start()
            return
        }

        if (!Connectivity.isOnline(app)) { set(Status(Phase.NO_MODEL, "Подключитесь к интернету, чтобы скачать локальную модель Qwen.")); return }
        if (!allowMobileData && Connectivity.isMetered(app)) {
            set(Status(Phase.NO_MODEL, "Модель Qwen весит около 1 ГБ. Подключитесь к Wi-Fi или разрешите загрузку через мобильную сеть в настройках."))
            return
        }
        if (!downloadRunning.compareAndSet(false, true)) return
        Thread({
            try {
                downloadNow(allowMobileData)
            } finally {
                downloadRunning.set(false)
            }
        }, "jarvis-model-download").apply { isDaemon = true }.start()
    }

    fun cancelDownload() {
        bundledInstallCancelled = true
        downloader?.cancel()
    }

    /**
     * Copies the model embedded in the preloaded APK into private app storage.
     * The checksum is checked again after extraction before the runtime can start.
     */
    private fun installBundledModel() {
        val target = modelFile()
        val part = File(target.path + ".installing")
        val marker = File(target.path + ".ok")
        target.parentFile?.mkdirs()
        if (part.exists() && !part.delete()) {
            set(Status(Phase.NO_MODEL, "Не удалось удалить временный файл предыдущей установки Qwen."))
            return
        }
        val requiredSpace = RuntimeConfig.MODEL_SIZE_BYTES + 128L * 1024L * 1024L
        val availableSpace = allocatableSpace(target.parentFile ?: app.filesDir)
        if (availableSpace < requiredSpace) {
            val missingMb = ((requiredSpace - availableSpace + 1024L * 1024L - 1) / (1024L * 1024L)).coerceAtLeast(1L)
            set(Status(Phase.NO_MODEL, "Недостаточно места для встроенной Qwen. Освободите ещё не менее $missingMb МБ."))
            return
        }
        set(Status(Phase.DOWNLOADING, "Устанавливаю встроенную модель Qwen", 0))
        try {
            app.assets.open("models/${RuntimeConfig.MODEL_FILE}").buffered().use { input ->
                part.outputStream().buffered().use { output ->
                    val buffer = ByteArray(1024 * 1024)
                    var copied = 0L
                    while (true) {
                        if (bundledInstallCancelled) throw java.util.concurrent.CancellationException("Установка остановлена")
                        val count = input.read(buffer)
                        if (count < 0) break
                        output.write(buffer, 0, count)
                        copied += count
                        val percent = (copied * 100 / RuntimeConfig.MODEL_SIZE_BYTES).toInt().coerceIn(0, 100)
                        set(Status(Phase.DOWNLOADING, "Устанавливаю встроенную модель Qwen", percent))
                    }
                }
            }

            if (part.length() != RuntimeConfig.MODEL_SIZE_BYTES) {
                throw java.io.IOException("Встроенная модель имеет неверный размер.")
            }
            if (!GgufDownloader.hasGgufHeader(part)) {
                throw java.io.IOException("Встроенный файл не является моделью GGUF.")
            }
            if (GgufDownloader.sha256Of(part) != RuntimeConfig.MODEL_SHA256) {
                throw java.io.IOException("Контрольная сумма встроенной модели не совпала.")
            }

            marker.delete()
            if (target.exists() && !target.delete()) throw java.io.IOException("Не удалось заменить файл модели.")
            if (!part.renameTo(target)) throw java.io.IOException("Не удалось сохранить модель в память приложения.")
            marker.writeText("${target.length()}:${RuntimeConfig.MODEL_SHA256}")
            set(Status(Phase.STOPPED, "Встроенная модель Qwen установлена"))
        } catch (e: Exception) {
            part.delete()
            if (e is java.util.concurrent.CancellationException) {
                set(Status(Phase.NO_MODEL, "Установка встроенной модели остановлена. Её можно запустить повторно."))
            } else {
                Log.e(TAG, "Could not install bundled Qwen model", e)
                set(Status(Phase.NO_MODEL, "Не удалось установить встроенную Qwen: ${e.message ?: "ошибка чтения APK"}"))
            }
        }
    }

    private fun downloadNow(allowMobileData: Boolean) {
        var lastReason = "Не удалось скачать локальную модель Qwen. Повторите попытку позже."
        for (url in RuntimeConfig.MODEL_URLS) {
            val target = modelFile()
            val d = GgufDownloader(
                url,
                target,
                expectedSha256 = RuntimeConfig.MODEL_SHA256,
                expectedSize = RuntimeConfig.MODEL_SIZE_BYTES,
                freeSpace = { allocatableSpace(target.parentFile ?: app.filesDir) },
            )
            downloader = d
            var lastPct = -1
            var pausedForMeteredNetwork = false
            val result = d.download(
                onProgress = { done, total ->
                    if (!allowMobileData && Connectivity.isMetered(app)) {
                        pausedForMeteredNetwork = true
                        d.cancel()
                    } else {
                        val pct = if (total > 0) (done * 100 / total).toInt() else -1
                        if (pct != lastPct) { lastPct = pct; set(Status(Phase.DOWNLOADING, "Скачиваю локальную модель Qwen", pct)) }
                    }
                },
                onPhase = { p ->
                    if (p == "Downloading" && !allowMobileData && Connectivity.isMetered(app)) {
                        pausedForMeteredNetwork = true
                        d.cancel()
                    }
                    set(Status(Phase.DOWNLOADING, downloadPhaseRu(p), lastPct))
                },
            )
            when (result) {
                is GgufDownloader.Result.Ok -> { set(Status(Phase.STOPPED)); return }
                GgufDownloader.Result.Cancelled -> {
                    val message = if (pausedForMeteredNetwork)
                        "Загрузка приостановлена: сеть стала тарифицируемой. Подключитесь к Wi-Fi или разрешите загрузку через мобильную сеть в настройках."
                    else "Загрузка приостановлена. При следующей попытке она продолжится с того же места."
                    set(Status(Phase.NO_MODEL, message))
                    return
                }
                is GgufDownloader.Result.Failed -> {
                    lastReason = downloadFailureRu(result.reason)
                    Log.w(TAG, "download from one source failed: ${result.reason}")
                    if (!result.retryable) break // storage and file-system problems are the same for every source
                }
            }
        }
        set(Status(Phase.NO_MODEL, lastReason))
    }

    private fun downloadPhaseRu(phase: String): String = when (phase) {
        "Checking the download" -> "Проверяю источник загрузки"
        "Downloading" -> "Скачиваю модель Qwen"
        "Connection lost, retrying" -> "Соединение прервано. Повторяю попытку"
        "Verifying" -> "Проверяю целостность модели"
        else -> "Подготавливаю локальную модель Qwen"
    }

    private fun downloadFailureRu(reason: String): String = when {
        reason.contains("storage", ignoreCase = true) || reason.contains("space", ignoreCase = true) ->
            "Недостаточно свободного места для загрузки локальной модели Qwen."
        reason.contains("checksum", ignoreCase = true) || reason.contains("corrupted", ignoreCase = true) ->
            "Контрольная сумма модели не совпала. Повторите загрузку."
        reason.contains("size", ignoreCase = true) ->
            "Скачанный файл модели имеет неверный размер."
        reason.contains("reach", ignoreCase = true) || reason.contains("connection", ignoreCase = true) ||
            reason.contains("timed out", ignoreCase = true) || reason.contains("timeout", ignoreCase = true) ||
            reason.contains("unknownhost", ignoreCase = true) || reason.contains("unable to resolve", ignoreCase = true) ->
            "Сервер модели не ответил после нескольких попыток. Незавершённая часть сохранена: проверьте соединение или VPN и нажмите «Скачать» ещё раз."
        else -> "Не удалось скачать локальную модель Qwen. Проверьте подключение и свободное место."
    }

    // ---- running the server ----

    /** True once the server answers. Starts it (and waits up to [timeoutMs]) if it is not running. */
    fun ensureRunning(timeoutMs: Long = START_WAIT_MS): Boolean {
        touch()
        if (health() == ServerHealth.State.OK) { if (status.phase != Phase.RUNNING) set(Status(Phase.RUNNING)); return true }
        val bin = binary() ?: run { set(Status(Phase.NO_BINARY, "В этой сборке отсутствует встроенный движок локальной модели.")); return false }
        if (!hasModel()) { set(Status(Phase.NO_MODEL, status.detail)); return false }
        val child = synchronized(lock) {
            if (owners.isEmpty()) return false
            if (RuntimePolicy.giveUp(crashes)) {
                set(Status(Phase.FAILED, "Локальная модель Qwen несколько раз завершила работу. Попробуйте перезапустить Джарвиса."))
                return false
            }
            process?.takeIf { it.isAlive } ?: spawn(bin) ?: return false
        }
        return waitUntilHealthy(child, timeoutMs)
    }

    fun health(timeoutMs: Int = 600): ServerHealth.State {
        val child = process ?: return ServerHealth.State.DOWN
        if (!child.isAlive) return ServerHealth.State.DOWN
        return runCatching {
            val call = client.newCall(Request.Builder().url("http://localhost/health").build())
            call.timeout().timeout(timeoutMs.toLong(), TimeUnit.MILLISECONDS)
            call.execute().use {
                when {
                    process !== child || !child.isAlive -> ServerHealth.State.DOWN
                    it.code == 200 -> ServerHealth.State.OK
                    it.code == 503 -> ServerHealth.State.LOADING
                    else -> ServerHealth.State.DOWN
                }
            }
        }.getOrDefault(ServerHealth.State.DOWN)
    }

    private fun spawn(bin: File): Process? {
        set(Status(Phase.STARTING, "Запускаю локальную модель Qwen"))
        socketFile?.delete()
        val socket = File(app.filesDir, "model-${UUID.randomUUID()}.sock")
        val cmd = listOf(bin.path) + RuntimeConfig.args(
            modelFile().path, socket.path, apiKey(), RuntimeConfig.threadsFor(Runtime.getRuntime().availableProcessors()),
        )
        return try {
            val pb = ProcessBuilder(cmd).redirectErrorStream(true).directory(app.filesDir)
            pb.environment()["LD_LIBRARY_PATH"] = app.applicationInfo.nativeLibraryDir
            val p = pb.start()
            socketFile = socket
            process = p
            drainToLog(p)
            startSupervisor()
            p
        } catch (e: Exception) {
            Log.e(TAG, "could not start the on-device runtime", e)
            crashes++
            set(Status(Phase.FAILED, "Не удалось запустить локальную модель Qwen. Проверьте свободную память и повторите попытку."))
            null
        }
    }

    private fun waitUntilHealthy(child: Process, timeoutMs: Long): Boolean {
        val deadline = SystemClock.elapsedRealtime() + timeoutMs
        try {
            while (SystemClock.elapsedRealtime() < deadline) {
                if (process !== child) return false
                if (health() == ServerHealth.State.OK) {
                    synchronized(lock) {
                        if (process !== child) return false
                        crashes = 0
                        set(Status(Phase.RUNNING))
                        return true
                    }
                }
                if (process?.isAlive != true) {
                    crashes++
                    set(Status(Phase.FAILED, "Локальная модель Qwen остановилась во время запуска. Попробуйте ещё раз."))
                    return false
                }
                Thread.sleep(300)
            }
        } catch (_: InterruptedException) {
            Thread.currentThread().interrupt()
        }
        set(Status(Phase.STARTING, "Локальная модель Qwen ещё загружается…"))
        return false
    }

    /** Watches the process: restarts it after a crash, kills a hung one, stops an idle one. */
    private fun startSupervisor() {
        if (supervisor?.isAlive == true) return
        supervisor = Thread({
            var failedChecks = 0
            try {
                while (true) {
                    Thread.sleep(CHECK_EVERY_MS)
                    val p = process
                    if (p == null && status.phase == Phase.STOPPED) return@Thread
                    val idle = SystemClock.elapsedRealtime() - lastUse
                    failedChecks = if (health() == ServerHealth.State.OK) 0 else failedChecks + 1
                    when (RuntimePolicy.next(p?.isAlive == true, failedChecks, idle, settings.runtimeKeepWarmMinutes * 60_000L)) {
                        RuntimePolicy.Action.NONE -> Unit
                        RuntimePolicy.Action.STOP_IDLE -> { stop("idle"); return@Thread }
                        RuntimePolicy.Action.KILL_HUNG -> { Log.w(TAG, "server not answering: restarting it"); p?.destroyForcibly(); failedChecks = 0 }
                        RuntimePolicy.Action.RESTART -> {
                            crashes++
                            if (RuntimePolicy.giveUp(crashes)) { set(Status(Phase.FAILED, "Локальная модель Qwen постоянно завершает работу. Попробуйте позже.")); return@Thread }
                            Log.w(TAG, "server exited: restarting (crash $crashes)")
                            Thread.sleep(RuntimePolicy.restartDelayMs(crashes))
                            synchronized(lock) {
                                if (Thread.currentThread() !== supervisor || owners.isEmpty()) return@Thread
                                binary()?.let { if (process?.isAlive != true) spawn(it) }
                            }
                        }
                    }
                }
            } catch (_: InterruptedException) {
                // stopped on purpose
            }
        }, "jarvis-runtime-supervisor").apply { isDaemon = true }
        supervisor?.start()
    }

    /** Stops the server and frees its memory. It starts again on the next use. */
    fun stop(reason: String = "requested") {
        synchronized(lock) {
            Log.i(TAG, "stopping the on-device runtime ($reason)")
            supervisor?.interrupt()
            supervisor = null
            process?.destroyForcibly()
            process = null
            socketFile?.delete()
            socketFile = null
            client.connectionPool.evictAll()
            if (status.phase != Phase.DOWNLOADING) set(Status(if (hasModel()) Phase.STOPPED else Phase.NO_MODEL))
        }
    }

    // ---- bookkeeping ----

    private fun logFile() = File(app.filesDir, "llama.log")

    private fun lastLogLine(): String = runCatching { logFile().readLines().lastOrNull { it.isNotBlank() }.orEmpty().take(160) }.getOrDefault("")

    private fun drainToLog(p: Process) {
        Thread({
            try {
                val log = logFile()
                if (log.length() > 1_000_000) log.renameTo(File(log.path + ".1"))
                log.appendText("--- start ${java.util.Date()} ---\n")
                p.inputStream.bufferedReader().useLines { lines -> lines.forEach { log.appendText(it + "\n") } }
            } catch (_: Exception) {
                // process ended
            }
        }, "jarvis-runtime-log").apply { isDaemon = true; start() }
    }

    companion object {
        private const val TAG = "EmbeddedRuntime"
        private const val START_WAIT_MS = 45_000L
        private const val CHECK_EVERY_MS = 15_000L

        // The instance retains applicationContext only, never an Activity or Service context.
        @SuppressLint("StaticFieldLeak")
        @Volatile private var instance: EmbeddedRuntime? = null

        fun get(context: Context): EmbeddedRuntime =
            instance ?: synchronized(this) { instance ?: EmbeddedRuntime(context).also { instance = it } }
    }
}
