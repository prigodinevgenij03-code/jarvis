package com.jarvis.assistant

import android.app.Application
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

/**
 * Application entry point. Keep the whole app UI in Russian regardless of the phone's system language.
 * The voice language is enforced separately by Settings.speechLanguage.
 */
class JarvisApp : Application() {
    override fun onCreate() {
        super.onCreate()
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("ru"))
        CrashReporter.install(this)
    }
}
