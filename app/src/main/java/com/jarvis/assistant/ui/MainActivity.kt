package com.jarvis.assistant.ui

import android.content.Intent
import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.fragment.app.Fragment
import com.jarvis.assistant.BuildConfig
import com.jarvis.assistant.R
import com.jarvis.assistant.Settings
import com.jarvis.assistant.runtime.EmbeddedRuntime
import com.jarvis.assistant.runtime.ModelDownloadService
import com.jarvis.assistant.databinding.ActivityMainBinding

/** Home / Models / Settings, switched with the bottom bar. */
class MainActivity : AppCompatActivity() {

    private lateinit var ui: ActivityMainBinding

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val settings = Settings(this)
        if (!settings.onboarded) {
            startActivity(Intent(this, OnboardingActivity::class.java))
            finish()
            return
        }
        ui = ActivityMainBinding.inflate(layoutInflater)
        setContentView(ui.root)
        ui.root.padForSystemBars()
        // The root already keeps clear of the navigation bar, so the bottom bar mustn't add its own padding.
        ViewCompat.setOnApplyWindowInsetsListener(ui.nav) { _, insets -> insets }
        ui.nav.setOnItemSelectedListener { item ->
            show(
                when (item.itemId) {
                    R.id.nav_models -> ModelsFragment()
                    R.id.nav_settings -> SettingsFragment()
                    else -> HomeFragment()
                }
            )
            true
        }
        if (savedInstanceState == null) {
            ui.nav.selectedItemId = intent.getIntExtra(EXTRA_TAB, R.id.nav_home)
            // Ask for anything Android lets an app request directly, every time it's missing.
            if (!Setup.isDone(this, Setup.Item.MICROPHONE)) requestPermissions(Setup.PERMISSIONS, 1)
        }

        // A preloaded APK installs its bundled Qwen once, on-device, without a network request.
        // The foreground service shows progress and keeps the CPU awake while the asset is copied.
        if (BuildConfig.BUNDLED_QWEN) {
            val runtime = EmbeddedRuntime.get(this)
            if (!runtime.hasModel() && !runtime.isDownloadRunning) {
                ModelDownloadService.start(this, allowMobileData = false)
            }
        }
    }

    fun goTo(tabId: Int) { ui.nav.selectedItemId = tabId }

    private fun show(fragment: Fragment) {
        supportFragmentManager.beginTransaction()
            .setCustomAnimations(R.anim.fragment_enter, R.anim.fragment_exit, R.anim.fragment_enter, R.anim.fragment_exit)
            .replace(R.id.pages, fragment)
            .commit()
    }

    companion object {
        const val EXTRA_TAB = "tab"
    }
}
