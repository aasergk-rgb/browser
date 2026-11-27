package com.kumo.browser

import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.webkit.WebView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.preference.Preference
import androidx.preference.PreferenceFragmentCompat

class SettingsActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = getString(R.string.settings)
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction().replace(R.id.settings_container, SettingsFragment()).commit()
        }
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }

    class SettingsFragment : PreferenceFragmentCompat() {
        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            setPreferencesFromResource(R.xml.preferences, rootKey)
            findPreference<Preference>("clear_data")?.setOnPreferenceClickListener {
                CookieManager.getInstance().removeAllCookies(null)
                WebStorage.getInstance().deleteAllData()
                WebView(requireContext()).apply { clearCache(true); destroy() }
                Toast.makeText(requireContext(), R.string.cleared, Toast.LENGTH_SHORT).show()
                true
            }
            findPreference<Preference>("about")?.summary = "Kumo Browser ${BuildConfig.VERSION_NAME}\n" +
                    (androidx.webkit.WebViewCompat.getCurrentWebViewPackage(requireContext())?.let { "WebView ${it.versionName}" } ?: "")
        }
    }
}
