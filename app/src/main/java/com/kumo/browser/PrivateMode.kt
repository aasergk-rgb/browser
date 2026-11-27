package com.kumo.browser

import android.app.ActivityManager
import android.content.Context
import android.os.Build
import android.os.Process
import java.io.File

/** Process / storage helpers for Super Private mode. */
object PrivateMode {
    const val PROCESS_SUFFIX = ":private"
    const val DATA_SUFFIX = "private"

    /** True when running inside the isolated private process. */
    var isPrivateProcess = false
        private set

    fun supported() = Build.VERSION.SDK_INT >= 28

    fun currentProcessName(c: Context): String {
        if (Build.VERSION.SDK_INT >= 28) return android.app.Application.getProcessName()
        val pid = Process.myPid()
        return c.getSystemService(ActivityManager::class.java).runningAppProcesses
            ?.firstOrNull { it.pid == pid }?.processName ?: c.packageName
    }

    fun privateProcessRunning(c: Context): Boolean =
        c.getSystemService(ActivityManager::class.java).runningAppProcesses
            ?.any { it.processName == c.packageName + PROCESS_SUFFIX } == true

    /** Called from Application.onCreate of the private process, before any WebView is created. */
    fun initPrivateProcess(c: Context) {
        isPrivateProcess = true
        wipe(c) // leftovers from a crash / force stop
        android.webkit.WebView.setDataDirectorySuffix(DATA_SUFFIX)
    }

    /** Deletes everything the private WebView profile wrote (cookies, storage, cache, service workers…). */
    fun wipe(c: Context) {
        val roots = listOfNotNull(c.dataDir, c.cacheDir, c.codeCacheDir)
        for (root in roots) {
            root.listFiles()?.forEach { f ->
                val n = f.name.lowercase()
                if (n.contains("webview_$DATA_SUFFIX") || n.endsWith("_$DATA_SUFFIX") || n == "private_tmp") f.deleteRecursively()
            }
        }
        // WebView stores its cache under cache/WebView/<suffix> on some versions
        File(c.cacheDir, "WebView").listFiles()?.forEach { if (it.name.contains(DATA_SUFFIX, true)) it.deleteRecursively() }
    }
}
