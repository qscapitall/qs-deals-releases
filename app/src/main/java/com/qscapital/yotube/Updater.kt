package com.qscapital.yotube

import android.content.Context
import android.content.Intent
import android.net.Uri
import android.provider.Settings
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.core.content.FileProvider
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONObject
import java.io.File

data class UpdateInfo(val code: Long, val name: String, val url: String, val size: Long)

/** Checks the YoTube page on GitHub and installs new versions from inside the app. */
object Updater {
    private const val API = "https://api.github.com/repos/qscapitall/qs-deals-releases/releases/tags/yotube"
    const val PAGE = "https://github.com/qscapitall/qs-deals-releases/releases/tag/yotube"
    var available by mutableStateOf<UpdateInfo?>(null)
    var progress by mutableStateOf<Float?>(null)

    private fun myCode(ctx: Context) = ctx.packageManager.getPackageInfo(ctx.packageName, 0).longVersionCode

    fun check(ctx: Context, manual: Boolean) {
        val app = ctx.applicationContext
        AppScope.launch {
            val u = withContext(Dispatchers.IO) {
                runCatching {
                    val r = Net.http.newCall(okhttp3.Request.Builder().url(API).header("Accept", "application/vnd.github+json")
                        .header("User-Agent", "YoTube").build()).execute().use { it.body!!.string() }
                    val j = JSONObject(r)
                    val code = Regex("versionCode=(\\d+)").find(j.optString("body"))?.groupValues?.get(1)?.toLong() ?: 0L
                    val assets = j.getJSONArray("assets")
                    val apk = (0 until assets.length()).map { assets.getJSONObject(it) }.first { it.optString("name").endsWith(".apk") }
                    UpdateInfo(code, j.optString("name"), apk.getString("browser_download_url"), apk.optLong("size"))
                }.getOrNull()
            }
            when {
                u == null -> if (manual) toast(app, "Couldn't check for updates")
                u.code > myCode(app) -> available = u
                manual -> toast(app, "YoTube is up to date")
            }
        }
    }

    fun install(ctx: Context, u: UpdateInfo) {
        if (!ctx.packageManager.canRequestPackageInstalls()) {
            toast(ctx, "Allow YoTube to install updates, then tap Update again")
            ctx.startActivity(Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:" + ctx.packageName))
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            return
        }
        if (progress != null) return
        progress = 0f
        AppScope.launch {
            val file = withContext(Dispatchers.IO) {
                runCatching {
                    val dir = File(ctx.cacheDir, "updates").apply { mkdirs() }
                    val f = File(dir, "YoTube.apk")
                    Net.http.newCall(okhttp3.Request.Builder().url(u.url).build()).execute().use { r ->
                        if (!r.isSuccessful) error("HTTP ${r.code}")
                        val total = r.body!!.contentLength().takeIf { it > 0 } ?: u.size
                        r.body!!.byteStream().use { ins -> f.outputStream().use { out ->
                            val buf = ByteArray(64 * 1024); var done = 0L
                            while (true) { val n = ins.read(buf); if (n < 0) break; out.write(buf, 0, n); done += n
                                if (total > 0) progress = done.toFloat() / total }
                        } }
                    }
                    f
                }.getOrNull()
            }
            progress = null
            if (file == null) { toast(ctx, "Update download failed. Try again."); return@launch }
            available = null
            val uri = FileProvider.getUriForFile(ctx, ctx.packageName + ".files", file)
            ctx.startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, "application/vnd.android.package-archive")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK))
        }
    }
}

@Composable
fun UpdateDialog() {
    val u = Updater.available ?: return
    val ctx = LocalContext.current
    AlertDialog(onDismissRequest = { if (Updater.progress == null) Updater.available = null },
        title = { Text("Update available") },
        text = {
            Column {
                Text("${u.name} is ready${if (u.size > 0) " (${u.size / 1_048_576} MB)" else ""}.")
                Updater.progress?.let { LinearProgressIndicator(progress = { it }, color = Accent, modifier = Modifier.fillMaxWidth().padding(top = 12.dp)) }
            }
        },
        confirmButton = { TextButton(enabled = Updater.progress == null, onClick = { Updater.install(ctx, u) }) { Text("Update") } },
        dismissButton = { TextButton(enabled = Updater.progress == null, onClick = { Updater.available = null }) { Text("Later") } })
}
