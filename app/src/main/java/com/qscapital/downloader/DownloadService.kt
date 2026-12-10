package com.qscapital.downloader

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.MediaScannerConnection
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.io.File

class DownloadService : Service() {

    data class Job(val url: String, val mode: String, val playlist: Boolean)

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = Channel<Job>(Channel.UNLIMITED)
    private val pending = java.util.concurrent.atomic.AtomicInteger(0)
    private var engineReady = false

    companion object {
        private const val CHANNEL = "downloads"
        private const val NOTIF_ID = 7
        const val ACTION_UPDATE = "update_engine"
        const val FOLDER = "Downloader Master"

        fun start(c: Context, urls: List<String>, mode: String, playlist: Boolean) {
            val i = Intent(c, DownloadService::class.java)
                .putStringArrayListExtra("urls", ArrayList(urls))
                .putExtra("mode", mode)
                .putExtra("playlist", playlist)
            ContextCompat.startForegroundService(c, i)
        }

        fun updateEngine(c: Context) {
            ContextCompat.startForegroundService(c, Intent(c, DownloadService::class.java).setAction(ACTION_UPDATE))
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        val nm = getSystemService(NotificationManager::class.java)
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW))
        }
        goForeground("Starting…", -1)
        scope.launch { worker() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        goForeground("Preparing…", -1)
        if (intent?.action == ACTION_UPDATE) {
            pending.incrementAndGet()
            queue.trySend(Job("", "__update__", false))
        } else {
            val urls = intent?.getStringArrayListExtra("urls").orEmpty()
            val mode = intent?.getStringExtra("mode") ?: "best"
            val pl = intent?.getBooleanExtra("playlist", false) ?: false
            urls.forEach { pending.incrementAndGet(); queue.trySend(Job(it, mode, pl)) }
            if (urls.isEmpty() && pending.get() == 0) stopSelf()
        }
        return START_NOT_STICKY
    }

    private suspend fun worker() {
        for (job in queue) {
            try {
                ensureEngine()
                if (job.mode == "__update__") {
                    publish("Updating download engine…", -1, true)
                    val r = YoutubeDL.getInstance().updateYoutubeDL(applicationContext)
                    Store.setLastUpdate(this, System.currentTimeMillis())
                    publish("Engine update: $r", -1, false)
                } else {
                    download(job)
                }
            } catch (t: Throwable) {
                publish("Error: ${t.message?.lines()?.lastOrNull { it.isNotBlank() } ?: t.toString()}", -1, false)
                if (job.mode != "__update__") {
                    Store.addHistory(this, HistoryItem(job.url, job.url, job.mode, System.currentTimeMillis(), false))
                }
            }
            if (pending.decrementAndGet() <= 0) {
                ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
                getSystemService(NotificationManager::class.java).cancel(NOTIF_ID)
                showDone(Bus.status.value.text)
                stopSelf()
            }
        }
    }

    private fun ensureEngine() {
        if (engineReady) return
        publish("Loading engine (first run takes a moment)…", -1, true)
        YoutubeDL.getInstance().init(applicationContext)
        FFmpeg.getInstance().init(applicationContext)
        engineReady = true
        // Sites change often: refresh yt-dlp at most once a day.
        if (System.currentTimeMillis() - Store.lastUpdate(this) > 24L * 3600 * 1000) {
            try {
                publish("Checking for engine updates…", -1, true)
                YoutubeDL.getInstance().updateYoutubeDL(applicationContext)
                Store.setLastUpdate(this, System.currentTimeMillis())
            } catch (_: Throwable) { /* offline or rate-limited: keep current engine */ }
        }
    }

    private fun download(job: Job) {
        val work = File(cacheDir, "dl_${System.currentTimeMillis()}").apply { mkdirs() }
        val req = YoutubeDLRequest(job.url)
        req.addOption("-o", work.absolutePath + "/%(title).90B [%(id)s].%(ext)s")
        req.addOption("--no-mtime")
        req.addOption("--restrict-filenames")
        req.addOption(if (job.playlist) "--yes-playlist" else "--no-playlist")
        when (job.mode) {
            "mp3" -> {
                req.addOption("-f", "ba/b")
                req.addOption("-x")
                req.addOption("--audio-format", "mp3")
                req.addOption("--audio-quality", "0")
            }
            "best" -> {
                req.addOption("-f", "bv*+ba/b")
                req.addOption("-S", "res,ext:mp4:m4a")
                req.addOption("--merge-output-format", "mp4")
            }
            else -> {
                val h = job.mode
                req.addOption("-f", "bv*[height<=$h]+ba/b[height<=$h]/bv*+ba/b")
                req.addOption("-S", "res:$h,ext:mp4:m4a")
                req.addOption("--merge-output-format", "mp4")
            }
        }

        publish("Starting: ${job.url}", 0, true)
        YoutubeDL.getInstance().execute(req, job.url) { progress, eta, line ->
            val p = progress.toInt().coerceIn(0, 100)
            val extra = if (eta > 0) " · ${eta}s left" else ""
            publish("Downloading $p%$extra", p, true)
            if (line.contains("[Merger]") || line.contains("[ExtractAudio]")) publish("Processing…", 100, true)
        }

        val files = work.listFiles()?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }.orEmpty()
        if (files.isEmpty()) throw IllegalStateException("Nothing was downloaded")
        files.forEach { f ->
            saveToDownloads(f)
            Store.addHistory(this, HistoryItem(f.nameWithoutExtension, job.url, job.mode, System.currentTimeMillis(), true))
        }
        work.deleteRecursively()
        publish("Saved ${files.size} file(s) to Downloads/$FOLDER", 100, false)
    }

    private var lastUri: android.net.Uri? = null
    private var lastMime: String = "*/*"

    private fun saveToDownloads(f: File) {
        val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "application/octet-stream"
        if (Build.VERSION.SDK_INT >= 29) {
            val values = ContentValues().apply {
                put(MediaStore.Downloads.DISPLAY_NAME, f.name)
                put(MediaStore.Downloads.MIME_TYPE, mime)
                put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + FOLDER)
                put(MediaStore.Downloads.IS_PENDING, 1)
            }
            val uri = contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, values)
                ?: throw IllegalStateException("Could not create file in Downloads")
            contentResolver.openOutputStream(uri)!!.use { out -> f.inputStream().use { it.copyTo(out) } }
            values.clear()
            values.put(MediaStore.Downloads.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
            lastUri = uri; lastMime = mime
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), FOLDER).apply { mkdirs() }
            val dest = File(dir, f.name)
            f.copyTo(dest, overwrite = true)
            MediaScannerConnection.scanFile(this, arrayOf(dest.absolutePath), arrayOf(mime), null)
        }
    }

    private var lastNotif = 0L
    private fun publish(text: String, progress: Int, busy: Boolean) {
        Bus.status.value = Status(text, progress, busy)
        val now = System.currentTimeMillis()
        if (now - lastNotif > 700 || !busy) {
            lastNotif = now
            goForeground(text, progress)
        }
    }

    private fun openAppIntent() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun goForeground(text: String, progress: Int) {
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download)
            .setContentTitle("Downloader Master")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(openAppIntent())
            .setProgress(100, progress.coerceAtLeast(0), progress < 0)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, NOTIF_ID, n, type)
    }

    private fun showDone(text: String) {
        val uri = lastUri
        val tap = if (uri != null) PendingIntent.getActivity(
            this, 1,
            Intent(Intent.ACTION_VIEW).setDataAndType(uri, lastMime)
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        ) else openAppIntent()
        lastUri = null
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(android.R.drawable.stat_sys_download_done)
            .setContentTitle("Downloader Master")
            .setContentText(text)
            .setAutoCancel(true)
            .setOngoing(false)
            .setTimeoutAfter(15_000)
            .setContentIntent(tap)
            .build()
        getSystemService(NotificationManager::class.java).notify(NOTIF_ID + 1, n)
    }

    override fun onDestroy() {
        queue.close()
        scope.cancel()
        super.onDestroy()
    }
}
