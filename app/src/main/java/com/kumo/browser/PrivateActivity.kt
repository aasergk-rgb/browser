package com.kumo.browser

import android.app.KeyguardManager
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.Process
import android.os.SystemClock
import android.view.LayoutInflater
import android.view.View
import android.view.ViewGroup
import android.webkit.CookieManager
import android.webkit.WebStorage
import android.widget.FrameLayout
import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_WEAK
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import androidx.biometric.BiometricPrompt
import androidx.core.content.ContextCompat

/**
 * Super Private mode. Runs in its own process (":private") with its own WebView data directory,
 * so cookies, storage, cache and service workers are completely separate from normal tabs.
 * Nothing is written to history / session / favicons, screenshots are blocked, the strongest
 * blocker is used, and everything is wiped when the mode is closed or left in the background.
 */
class PrivateActivity : MainActivity() {

    override val isPrivate = true

    private val handler = Handler(Looper.getMainLooper())
    private var stoppedAt = 0L
    private var lockCover: View? = null
    private var authenticating = false
    private val autoWipe = Runnable { exitPrivate() }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // A restored instance (process was killed) must not show anything from before
        if (savedInstanceState != null) PrivateMode.wipe(this)
    }

    override fun onStart() {
        super.onStart()
        handler.removeCallbacks(autoWipe)
        if (stoppedAt == 0L) return
        val away = SystemClock.elapsedRealtime() - stoppedAt
        stoppedAt = 0L
        val limit = Prefs.privateAutoWipeMinutes(this)
        if (limit > 0 && away > limit * 60_000L) { exitPrivate(); return }
        if (Prefs.privateLock(this) && deviceSecure()) lock()
    }

    override fun onStop() {
        super.onStop()
        // the PIN / pattern screen is a separate activity: don't treat it as leaving
        if (isChangingConfigurations || inPip || authenticating) return
        stoppedAt = SystemClock.elapsedRealtime()
        if (Prefs.privateLock(this) && deviceSecure()) showCover()
        val limit = Prefs.privateAutoWipeMinutes(this)
        when {
            limit == 0 -> handler.postDelayed(autoWipe, 1_000)          // "immediately"
            limit > 0 -> handler.postDelayed(autoWipe, limit * 60_000L)
        }
    }

    private fun deviceSecure() = getSystemService(KeyguardManager::class.java).isDeviceSecure

    // ---------------- Lock screen ----------------

    private fun showCover() {
        if (lockCover != null) return
        val root = findViewById<FrameLayout>(R.id.root)
        val v = LayoutInflater.from(this).inflate(R.layout.view_private_lock, root, false)
        v.findViewById<View>(R.id.lock_unlock).setOnClickListener { authenticate() }
        v.findViewById<View>(R.id.lock_close).setOnClickListener { exitPrivate() }
        root.addView(v, ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.MATCH_PARENT))
        lockCover = v
    }

    private fun lock() {
        showCover()
        authenticate()
    }

    private fun unlock() {
        lockCover?.let { (it.parent as? ViewGroup)?.removeView(it) }
        lockCover = null
    }

    private fun authenticate() {
        if (authenticating) return
        authenticating = true
        val prompt = BiometricPrompt(this, ContextCompat.getMainExecutor(this), object : BiometricPrompt.AuthenticationCallback() {
            override fun onAuthenticationSucceeded(result: BiometricPrompt.AuthenticationResult) {
                authenticating = false; unlock()
            }
            override fun onAuthenticationError(errorCode: Int, errString: CharSequence) { authenticating = false }
        })
        try {
            prompt.authenticate(
                BiometricPrompt.PromptInfo.Builder()
                    .setTitle(getString(R.string.private_unlock_title))
                    .setSubtitle(getString(R.string.private_unlock_sub))
                    .setAllowedAuthenticators(BIOMETRIC_WEAK or DEVICE_CREDENTIAL)
                    .build()
            )
        } catch (e: Exception) {
            authenticating = false
            unlock() // no usable authenticator
        }
    }

    override fun onBack(): Boolean {
        if (lockCover != null) { moveTaskToBack(true); return true }
        return super.onBack()
    }

    // ---------------- Wipe ----------------

    override fun exitPrivate() {
        handler.removeCallbacks(autoWipe)
        MediaHub.command("pause")
        try {
            CookieManager.getInstance().removeAllCookies(null)
            CookieManager.getInstance().flush()
            WebStorage.getInstance().deleteAllData()
        } catch (_: Exception) {}
        finishAndRemoveTask()
        // Let the activity tear its WebViews down, then delete the profile and end the process
        handler.postDelayed({
            PrivateMode.wipe(applicationContext)
            Process.killProcess(Process.myPid())
        }, 400)
    }
}
