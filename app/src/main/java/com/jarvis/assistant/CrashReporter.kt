package com.jarvis.assistant

import android.app.ActivityManager
import android.app.Application
import android.app.ApplicationExitInfo
import android.content.Context
import android.os.Build
import java.io.File
import java.io.PrintWriter
import java.io.StringWriter
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/** Keeps a report of the last crash so the user can share it, since we can't attach a debugger to their phone. */
object CrashReporter {
    private fun file(context: Context) = File(context.filesDir, "last_crash.txt")
    private fun prefs(context: Context) = context.getSharedPreferences("crash", Context.MODE_PRIVATE)

    fun install(app: Application) {
        val previous = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { thread, error ->
            runCatching {
                val trace = StringWriter().also { error.printStackTrace(PrintWriter(it)) }.toString()
                val safeReport = redact(header(app) + "Thread: ${thread.name}\n\n$trace")
                file(app).writeText(SecureKeyStore.encrypt(app, safeReport))
            }
            previous?.uncaughtException(thread, error)
        }
    }

    /** The last unreported crash, including native crashes Android recorded (Android 11+), or null. */
    fun pending(context: Context): String? {
        file(context).takeIf { it.exists() }?.let { reportFile ->
            val stored = reportFile.readText()
            val report = SecureKeyStore.decrypt(context, stored)
            if (stored.isNotEmpty() && report.isEmpty() && SecureKeyStore.isEncrypted(stored)) {
                return header(context) + "The saved crash report cannot be decrypted on this installation. Dismiss it and create a new report."
            }
            val safe = redact(report)
            // Also migrate old plaintext reports and redact anything saved by an earlier release.
            if (safe.isNotEmpty() && (!SecureKeyStore.isEncrypted(stored) || safe != report)) {
                runCatching { reportFile.writeText(SecureKeyStore.encrypt(context, safe)) }
            }
            return safe
        }
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.R) return null
        val am = context.getSystemService(ActivityManager::class.java)
        val exit = runCatching { am.getHistoricalProcessExitReasons(context.packageName, 0, 1).firstOrNull() }.getOrNull() ?: return null
        val crashed = exit.reason == ApplicationExitInfo.REASON_CRASH_NATIVE ||
            exit.reason == ApplicationExitInfo.REASON_CRASH || exit.reason == ApplicationExitInfo.REASON_ANR
        if (!crashed || exit.timestamp <= prefs(context).getLong("seen", 0)) return null
        val kind = when (exit.reason) {
            ApplicationExitInfo.REASON_CRASH_NATIVE -> "Native crash"
            ApplicationExitInfo.REASON_ANR -> "App not responding"
            else -> "Crash"
        }
        val trace = if (exit.reason == ApplicationExitInfo.REASON_ANR)
            runCatching { exit.traceInputStream?.bufferedReader()?.readText()?.take(6000) }.getOrNull().orEmpty() else ""
        return redact(
            header(context) + "$kind at ${fmt(exit.timestamp)}\nProcess: ${exit.processName}\n" +
                "Details: ${exit.description ?: "none"}\nStatus: ${exit.status}\n" + (if (trace.isNotEmpty()) "\n$trace" else "")
        )
    }

    fun dismiss(context: Context) {
        file(context).delete()
        prefs(context).edit().putLong("seen", System.currentTimeMillis()).apply()
    }

    /** Redact common credential formats before a report can be shown or shared by the user. */
    internal fun redact(report: String): String {
        var safe = report
        safe = safe.replace(
            Regex("""(?i)(authorization\\s*[:=]\\s*(?:bearer|basic)\\s+)[^\\s,;]+"""),
            "$1[REDACTED]",
        )
        safe = safe.replace(
            Regex("""(?i)((?:api[_-]?key|access[_-]?token|refresh[_-]?token|client[_-]?secret|password|passwd|secret)\\s*[:=]\\s*)["']?[^\\s"',;]+"""),
            "$1[REDACTED]",
        )
        safe = safe.replace(
            Regex("""(?i)\\b(?:sk-[A-Za-z0-9_-]{16,}|sk-proj-[A-Za-z0-9_-]{16,}|gh[pousr]_[A-Za-z0-9]{20,}|github_pat_[A-Za-z0-9_]{20,}|AIza[0-9A-Za-z_-]{20,})\\b"""),
            "[REDACTED]",
        )
        safe = safe.replace(Regex("""(?i)(https?://)[^/@\\s:]+:[^/@\\s]+@"""), "$1[REDACTED]@")
        safe = safe.replace(
            Regex("""(?i)([?&](?:key|api_key|token|access_token|password|secret)=)[^&\\s]+"""),
            "$1[REDACTED]",
        )
        return safe
    }

    private fun header(context: Context): String {
        val version = runCatching { context.packageManager.getPackageInfo(context.packageName, 0).versionName }.getOrNull()
        return "Jarvis $version crash report\nPhone: ${Build.MANUFACTURER} ${Build.MODEL}, Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})\n" +
            "Time: ${fmt(System.currentTimeMillis())}\n"
    }

    private fun fmt(t: Long) = SimpleDateFormat("yyyy-MM-dd HH:mm:ss", Locale.US).format(Date(t))
}

class JarvisApp : Application() {
    override fun onCreate() {
        super.onCreate()
        CrashReporter.install(this)
    }
}
