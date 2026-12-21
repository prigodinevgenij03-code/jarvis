package com.jarvis.assistant

import android.app.Application
import android.app.LocaleManager
import android.os.Build
import android.os.LocaleList
import androidx.appcompat.app.AppCompatDelegate
import androidx.core.os.LocaleListCompat

/**
 * Application entry point. Keep the whole app UI in Russian regardless of the phone's system language.
 * The voice language is enforced separately by Settings.speechLanguage.
 */
class JarvisApp : Application() {
    override fun onCreate() {
        super.onCreate()
        val russianLocales = LocaleList.forLanguageTags("ru")
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            val localeManager = getSystemService(LocaleManager::class.java)
            if (localeManager.applicationLocales != russianLocales) {
                localeManager.applicationLocales = russianLocales
            }
        }
        AppCompatDelegate.setApplicationLocales(LocaleListCompat.forLanguageTags("ru"))
        CrashReporter.install(this)
    }
}
