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
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.IBinder
import android.provider.MediaStore
import android.webkit.MimeTypeMap
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import java.io.File
import java.util.concurrent.atomic.AtomicInteger

class DownloadService : Service() {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val queue = Channel<String>(Channel.UNLIMITED)
    private val pending = AtomicInteger(0)

    companion object {
        private const val CHANNEL = "downloads"
        private const val NOTIF_ID = 7
        private const val DONE_ID = 8
        private const val UPDATE = "__update__"
        const val FOLDER = "Downloader Master"

        fun start(c: Context, ids: List<String>) {
            ContextCompat.startForegroundService(
                c, Intent(c, DownloadService::class.java).putStringArrayListExtra("ids", ArrayList(ids))
            )
        }

        fun updateEngine(c: Context) {
            ContextCompat.startForegroundService(
                c, Intent(c, DownloadService::class.java).putStringArrayListExtra("ids", arrayListOf(UPDATE))
            )
        }
    }

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        if (Build.VERSION.SDK_INT >= 26) {
            getSystemService(NotificationManager::class.java)
                .createNotificationChannel(NotificationChannel(CHANNEL, "Downloads", NotificationManager.IMPORTANCE_LOW))
        }
        foreground("Starting…", -1, force = true)
        scope.launch { worker() }
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        foreground("Preparing…", -1, force = true)
        val ids = intent?.getStringArrayListExtra("ids").orEmpty()
        ids.forEach { pending.incrementAndGet(); queue.trySend(it) }
        if (ids.isEmpty() && pending.get() == 0) finish(null)
        return START_NOT_STICKY
    }

    private var doneText: String? = null
    private var doneUri: Uri? = null
    private var doneMime: String? = null

    private suspend fun worker() {
        for (id in queue) {
            try {
                foreground("Loading engine…", -1, force = true)
                Engine.init(this)
                if (id == UPDATE) {
                    foreground("Updating download engine…", -1, force = true)
                    val r = YoutubeDL.getInstance().updateYoutubeDL(applicationContext)
                    Prefs.setLastUpdate(this, System.currentTimeMillis())
                    doneText = "Engine: $r"
                } else {
                    Engine.maybeUpdate(this)
                    download(id)
                }
            } catch (t: Throwable) {
                val msg = t.message?.lines()?.lastOrNull { it.isNotBlank() }?.removePrefix("ERROR: ") ?: "Download failed"
                if (id != UPDATE) Downloads.update(this, id) { it.state = "failed"; it.error = msg.take(160) }
                doneText = "Failed: ${msg.take(80)}"
                doneUri = null
            }
            if (pending.decrementAndGet() <= 0) finish(doneText)
        }
    }

    private fun download(id: String) {
        val item = Downloads.get(this, id) ?: return
        Downloads.update(this, id) { it.state = "running"; it.progress = 0; it.error = null }
        val work = File(cacheDir, "dl_$id").apply { deleteRecursively(); mkdirs() }
        val req = YoutubeDLRequest(item.url)
        req.addOption("-o", work.absolutePath + "/%(title).90B.%(ext)s")
        req.addOption("--no-mtime")
        req.addOption("--no-playlist") // a pure playlist link still downloads the whole playlist
        when (item.mode) {
            "mp3" -> {
                req.addOption("-f", "ba/b")
                req.addOption("-x")
                req.addOption("--audio-format", "mp3")
                req.addOption("--audio-quality", "0")
                // Album art + title/artist tags
                req.addOption("--embed-thumbnail")
                req.addOption("--convert-thumbnails", "jpg")
                req.addOption("--ppa", "ThumbnailsConvertor+FFmpeg_o:-c:v mjpeg -vf crop=\"'if(gt(ih,iw),iw,ih)':'if(gt(iw,ih),ih,iw)'\"")
                req.addOption("--embed-metadata")
                req.addOption("--parse-metadata", "%(artist,uploader,channel)s:%(artist)s")
            }
            "best" -> {
                req.addOption("--embed-metadata")
                req.addOption("-f", "bv*+ba/b")
                req.addOption("-S", "res,ext:mp4:m4a")
                req.addOption("--merge-output-format", "mp4")
            }
            else -> {
                val h = item.mode
                req.addOption("--embed-metadata")
                req.addOption("-f", "bv*[height<=$h]+ba/b[height<=$h]/bv*+ba/b")
                req.addOption("-S", "res:$h,ext:mp4:m4a")
                req.addOption("--merge-output-format", "mp4")
            }
        }

        var last = 0L
        YoutubeDL.getInstance().execute(req, id) { progress, eta, line ->
            val now = System.currentTimeMillis()
            val processing = line.contains("[Merger]") || line.contains("[ExtractAudio]")
            if (now - last > 500 || processing) {
                last = now
                val p = progress.toInt().coerceIn(0, 100)
                Downloads.update(this, id, persist = false) { it.progress = p; it.eta = eta }
                foreground(if (processing) "Processing ${item.title}" else "$p% · ${item.title}", if (processing) -1 else p)
            }
        }

        val files = work.listFiles()?.filter { it.isFile && !it.name.endsWith(".part") && !it.name.endsWith(".ytdl") }
            ?.sortedBy { it.name }.orEmpty()
        if (files.isEmpty()) throw IllegalStateException("Nothing was downloaded")
        files.forEachIndexed { i, f ->
            val mime = MimeTypeMap.getSingleton().getMimeTypeFromExtension(f.extension.lowercase()) ?: "application/octet-stream"
            val uri = save(f, mime)
            if (i == 0) {
                Downloads.update(this, id) {
                    it.state = "done"; it.progress = 100; it.title = f.nameWithoutExtension
                    it.uri = uri.toString(); it.mime = mime; it.size = f.length()
                }
            } else {
                val extra = Downloads.add(this, item.url, f.nameWithoutExtension, item.thumb, item.mode)
                Downloads.update(this, extra.id) {
                    it.state = "done"; it.progress = 100; it.uri = uri.toString(); it.mime = mime; it.size = f.length()
                }
            }
            doneUri = uri; doneMime = mime
        }
        work.deleteRecursively()
        doneText = if (files.size == 1) "Saved: ${files[0].nameWithoutExtension}" else "Saved ${files.size} files"
    }

    /** Videos go to Movies, audio to Music (so Gallery / music apps show them), anything else to Downloads. */
    private fun save(f: File, mime: String): Uri {
        val isVideo = mime.startsWith("video/")
        val isAudio = mime.startsWith("audio/")
        val dirName = when {
            isVideo -> Environment.DIRECTORY_MOVIES
            isAudio -> Environment.DIRECTORY_MUSIC
            else -> Environment.DIRECTORY_DOWNLOADS
        }
        return if (Build.VERSION.SDK_INT >= 29) {
            val collection = when {
                isVideo -> MediaStore.Video.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                isAudio -> MediaStore.Audio.Media.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
                else -> MediaStore.Downloads.getContentUri(MediaStore.VOLUME_EXTERNAL_PRIMARY)
            }
            val values = ContentValues().apply {
                put(MediaStore.MediaColumns.DISPLAY_NAME, f.name)
                put(MediaStore.MediaColumns.MIME_TYPE, mime)
                put(MediaStore.MediaColumns.RELATIVE_PATH, "$dirName/$FOLDER")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
                put(MediaStore.MediaColumns.DATE_ADDED, System.currentTimeMillis() / 1000)
                put(MediaStore.MediaColumns.DATE_MODIFIED, System.currentTimeMillis() / 1000)
            }
            val uri = contentResolver.insert(collection, values)
                ?: throw IllegalStateException("Couldn't save the file to your phone")
            contentResolver.openOutputStream(uri)!!.use { out -> f.inputStream().use { it.copyTo(out) } }
            values.clear()
            values.put(MediaStore.MediaColumns.IS_PENDING, 0)
            contentResolver.update(uri, values, null, null)
            uri
        } else {
            @Suppress("DEPRECATION")
            val dir = File(Environment.getExternalStoragePublicDirectory(dirName), FOLDER).apply { mkdirs() }
            val dest = File(dir, f.name)
            f.copyTo(dest, overwrite = true)
            MediaScannerConnection.scanFile(this, arrayOf(dest.absolutePath), arrayOf(mime), null)
            Uri.fromFile(dest)
        }
    }

    private fun appIntent() = PendingIntent.getActivity(
        this, 0, Intent(this, MainActivity::class.java).putExtra("tab", "downloads")
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private var lastNotif = 0L
    private fun foreground(text: String, progress: Int, force: Boolean = false) {
        val now = System.currentTimeMillis()
        if (!force && now - lastNotif < 400) return
        lastNotif = now
        val n = NotificationCompat.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.ic_stat)
            .setContentTitle("Downloading")
            .setContentText(text)
            .setOngoing(true)
            .setOnlyAlertOnce(true)
            .setContentIntent(appIntent())
            .setProgress(100, progress.coerceAtLeast(0), progress < 0)
            .build()
        val type = if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC else 0
        ServiceCompat.startForeground(this, NOTIF_ID, n, type)
    }

    private fun finish(text: String?) {
        ServiceCompat.stopForeground(this, ServiceCompat.STOP_FOREGROUND_REMOVE)
        val nm = getSystemService(NotificationManager::class.java)
        nm.cancel(NOTIF_ID)
        if (text != null) {
            val uri = doneUri
            val tap = if (uri != null && uri.scheme == "content") PendingIntent.getActivity(
                this, 1,
                Intent(Intent.ACTION_VIEW).setDataAndType(uri, doneMime)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION or Intent.FLAG_ACTIVITY_NEW_TASK),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
            ) else appIntent()
            val n = NotificationCompat.Builder(this, CHANNEL)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Downloader Master")
                .setContentText(text)
                .setAutoCancel(true)
                .setTimeoutAfter(15_000)
                .setContentIntent(tap)
                .build()
            nm.notify(DONE_ID, n)
        }
        doneText = null; doneUri = null
        stopSelf()
    }

    override fun onDestroy() {
        queue.close()
        scope.cancel()
        super.onDestroy()
    }
}
