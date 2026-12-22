package com.jarvis.assistant.runtime

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import androidx.core.app.NotificationCompat
import com.jarvis.assistant.R
import com.jarvis.assistant.ui.MainActivity

/**
 * Keeps the large Qwen download alive while Jarvis is in the background.
 * The actual downloader still owns resume, range validation and SHA-256 verification.
 */
class ModelDownloadService : Service() {

    private val main = Handler(Looper.getMainLooper())
    private lateinit var runtime: EmbeddedRuntime
    private var activeStartId = 0
    private var wakeLock: PowerManager.WakeLock? = null

    private val refresh = object : Runnable {
        override fun run() {
            if (!::runtime.isInitialized) return
            val state = runtime.status
            getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, notification(state))
            if (runtime.isDownloadRunning) {
                holdCpuAwake()
                main.postDelayed(this, POLL_MS)
            } else {
                releaseCpuWakeLock()
                // Let the final notification update be visible before removing the foreground service.
                main.postDelayed({
                    stopForeground(STOP_FOREGROUND_REMOVE)
                    stopSelfResult(activeStartId)
                }, 700L)
            }
        }
    }

    override fun onCreate() {
        super.onCreate()
        runtime = EmbeddedRuntime.get(this)
        val channel = NotificationChannel(
            CHANNEL_ID,
            "Загрузка модели Jarvis",
            NotificationManager.IMPORTANCE_LOW,
        ).apply {
            description = "Показывает ход загрузки локальной модели Qwen"
            setShowBadge(false)
        }
        getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        activeStartId = startId
        when (intent?.action) {
            ACTION_CANCEL -> {
                runtime.cancelDownload()
                main.removeCallbacks(refresh)
                main.post(refresh)
            }
            else -> {
                enterForeground(runtime.status)
                val allowMobile = intent?.getBooleanExtra(EXTRA_ALLOW_MOBILE, false) ?: false
                runtime.startDownloadIfNeeded(allowMobile)
                if (runtime.isDownloadRunning) holdCpuAwake()
                main.removeCallbacks(refresh)
                main.post(refresh)
            }
        }
        return START_NOT_STICKY
    }

    private fun enterForeground(state: EmbeddedRuntime.Status) {
        val n = notification(state)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            startForeground(NOTIFICATION_ID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
        } else {
            startForeground(NOTIFICATION_ID, n)
        }
    }

    private fun notification(state: EmbeddedRuntime.Status): Notification {
        val open = PendingIntent.getActivity(
            this,
            1,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val cancel = PendingIntent.getService(
            this,
            2,
            Intent(this, ModelDownloadService::class.java).setAction(ACTION_CANCEL),
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
        )
        val text = when {
            state.percent in 0..100 -> "${state.percent}% · ${state.detail}"
            state.detail.isNotBlank() -> state.detail
            else -> "Подготовка локальной модели Qwen"
        }
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(R.drawable.ic_stat_jarvis)
            .setContentTitle("Jarvis · загрузка Qwen")
            .setContentText(text)
            .setStyle(NotificationCompat.BigTextStyle().bigText(text))
            .setContentIntent(open)
            .setVisibility(NotificationCompat.VISIBILITY_SECRET)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setProgress(100, state.percent.coerceIn(0, 100), state.percent < 0)
            .addAction(0, "Отменить", cancel)
            .build()
    }

    private fun holdCpuAwake() {
        if (wakeLock?.isHeld == true) return
        val pm = getSystemService(PowerManager::class.java)
        wakeLock = pm.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "$packageName:QwenDownload").apply {
            setReferenceCounted(false)
            // Bound the lock even if Android cannot deliver the service's cleanup callback.
            acquire(WAKE_LOCK_TIMEOUT_MS)
        }
    }

    private fun releaseCpuWakeLock() {
        runCatching {
            wakeLock?.takeIf { it.isHeld }?.release()
        }
        wakeLock = null
    }

    override fun onDestroy() {
        main.removeCallbacks(refresh)
        releaseCpuWakeLock()
        super.onDestroy()
    }

    override fun onBind(intent: Intent?): IBinder? = null

    companion object {
        private const val CHANNEL_ID = "jarvis_model_download"
        private const val NOTIFICATION_ID = 24
        private const val POLL_MS = 850L
        private const val WAKE_LOCK_TIMEOUT_MS = 5 * 60 * 60 * 1000L
        private const val EXTRA_ALLOW_MOBILE = "allow_mobile_data"
        private const val ACTION_CANCEL = "com.jarvis.assistant.CANCEL_MODEL_DOWNLOAD"

        fun start(context: Context, allowMobileData: Boolean) {
            val intent = Intent(context, ModelDownloadService::class.java)
                .putExtra(EXTRA_ALLOW_MOBILE, allowMobileData)
            context.startForegroundService(intent)
        }
    }
}
