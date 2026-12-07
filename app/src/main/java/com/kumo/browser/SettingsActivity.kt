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
            findPreference<Preference>("playback_check")?.setOnPreferenceClickListener {
                startActivity(android.content.Intent(requireContext(), PlaybackCheckActivity::class.java)); true
            }
            AdBlocker.init(requireContext())
            val upd = findPreference<Preference>("adblock_update")!!
            fun status() {
                val t = AdBlocker.lastUpdated(requireContext())
                val date = if (t == 0L) getString(R.string.pref_adblock_never)
                else java.text.DateFormat.getDateTimeInstance(java.text.DateFormat.SHORT, java.text.DateFormat.SHORT).format(java.util.Date(t))
                upd.summary = getString(R.string.pref_adblock_status, AdBlocker.domainCount(), date)
            }
            status()
            fun runUpdate() {
                upd.summary = getString(R.string.pref_adblock_updating)
                AdBlocker.update(requireContext()) { ok, _ ->
                    if (!isAdded) return@update
                    status()
                    if (!ok) Toast.makeText(requireContext(), R.string.pref_adblock_failed, Toast.LENGTH_SHORT).show()
                }
            }
            upd.setOnPreferenceClickListener { runUpdate(); true }
            findPreference<Preference>("adblock_list")?.setOnPreferenceChangeListener { _, _ ->
                android.os.Handler(android.os.Looper.getMainLooper()).post { runUpdate() }
                true
            }
            findPreference<Preference>("adblock")?.setOnPreferenceChangeListener { _, v ->
                AdBlocker.setEnabled(requireContext(), v as Boolean); true
            }
            val allowPref = findPreference<Preference>("adblock_allow_list")!!
            fun allowStatus() {
                val l = AdBlocker.allowList().filter { !it.startsWith("www.") }.sorted()
                allowPref.summary = if (l.isEmpty()) getString(R.string.pref_adblock_allow_none)
                else l.joinToString(", ") + "\n" + getString(R.string.pref_adblock_allow_clear)
            }
            allowStatus()
            allowPref.setOnPreferenceClickListener {
                AdBlocker.allowList().toList().forEach { AdBlocker.setAllowed(requireContext(), it, false) }
                allowStatus(); true
            }
            findPreference<Preference>("about")?.summary = "Prism ${BuildConfig.VERSION_NAME}\n" +
                    (androidx.webkit.WebViewCompat.getCurrentWebViewPackage(requireContext())?.let { "WebView ${it.versionName}" } ?: "")
        }
    }
}
