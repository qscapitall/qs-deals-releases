package com.qscapital.qtube

import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Log
import org.mozilla.geckoview.GeckoRuntime
import org.mozilla.geckoview.GeckoRuntimeSettings

/** One shared browser engine + bundled ad-block extensions. */
object Gecko {
    private var rt: GeckoRuntime? = null
    private var ready = false
    private val waiters = mutableListOf<() -> Unit>()

    fun get(ctx: Context): GeckoRuntime = rt ?: GeckoRuntime.create(
        ctx.applicationContext,
        GeckoRuntimeSettings.Builder().consoleOutput(false).build()
    ).also { rt = it; install(ctx, it) }

    private fun install(ctx: Context, r: GeckoRuntime) {
        val lines = runCatching { ctx.assets.open("ext/ids.txt").bufferedReader().readLines() }
            .getOrDefault(listOf("qtube qtube@qscapital.app"))
            .map { it.trim() }.filter { it.contains(' ') }.distinct()
        var left = lines.size
        val done: () -> Unit = { left--; if (left <= 0) markReady() }
        if (left == 0) markReady()
        for (l in lines) {
            val (dir, id) = l.split(' ', limit = 2)
            r.webExtensionController.ensureBuiltIn("resource://android/assets/ext/$dir/", id)
                .accept({ done() }, { e -> Log.w("QTube", "extension $dir failed", e); done() })
        }
        Handler(Looper.getMainLooper()).postDelayed({ markReady() }, 5000)
    }

    private fun markReady() {
        if (ready) return
        ready = true
        waiters.forEach { it() }
        waiters.clear()
    }

    fun whenReady(f: () -> Unit) { if (ready) f() else waiters += f }
}
