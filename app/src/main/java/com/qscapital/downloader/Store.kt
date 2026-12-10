package com.qscapital.downloader

import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.util.LruCache
import com.yausername.ffmpeg.FFmpeg
import com.yausername.youtubedl_android.YoutubeDL
import com.yausername.youtubedl_android.YoutubeDLRequest
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL
import java.util.UUID

/** One row in the Downloads tab. */
data class Item(
    val id: String,
    val url: String,
    var title: String,
    var thumb: String?,
    val mode: String,            // "best", "1080", "720", ... or "mp3"
    var state: String,           // queued, running, done, failed
    var progress: Int = 0,
    var eta: Long = 0,
    var uri: String? = null,
    var mime: String? = null,
    var size: Long = 0,
    var error: String? = null,
    val time: Long = System.currentTimeMillis(),
)

object Bus {
    /** Bumped whenever the download list changes; the screen re-renders on it. */
    val version = MutableStateFlow(0)
}

object Prefs {
    private fun p(c: Context) = c.getSharedPreferences("qs", Context.MODE_PRIVATE)
    /** Format remembered from the share popup, or null to ask every time. */
    fun remembered(c: Context): String? = p(c).getString("remembered", null)
    fun setRemembered(c: Context, v: String?) = p(c).edit().putString("remembered", v).apply()
    fun lastUpdate(c: Context) = p(c).getLong("lastUpdate", 0L)
    fun setLastUpdate(c: Context, v: Long) = p(c).edit().putLong("lastUpdate", v).apply()
    fun lastClip(c: Context) = p(c).getString("lastClip", "")!!
    fun setLastClip(c: Context, v: String) = p(c).edit().putString("lastClip", v).apply()
}

object Downloads {
    private val items = mutableListOf<Item>()
    private var loaded = false

    @Synchronized
    fun all(c: Context): List<Item> { load(c); return items.map { it.copy() } }

    @Synchronized
    fun get(c: Context, id: String): Item? { load(c); return items.firstOrNull { it.id == id }?.copy() }

    @Synchronized
    fun add(c: Context, url: String, title: String?, thumb: String?, mode: String): Item {
        load(c)
        val it = Item(UUID.randomUUID().toString(), url, title ?: url, thumb, mode, "queued")
        items.add(0, it)
        save(c)
        return it.copy()
    }

    /** Applies [change] to the item. Pass persist=false for frequent progress ticks. */
    @Synchronized
    fun update(c: Context, id: String, persist: Boolean = true, change: (Item) -> Unit) {
        load(c)
        items.firstOrNull { it.id == id }?.let(change)
        if (persist) save(c) else Bus.version.value++
    }

    @Synchronized
    fun remove(c: Context, id: String) { load(c); items.removeAll { it.id == id }; save(c) }

    @Synchronized
    fun clear(c: Context) { load(c); items.removeAll { it.state != "running" && it.state != "queued" }; save(c) }

    private fun load(c: Context) {
        if (loaded) return
        loaded = true
        val arr = JSONArray(c.getSharedPreferences("qs", Context.MODE_PRIVATE).getString("items", "[]"))
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            var state = o.optString("state")
            // Anything unfinished from a previous run (app killed) is marked failed so it can be retried.
            if (state == "running" || state == "queued") state = "failed"
            items.add(
                Item(
                    o.optString("id"), o.optString("url"), o.optString("title"), o.optString("thumb").ifEmpty { null },
                    o.optString("mode"), state, o.optInt("progress"), 0, o.optString("uri").ifEmpty { null },
                    o.optString("mime").ifEmpty { null }, o.optLong("size"), o.optString("error").ifEmpty { null },
                    o.optLong("time"),
                )
            )
        }
    }

    private fun save(c: Context) {
        val arr = JSONArray()
        items.take(200).forEach {
            arr.put(
                JSONObject().put("id", it.id).put("url", it.url).put("title", it.title).put("thumb", it.thumb ?: "")
                    .put("mode", it.mode).put("state", it.state).put("progress", it.progress).put("uri", it.uri ?: "")
                    .put("mime", it.mime ?: "").put("size", it.size).put("error", it.error ?: "").put("time", it.time)
            )
        }
        c.getSharedPreferences("qs", Context.MODE_PRIVATE).edit().putString("items", arr.toString()).apply()
        Bus.version.value++
    }
}

object Engine {
    @Volatile private var ready = false

    @Synchronized
    fun init(c: Context) {
        if (ready) return
        YoutubeDL.getInstance().init(c.applicationContext)
        FFmpeg.getInstance().init(c.applicationContext)
        ready = true
    }

    /** Sites change often: refresh yt-dlp at most once a day. */
    fun maybeUpdate(c: Context) {
        if (System.currentTimeMillis() - Prefs.lastUpdate(c) < 24L * 3600 * 1000) return
        try {
            YoutubeDL.getInstance().updateYoutubeDL(c.applicationContext)
            Prefs.setLastUpdate(c, System.currentTimeMillis())
        } catch (_: Throwable) { }
    }
}

data class Preview(
    val url: String,
    val title: String,
    val thumb: String?,
    val duration: Int,
    val site: String,
    val heights: List<Int>,
    val playlistCount: Int,
    private val formats: JSONArray?,
) {
    private fun size(f: JSONObject): Long {
        val s = f.optLong("filesize", 0L)
        return if (s > 0) s else f.optLong("filesize_approx", 0L)
    }

    private fun isVideo(f: JSONObject) = f.optString("vcodec", "none") != "none"
    private fun isAudioOnly(f: JSONObject) = !isVideo(f) && f.optString("acodec", "none") != "none"

    /** Rough size in bytes for a mode, or 0 if unknown. */
    fun estimate(mode: String): Long {
        if (mode == "mp3") return if (duration > 0) duration * 40_000L else 0 // ~320 kbps
        val fs = formats ?: return 0
        val list = (0 until fs.length()).map { fs.getJSONObject(it) }
        val limit = mode.toIntOrNull() ?: Int.MAX_VALUE
        val video = list.filter { isVideo(it) && it.optInt("height", 0) in 1..limit }
            .maxWithOrNull(compareBy<JSONObject> { it.optInt("height") }.thenBy { it.optDouble("tbr", 0.0) }) ?: return 0
        val v = size(video)
        if (v == 0L) return 0
        if (video.optString("acodec", "none") != "none") return v
        val audio = list.filter { isAudioOnly(it) }.maxByOrNull { it.optDouble("tbr", 0.0) }
        return v + (audio?.let { size(it) } ?: 0L)
    }

    companion object {
        fun fetch(url: String): Preview {
            val req = YoutubeDLRequest(url)
            req.addOption("-J")
            req.addOption("--flat-playlist")
            req.addOption("--no-playlist")
            req.addOption("--no-warnings")
            val out = YoutubeDL.getInstance().execute(req, "preview_$url").out
            val json = out.lines().lastOrNull { it.trim().startsWith("{") } ?: throw IllegalStateException("No info")
            val o = JSONObject(json)
            val isPlaylist = o.optString("_type") == "playlist"
            val entries = o.optJSONArray("entries")
            var thumb = o.optString("thumbnail").ifEmpty { null }
            if (thumb == null) {
                val thumbs = o.optJSONArray("thumbnails")
                if (thumbs != null && thumbs.length() > 0) thumb = thumbs.getJSONObject(thumbs.length() - 1).optString("url").ifEmpty { null }
            }
            if (thumb == null && entries != null && entries.length() > 0) {
                val t = entries.getJSONObject(0).optJSONArray("thumbnails")
                if (t != null && t.length() > 0) thumb = t.getJSONObject(t.length() - 1).optString("url").ifEmpty { null }
            }
            val formats = o.optJSONArray("formats")
            val heights = mutableSetOf<Int>()
            if (formats != null) for (i in 0 until formats.length()) {
                val f = formats.getJSONObject(i)
                val h = f.optInt("height", 0)
                if (f.optString("vcodec", "none") != "none" && h >= 144) heights.add(h)
            }
            val nice = listOf(2160, 1440, 1080, 720, 480, 360).filter { std -> heights.any { it >= std } }
            return Preview(
                url,
                o.optString("title").ifEmpty { url },
                thumb,
                o.optDouble("duration", 0.0).toInt(),
                o.optString("extractor_key").ifEmpty { o.optString("extractor") }.ifEmpty { "Web" },
                nice,
                if (isPlaylist) (entries?.length() ?: o.optInt("playlist_count", 0)) else 0,
                formats,
            )
        }
    }
}

object Thumbs {
    private val cache = LruCache<String, Bitmap>(40)
    fun cached(url: String): Bitmap? = cache.get(url)

    /** Blocking: call from a background thread. */
    fun load(url: String): Bitmap? {
        cache.get(url)?.let { return it }
        return try {
            val con = URL(url).openConnection() as HttpURLConnection
            con.connectTimeout = 8000
            con.readTimeout = 8000
            con.setRequestProperty("User-Agent", "Mozilla/5.0")
            val opts = BitmapFactory.Options().apply { inSampleSize = 2 }
            val bmp = con.inputStream.use { BitmapFactory.decodeStream(it, null, opts) }
            con.disconnect()
            bmp?.also { cache.put(url, it) }
        } catch (_: Throwable) { null }
    }
}

object Fmt {
    private val urlRegex = Regex("""https?://[^\s"'<>]+""")
    fun urls(text: String?): List<String> =
        urlRegex.findAll(text ?: "").map { it.value.trimEnd('.', ',', ')', ']') }.distinct().toList()

    fun size(b: Long): String = when {
        b <= 0 -> ""
        b >= 1_000_000_000 -> String.format("%.1f GB", b / 1e9)
        b >= 1_000_000 -> "${(b / 1e6).toInt()} MB"
        else -> "${(b / 1e3).toInt()} KB"
    }

    fun time(sec: Int): String {
        if (sec <= 0) return ""
        val h = sec / 3600; val m = (sec % 3600) / 60; val s = sec % 60
        return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%d:%02d", m, s)
    }

    fun mode(m: String) = when (m) { "mp3" -> "MP3"; "best" -> "Best video"; else -> "${m}p" }
    fun label(m: String) = when (m) { "mp3" -> "MP3"; "best" -> "MP4 (best quality)"; else -> "MP4 ${m}p" }
}
