package com.qscapital.yotube

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.Service
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Add
import androidx.compose.material.icons.filled.Delete
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.app.NotificationCompat
import coil3.compose.AsyncImage
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONObject
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.stream.Stream
import java.io.File
import java.io.FileOutputStream

// ---------------- Save to playlist ----------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun SaveSheet(videoId: String, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var opts by remember(videoId) { mutableStateOf<List<PlaylistOption>?>(null) }
    val checked = remember(videoId) { mutableStateMapOf<String, Boolean>() }
    var creating by remember { mutableStateOf(false) }
    LaunchedEffect(videoId) {
        opts = withContext(Dispatchers.IO) { runCatching { YT.playlistsFor(videoId) }.getOrDefault(emptyList()) }
        opts?.forEach { checked[it.id] = it.contains }
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Text("Save video to...", fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            val o = opts
            if (o == null) Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(26.dp)) }
            else o.forEach { p ->
                Row(Modifier.fillMaxWidth().clickable {
                    val on = !(checked[p.id] ?: false)
                    checked[p.id] = on
                    ioAction(ctx, if (on) "Saved to ${p.title}" else "Removed from ${p.title}") { YT.setInPlaylist(p.id, videoId, on) }
                }.padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Checkbox(checked = checked[p.id] ?: false, onCheckedChange = null, modifier = Modifier.padding(8.dp))
                    Text(p.title, fontSize = 15.sp, modifier = Modifier.padding(start = 8.dp))
                }
            }
            HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant)
            Row(Modifier.fillMaxWidth().clickable { creating = true }.padding(horizontal = 20.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                Icon(Icons.Filled.Add, null)
                Text("New playlist", fontSize = 15.sp, fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 18.dp))
            }
        }
    }
    if (creating) {
        var name by remember { mutableStateOf("") }
        var privacy by remember { mutableStateOf("PRIVATE") }
        AlertDialog(onDismissRequest = { creating = false },
            title = { Text("New playlist") },
            text = {
                Column {
                    OutlinedTextField(name, { name = it }, label = { Text("Title") }, singleLine = true)
                    Spacer(Modifier.height(12.dp))
                    listOf("PRIVATE" to "Private", "UNLISTED" to "Unlisted", "PUBLIC" to "Public").forEach { (k, l) ->
                        Row(Modifier.fillMaxWidth().clickable { privacy = k }, verticalAlignment = Alignment.CenterVertically) {
                            RadioButton(selected = privacy == k, onClick = { privacy = k }); Text(l)
                        }
                    }
                }
            },
            confirmButton = {
                TextButton(enabled = name.isNotBlank(), onClick = {
                    val n = name.trim(); creating = false; onDismiss()
                    ioAction(ctx, "Saved to $n") { YT.createPlaylist(n, privacy, videoId) }
                }) { Text("Create") }
            },
            dismissButton = { TextButton(onClick = { creating = false }) { Text("Cancel") } })
    }
}

// ---------------- Offline downloads (play inside YoTube only) ----------------

class DlEntry(
    val id: String, val title: String, val channel: String, val quality: String,
    val dir: File, progress: Float, status: String,
) {
    var progress by mutableFloatStateOf(progress)
    var status by mutableStateOf(status) // "downloading", "done", "failed"
    val thumb get() = File(dir, "thumb.jpg")
    val video get() = dir.listFiles()?.firstOrNull { it.name.startsWith("video.") }
    val audio get() = dir.listFiles()?.firstOrNull { it.name.startsWith("audio.") }
    val sizeMb get() = ((dir.listFiles()?.sumOf { it.length() } ?: 0L) / 1_048_576.0)
}

object Downloads {
    val list = mutableStateListOf<DlEntry>()
    private lateinit var root: File
    private var loaded = false
    val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)

    fun init(ctx: Context) {
        if (loaded) return
        loaded = true
        root = File(ctx.filesDir, "downloads").apply { mkdirs() }
        root.listFiles()?.sortedByDescending { it.lastModified() }?.forEach { d ->
            val m = runCatching { JSONObject(File(d, "meta.json").readText()) }.getOrNull() ?: return@forEach
            val done = m.optBoolean("done")
            list += DlEntry(m.optString("id"), m.optString("title"), m.optString("channel"), m.optString("quality"), d,
                if (done) 1f else 0f, if (done) "done" else "failed")
        }
    }

    fun delete(e: DlEntry) { e.dir.deleteRecursively(); list.remove(e) }

    /** height = 0 means audio only */
    fun start(ctx: Context, item: Item, height: Int) {
        init(ctx)
        list.firstOrNull { it.id == item.id }?.let { if (it.status == "downloading") return; delete(it) }
        val dir = File(root, item.id).apply { mkdirs() }
        val q = if (height == 0) "Audio only" else "${height}p"
        val e = DlEntry(item.id, item.title, item.channel, q, dir, 0f, "downloading")
        list.add(0, e)
        val app = ctx.applicationContext
        androidx.core.content.ContextCompat.startForegroundService(app, Intent(app, DownloadService::class.java))
        scope.launch {
            try {
                val i = Player.fetch(item.id)
                val title = i.name ?: item.title
                File(dir, "meta.json").writeText(JSONObject().put("id", item.id).put("title", title)
                    .put("channel", i.uploaderName ?: item.channel).put("quality", q).put("done", false).toString())
                runCatching {
                    val t = item.thumb.ifEmpty { ytThumb(item.id) }
                    Net.http.newCall(okhttp3.Request.Builder().url(t).build()).execute().use { r -> r.body?.bytes()?.let { File(dir, "thumb.jpg").writeBytes(it) } }
                }
                val audio = i.audioStreams.filter { it.isUrl && it.itagItem != null }.let { l ->
                    l.filter { it.format == MediaFormat.M4A }.maxByOrNull { it.averageBitrate } ?: l.maxByOrNull { it.averageBitrate }
                } ?: error("No audio stream")
                val video = if (height == 0) null else i.videoOnlyStreams.filter { it.isUrl && it.itagItem != null && it.height <= height }
                    .let { l -> l.filter { it.codec?.startsWith("avc") == true }.maxByOrNull { it.height } ?: l.maxByOrNull { it.height } }
                val total = (video?.itagItem?.contentLength ?: 0L) + (audio.itagItem?.contentLength ?: 0L)
                var done = 0L
                fun report(n: Long) { done += n; if (total > 0) e.progress = (done.toFloat() / total).coerceIn(0f, 1f); DownloadService.update(app) }
                video?.let { fetchTo(it, File(dir, "video." + (it.format?.suffix ?: "mp4")), ::report) }
                fetchTo(audio, File(dir, "audio." + (audio.format?.suffix ?: "m4a")), ::report)
                File(dir, "meta.json").writeText(JSONObject().put("id", item.id).put("title", title)
                    .put("channel", i.uploaderName ?: item.channel).put("quality", q).put("done", true).toString())
                e.progress = 1f; e.status = "done"
            } catch (ex: Exception) {
                e.status = "failed"
            } finally { DownloadService.update(app) }
        }
    }

    /** Downloads a YouTube stream file in chunks (the way YouTube's own app requests them). */
    private fun fetchTo(s: Stream, out: File, progress: (Long) -> Unit) {
        val url = s.content
        val chunk = 9_000_000L
        val len = s.itagItem?.contentLength ?: -1L
        FileOutputStream(out).use { fos ->
            var pos = 0L
            while (true) {
                val end = if (len > 0) minOf(pos + chunk, len) - 1 else pos + chunk - 1
                val b = okhttp3.Request.Builder().url("$url&range=$pos-$end").post(byteArrayOf(0x78, 0).toRequestBody())
                    .header("User-Agent", Net.UA)
                if (YoutubeParsingHelper.isWebStreamingUrl(url)) b.header("Origin", "https://www.youtube.com").header("Referer", "https://www.youtube.com/")
                var got = 0L
                Net.http.newCall(b.build()).execute().use { r ->
                    if (!r.isSuccessful) error("HTTP ${r.code}")
                    r.body!!.byteStream().use { ins ->
                        val buf = ByteArray(64 * 1024)
                        while (true) { val n = ins.read(buf); if (n < 0) break; fos.write(buf, 0, n); got += n; progress(n.toLong()) }
                    }
                }
                pos += got
                if (got == 0L || (len > 0 && pos >= len) || (len <= 0 && got < chunk)) break
            }
        }
    }
}

/** Keeps downloads running when you leave the app. */
class DownloadService : Service() {
    companion object {
        fun update(ctx: Context) {
            val active = Downloads.list.filter { it.status == "downloading" }
            val nm = ctx.getSystemService(NotificationManager::class.java)
            if (active.isEmpty()) { ctx.stopService(Intent(ctx, DownloadService::class.java)); return }
            nm.notify(7, build(ctx, active.first().title, (active.sumOf { it.progress.toDouble() } / active.size * 100).toInt(), active.size))
        }
        fun build(ctx: Context, title: String, pct: Int, count: Int): Notification {
            ctx.getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel("dl", "Downloads", NotificationManager.IMPORTANCE_LOW))
            return NotificationCompat.Builder(ctx, "dl").setSmallIcon(android.R.drawable.stat_sys_download)
                .setContentTitle(if (count > 1) "Downloading $count videos" else "Downloading")
                .setContentText(title).setProgress(100, pct, pct == 0).setOngoing(true).setSilent(true).build()
        }
    }
    override fun onBind(intent: Intent?) = null
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val n = build(this, "Preparing...", 0, 1)
        if (Build.VERSION.SDK_INT >= 29) startForeground(7, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC) else startForeground(7, n)
        return START_NOT_STICKY
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun DownloadSheet(item: Item, onDismiss: () -> Unit) {
    val ctx = LocalContext.current
    var opts by remember(item.id) { mutableStateOf<List<Pair<Int, String>>?>(null) }
    LaunchedEffect(item.id) {
        opts = withContext(Dispatchers.IO) {
            runCatching {
                val i = Player.fetch(item.id)
                val aud = i.audioStreams.filter { it.format == MediaFormat.M4A }.maxByOrNull { it.averageBitrate }?.itagItem?.contentLength ?: 0L
                val heights = i.videoOnlyStreams.filter { it.isUrl && it.height in 144..2160 }.groupBy { it.height }
                heights.keys.sortedDescending().map { h ->
                    val v = heights[h]!!.let { l -> l.firstOrNull { it.codec?.startsWith("avc") == true } ?: l.first() }
                    val mb = ((v.itagItem?.contentLength ?: 0L) + aud) / 1_048_576
                    h to ("${h}p" + if (mb > 0) "  ·  $mb MB" else "")
                } + (0 to ("Audio only" + if (aud > 0) "  ·  ${aud / 1_048_576} MB" else ""))
            }.getOrDefault(emptyList())
        }
    }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            Text("Download quality", fontSize = 16.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 20.dp, vertical = 8.dp))
            val o = opts
            when {
                o == null -> Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(26.dp)) }
                o.isEmpty() -> Text("Can't download this video", Modifier.padding(20.dp))
                else -> o.forEach { (h, label) ->
                    Text(label, fontSize = 15.sp, modifier = Modifier.fillMaxWidth().clickable {
                        Downloads.start(ctx, item, h); onDismiss(); toast(ctx, "Downloading — see You › Downloads")
                    }.padding(horizontal = 20.dp, vertical = 14.dp))
                }
            }
        }
    }
}

@Composable
fun DownloadsScreen() {
    val ctx = LocalContext.current
    LaunchedEffect(Unit) { Downloads.init(ctx) }
    Column(Modifier.fillMaxSize()) {
        BackBar("Downloads")
        if (Downloads.list.isEmpty()) Text("No downloads yet. Tap Download under any video.", Modifier.padding(24.dp),
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        LazyColumn(Modifier.fillMaxSize()) {
            items(Downloads.list, key = { it.id }) { e ->
                Row(Modifier.fillMaxWidth().clickable(enabled = e.status == "done") { Player.openOffline(e) }
                    .padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.width(150.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
                        AsyncImage(e.thumb, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    }
                    Column(Modifier.weight(1f).padding(start = 10.dp)) {
                        Text(e.title, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        Text(e.channel, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1)
                        when (e.status) {
                            "downloading" -> LinearProgressIndicator(progress = { e.progress }, color = Accent, modifier = Modifier.fillMaxWidth().padding(top = 6.dp))
                            "failed" -> Text("Download failed", fontSize = 12.sp, color = Accent)
                            else -> Text("${e.quality} · ${"%.0f".format(e.sizeMb)} MB", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                    IconButton(onClick = { Downloads.delete(e) }) { Icon(Icons.Filled.Delete, "Delete") }
                }
            }
        }
    }
}
