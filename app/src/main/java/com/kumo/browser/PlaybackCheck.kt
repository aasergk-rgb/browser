package com.kumo.browser

import android.Manifest
import android.annotation.SuppressLint
import android.app.AppOpsManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.media.AudioManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.NotificationManagerCompat
import androidx.preference.Preference
import androidx.preference.PreferenceCategory
import androidx.preference.PreferenceFragmentCompat
import androidx.webkit.WebViewCompat
import androidx.webkit.WebViewFeature

/** Device / OS checks that decide whether PiP and background playback can work. */
object DeviceSupport {

    /** Xiaomi / Redmi / POCO (MIUI, HyperOS) restrict background apps and PiP per app. */
    val isXiaomi: Boolean by lazy {
        val m = (Build.MANUFACTURER + " " + Build.BRAND).lowercase()
        m.contains("xiaomi") || m.contains("redmi") || m.contains("poco")
    }

    fun pipFeature(c: Context) = c.packageManager.hasSystemFeature(PackageManager.FEATURE_PICTURE_IN_PICTURE)

    /** The per-app "Picture-in-picture" switch (Settings > Apps > Special access). */
    fun pipAllowed(c: Context): Boolean = try {
        val ops = c.getSystemService(AppOpsManager::class.java)
        val uid = c.applicationInfo.uid
        val mode = if (Build.VERSION.SDK_INT >= 29)
            ops.unsafeCheckOpNoThrow(AppOpsManager.OPSTR_PICTURE_IN_PICTURE, uid, c.packageName)
        else @Suppress("DEPRECATION") ops.checkOpNoThrow(AppOpsManager.OPSTR_PICTURE_IN_PICTURE, uid, c.packageName)
        mode == AppOpsManager.MODE_ALLOWED || mode == AppOpsManager.MODE_DEFAULT
    } catch (e: Exception) { true }

    fun batteryUnrestricted(c: Context): Boolean =
        c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName)

    fun notificationsAllowed(c: Context): Boolean =
        NotificationManagerCompat.from(c).areNotificationsEnabled() &&
                (Build.VERSION.SDK_INT < 33 || c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) == PackageManager.PERMISSION_GRANTED)

    /** Something in this process is playing audio (used when the page script could not report it). */
    fun audioActive(c: Context): Boolean = try {
        c.getSystemService(AudioManager::class.java).isMusicActive
    } catch (e: Exception) { false }

    /** Everything needed for PiP + background play looks OK. */
    fun allGood(c: Context) = pipAllowed(c) && batteryUnrestricted(c) && notificationsAllowed(c)

    // ------------ Intents to the right settings screens (first one that resolves wins) ------------

    private fun appDetails(c: Context) =
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + c.packageName))

    fun pipSettings(c: Context) = listOf(
        Intent("android.settings.PICTURE_IN_PICTURE_SETTINGS").setData(Uri.parse("package:" + c.packageName)),
        Intent("android.settings.PICTURE_IN_PICTURE_SETTINGS"),
        appDetails(c),
    )

    @SuppressLint("BatteryLife")
    fun batterySettings(c: Context) = listOfNotNull(
        // Xiaomi: App battery saver -> "No restrictions"
        if (isXiaomi) Intent().setComponent(ComponentName("com.miui.powerkeeper", "com.miui.powerkeeper.ui.HiddenAppsConfigActivity"))
            .putExtra("package_name", c.packageName)
            .putExtra("package_label", c.getString(R.string.app_name)) else null,
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + c.packageName)),
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
        appDetails(c),
    )

    @SuppressLint("BatteryLife")
    fun batteryOptimization(c: Context) = listOf(
        Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:" + c.packageName)),
        Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS),
    )

    fun xiaomiAutostart(c: Context) = listOf(
        Intent().setComponent(ComponentName("com.miui.securitycenter", "com.miui.permcenter.autostart.AutoStartManagementActivity")),
        appDetails(c),
    )

    fun xiaomiOtherPermissions(c: Context) = listOf(
        Intent("miui.intent.action.APP_PERM_EDITOR")
            .setClassName("com.miui.securitycenter", "com.miui.permcenter.permissions.PermissionsEditorActivity")
            .putExtra("extra_pkgname", c.packageName),
        Intent("miui.intent.action.APP_PERM_EDITOR").putExtra("extra_pkgname", c.packageName),
        appDetails(c),
    )

    fun notificationSettings(c: Context) = listOf(
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, c.packageName),
        appDetails(c),
    )

    fun open(c: Context, candidates: List<Intent>) {
        for (i in candidates) {
            try {
                if (c !is android.app.Activity) i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                c.startActivity(i)
                return
            } catch (_: Exception) { }
        }
        Toast.makeText(c, R.string.check_open_failed, Toast.LENGTH_SHORT).show()
    }

    private const val KEY_HINT_SHOWN = "playback_hint_shown"

    /** One-time dialog when media first plays on a device whose settings block PiP / background play. */
    fun maybeShowHint(a: AppCompatActivity) {
        if (a.isFinishing) return
        val sp = androidx.preference.PreferenceManager.getDefaultSharedPreferences(a)
        if (sp.getBoolean(KEY_HINT_SHOWN, false)) return
        if (!isXiaomi && allGood(a)) return
        sp.edit().putBoolean(KEY_HINT_SHOWN, true).apply()
        com.google.android.material.dialog.MaterialAlertDialogBuilder(a)
            .setTitle(R.string.check_hint_title)
            .setMessage(if (isXiaomi) R.string.check_hint_xiaomi else R.string.check_hint_generic)
            .setPositiveButton(R.string.check_hint_open) { _, _ ->
                a.startActivity(Intent(a, PlaybackCheckActivity::class.java))
            }
            .setNegativeButton(R.string.later, null)
            .show()
    }
}

/** "PiP / background playback check": shows what blocks playback and opens the right settings. */
class PlaybackCheckActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_settings)
        supportActionBar?.setDisplayHomeAsUpEnabled(true)
        title = getString(R.string.check_title)
        if (savedInstanceState == null) {
            supportFragmentManager.beginTransaction().replace(R.id.settings_container, CheckFragment()).commit()
        }
    }

    override fun onSupportNavigateUp(): Boolean { finish(); return true }

    class CheckFragment : PreferenceFragmentCompat() {
        private val notifPermission = registerForActivityResult(
            androidx.activity.result.contract.ActivityResultContracts.RequestPermission()
        ) { build() }

        override fun onCreatePreferences(savedInstanceState: Bundle?, rootKey: String?) {
            preferenceScreen = preferenceManager.createPreferenceScreen(requireContext())
        }

        override fun onResume() {
            super.onResume()
            build() // re-check after returning from a settings screen
        }

        private fun ok(b: Boolean) = getString(if (b) R.string.check_ok else R.string.check_ng)

        private fun item(cat: PreferenceCategory, title: Int, summary: String, onClick: (() -> Unit)? = null) {
            cat.addPreference(Preference(requireContext()).apply {
                this.title = getString(title)
                this.summary = summary
                isIconSpaceReserved = false
                isSingleLineTitle = false
                if (onClick != null) setOnPreferenceClickListener { onClick(); true } else isSelectable = false
            })
        }

        private fun category(title: Int): PreferenceCategory {
            val cat = PreferenceCategory(requireContext()).apply {
                this.title = getString(title); isIconSpaceReserved = false
            }
            preferenceScreen.addPreference(cat)
            return cat
        }

        private fun build() {
            val c = context ?: return
            val screen = preferenceScreen ?: return
            screen.removeAll()

            val intro = category(R.string.check_intro_title)
            item(intro, if (DeviceSupport.allGood(c)) R.string.check_all_ok else R.string.check_need_fix,
                getString(if (DeviceSupport.isXiaomi) R.string.check_intro_xiaomi else R.string.check_intro_generic))

            val sys = category(R.string.check_system)
            val pipOk = DeviceSupport.pipFeature(c) && DeviceSupport.pipAllowed(c)
            item(sys, R.string.check_pip, ok(pipOk) + "\n" + getString(
                if (!DeviceSupport.pipFeature(c)) R.string.pip_unsupported else R.string.check_pip_sum)) {
                DeviceSupport.open(c, DeviceSupport.pipSettings(c))
            }
            val batOk = DeviceSupport.batteryUnrestricted(c)
            item(sys, R.string.check_battery, ok(batOk) + "\n" + getString(
                if (DeviceSupport.isXiaomi) R.string.check_battery_sum_xiaomi else R.string.check_battery_sum)) {
                DeviceSupport.open(c, DeviceSupport.batterySettings(c))
            }
            if (DeviceSupport.isXiaomi) {
                item(sys, R.string.check_battery_opt, ok(batOk) + "\n" + getString(R.string.check_battery_opt_sum)) {
                    DeviceSupport.open(c, DeviceSupport.batteryOptimization(c))
                }
            }
            val notifOk = DeviceSupport.notificationsAllowed(c)
            item(sys, R.string.check_notif, ok(notifOk) + "\n" + getString(R.string.check_notif_sum)) {
                if (Build.VERSION.SDK_INT >= 33 &&
                    c.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED &&
                    shouldShowRequestPermissionRationale(Manifest.permission.POST_NOTIFICATIONS).not() &&
                    !androidx.preference.PreferenceManager.getDefaultSharedPreferences(c).getBoolean("notif_asked", false)) {
                    androidx.preference.PreferenceManager.getDefaultSharedPreferences(c).edit().putBoolean("notif_asked", true).apply()
                    notifPermission.launch(Manifest.permission.POST_NOTIFICATIONS)
                } else DeviceSupport.open(c, DeviceSupport.notificationSettings(c))
            }

            if (DeviceSupport.isXiaomi) {
                val mi = category(R.string.check_xiaomi)
                item(mi, R.string.check_autostart, getString(R.string.check_autostart_sum)) {
                    DeviceSupport.open(c, DeviceSupport.xiaomiAutostart(c))
                }
                item(mi, R.string.check_other_perms, getString(R.string.check_other_perms_sum)) {
                    DeviceSupport.open(c, DeviceSupport.xiaomiOtherPermissions(c))
                }
                item(mi, R.string.check_lock_recents, getString(R.string.check_lock_recents_sum))
            }

            val app = category(R.string.check_app)
            item(app, R.string.pref_bg_play, ok(Prefs.backgroundPlay(c)))
            item(app, R.string.pref_auto_pip, ok(Prefs.autoPip(c)))
            val wvPkg = WebViewCompat.getCurrentWebViewPackage(c)
            val features = WebViewFeature.isFeatureSupported(WebViewFeature.WEB_MESSAGE_LISTENER) &&
                    WebViewFeature.isFeatureSupported(WebViewFeature.DOCUMENT_START_SCRIPT)
            item(app, R.string.check_webview, ok(features) + "\n" + (wvPkg?.let { "${it.packageName} ${it.versionName}" } ?: "-")) {
                DeviceSupport.open(c, listOf(Intent(Intent.ACTION_VIEW,
                    Uri.parse("market://details?id=" + (wvPkg?.packageName ?: "com.google.android.webview")))))
            }
            val last = MediaHub.lastReportAt
            item(app, R.string.check_detect, if (last == 0L) getString(R.string.check_detect_none)
            else getString(R.string.check_detect_ok, MediaHub.lastReportTitle.ifBlank { "-" },
                android.text.format.DateUtils.getRelativeTimeSpanString(last).toString()))
            val logText = MediaHub.logText()
            item(app, R.string.check_log, if (logText.isEmpty()) getString(R.string.check_log_empty)
            else getString(R.string.check_log_copy) + "\n\n" + logText.lines().takeLast(8).joinToString("\n")) {
                val cm = c.getSystemService(android.content.ClipboardManager::class.java)
                val dev = "${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} / Prism ${BuildConfig.VERSION_NAME} / " +
                        (wvPkg?.let { "WebView ${it.versionName}" } ?: "")
                cm.setPrimaryClip(android.content.ClipData.newPlainText("Prism log", dev + "\n" + logText))
                Toast.makeText(c, R.string.copied, Toast.LENGTH_SHORT).show()
            }
            item(app, R.string.check_device, "${Build.MANUFACTURER} ${Build.MODEL} / Android ${Build.VERSION.RELEASE} (API ${Build.VERSION.SDK_INT})")
        }
    }
}
