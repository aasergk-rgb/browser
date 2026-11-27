package com.kumo.browser.webapk

import android.app.Activity
import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.security.keystore.KeyGenParameterSpec
import android.security.keystore.KeyProperties
import android.widget.Toast
import androidx.appcompat.app.AlertDialog
import com.android.apksig.ApkSigner
import com.kumo.browser.R
import com.kumo.browser.WebApp
import com.kumo.browser.WebAppStore
import java.io.ByteArrayOutputStream
import java.io.File
import java.math.BigInteger
import java.security.KeyPairGenerator
import java.security.KeyStore
import java.security.PrivateKey
import java.security.cert.X509Certificate
import java.util.Calendar
import java.util.concurrent.Executors
import javax.security.auth.x500.X500Principal

/**
 * Turns a website into a real installed Android app (like Chrome's WebAPK), so the home screen
 * icon has no browser badge. A tiny template APK is patched (package / label / icon), signed
 * on the device with a key kept in the Android Keystore, and installed with PackageInstaller.
 */
object WebApkInstaller {
    private const val KEY_ALIAS = "kumo_webapk_signing"
    const val ACTION_RESULT = "com.kumo.browser.WEBAPK_INSTALL_RESULT"
    const val EXTRA_APP_ID = "app_id"

    private val io = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())

    /** Install waiting for the "install unknown apps" permission. */
    private var pending: Pair<WebApp, Bitmap>? = null

    fun packageNameFor(id: String) = "com.kumo.webapk.w" + id.lowercase().filter { it in 'a'..'z' || it in '0'..'9' }

    fun isInstalled(c: Context, pkg: String?): Boolean {
        if (pkg.isNullOrEmpty()) return false
        return try { c.packageManager.getPackageInfo(pkg, 0); true } catch (e: PackageManager.NameNotFoundException) { false }
    }

    fun install(activity: Activity, app: WebApp, adaptiveIcon: Bitmap) {
        if (!activity.packageManager.canRequestPackageInstalls()) {
            pending = app to adaptiveIcon
            AlertDialog.Builder(activity)
                .setTitle(R.string.webapk_permission_title)
                .setMessage(R.string.webapk_permission_msg)
                .setPositiveButton(R.string.open_settings) { _, _ ->
                    activity.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${activity.packageName}")))
                }
                .setNegativeButton(android.R.string.cancel) { _, _ -> pending = null }
                .show()
            return
        }
        Toast.makeText(activity, R.string.webapk_building, Toast.LENGTH_SHORT).show()
        val ctx = activity.applicationContext
        io.execute {
            val err = try { buildAndCommit(ctx, app, adaptiveIcon); null } catch (e: Exception) { e }
            if (err != null) main.post {
                Toast.makeText(ctx, ctx.getString(R.string.webapk_failed, err.message ?: err.javaClass.simpleName), Toast.LENGTH_LONG).show()
            }
        }
    }

    /** Call from onResume: continue an install that was waiting for permission. */
    fun resumePending(activity: Activity) {
        val p = pending ?: return
        if (activity.packageManager.canRequestPackageInstalls()) {
            pending = null
            install(activity, p.first, p.second)
        }
    }

    fun uninstall(activity: Activity, app: WebApp) {
        val pkg = app.packageName ?: return
        if (isInstalled(activity, pkg)) {
            activity.startActivity(Intent(Intent.ACTION_DELETE, Uri.parse("package:$pkg")))
        }
    }

    private fun buildAndCommit(c: Context, app: WebApp, icon: Bitmap) {
        val pkg = app.packageName ?: error("no package")
        val dir = File(c.cacheDir, "webapk").apply { mkdirs() }
        val unsigned = File(dir, "unsigned.apk")
        val signed = File(dir, "$pkg.apk")

        val png = ByteArrayOutputStream().also { icon.compress(Bitmap.CompressFormat.PNG, 100, it) }.toByteArray()
        c.assets.open("webapk_template.apk").use { inp ->
            unsigned.outputStream().use { out ->
                WebApkBuilder.build(inp, out, mapOf(
                    WebApkBuilder.PLACEHOLDER_PACKAGE to pkg,
                    WebApkBuilder.PLACEHOLDER_LABEL to app.name,
                ), png)
            }
        }

        val (key, cert) = signingKey()
        val signer = ApkSigner.SignerConfig.Builder("KUMO", key, listOf(cert)).build()
        ApkSigner.Builder(listOf(signer))
            .setInputApk(unsigned)
            .setOutputApk(signed)
            .setMinSdkVersion(26)
            .setV1SigningEnabled(false)
            .setV2SigningEnabled(true)
            .setV3SigningEnabled(false)
            .build()
            .sign()
        unsigned.delete()

        val pi = c.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL).apply {
            setAppPackageName(pkg)
            setAppLabel(app.name)
            setAppIcon(icon)
            setInstallReason(PackageManager.INSTALL_REASON_USER)
            if (Build.VERSION.SDK_INT >= 31) setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        }
        val sessionId = pi.createSession(params)
        pi.openSession(sessionId).use { s ->
            s.openWrite("base.apk", 0, signed.length()).use { out ->
                signed.inputStream().use { it.copyTo(out) }
                s.fsync(out)
            }
            val intent = Intent(c, InstallResultReceiver::class.java).setAction(ACTION_RESULT).putExtra(EXTRA_APP_ID, app.id)
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            s.commit(PendingIntent.getBroadcast(c, sessionId, intent, flags).intentSender)
        }
        signed.delete()
    }

    /** RSA key in the Android Keystore (created on first use). */
    private fun signingKey(): Pair<PrivateKey, X509Certificate> {
        val ks = KeyStore.getInstance("AndroidKeyStore").apply { load(null) }
        if (!ks.containsAlias(KEY_ALIAS)) {
            val end = Calendar.getInstance().apply { add(Calendar.YEAR, 50) }
            val gen = KeyPairGenerator.getInstance(KeyProperties.KEY_ALGORITHM_RSA, "AndroidKeyStore")
            gen.initialize(
                KeyGenParameterSpec.Builder(KEY_ALIAS, KeyProperties.PURPOSE_SIGN)
                    .setKeySize(2048)
                    .setDigests(KeyProperties.DIGEST_SHA256, KeyProperties.DIGEST_SHA512)
                    .setSignaturePaddings(KeyProperties.SIGNATURE_PADDING_RSA_PKCS1)
                    .setCertificateSubject(X500Principal("CN=Kumo Browser WebAPK"))
                    .setCertificateSerialNumber(BigInteger.ONE)
                    .setCertificateNotAfter(end.time)
                    .build()
            )
            gen.generateKeyPair()
        }
        val key = ks.getKey(KEY_ALIAS, null) as PrivateKey
        val cert = ks.getCertificate(KEY_ALIAS) as X509Certificate
        return key to cert
    }
}

/** Receives PackageInstaller results. */
class InstallResultReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        val status = intent.getIntExtra(PackageInstaller.EXTRA_STATUS, PackageInstaller.STATUS_FAILURE)
        when (status) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                try { context.startActivity(confirm) } catch (_: Exception) {}
            }
            PackageInstaller.STATUS_SUCCESS -> {
                val app = intent.getStringExtra(WebApkInstaller.EXTRA_APP_ID)?.let { WebAppStore.get(context, it) }
                Toast.makeText(context, context.getString(R.string.install_done, app?.name ?: ""), Toast.LENGTH_LONG).show()
            }
            PackageInstaller.STATUS_FAILURE_ABORTED -> {}
            else -> {
                val msg = intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE) ?: status.toString()
                Toast.makeText(context, context.getString(R.string.webapk_failed, msg), Toast.LENGTH_LONG).show()
            }
        }
    }
}
