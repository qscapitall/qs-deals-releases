package com.qscapital.yotube

import android.app.Application
import android.content.Context
import android.webkit.CookieManager
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import okhttp3.OkHttpClient
import okhttp3.RequestBody.Companion.toRequestBody
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.downloader.Downloader
import org.schabi.newpipe.extractor.downloader.Response
import org.schabi.newpipe.extractor.exceptions.ReCaptchaException
import org.schabi.newpipe.extractor.localization.ContentCountry
import org.schabi.newpipe.extractor.localization.Localization
import java.util.concurrent.TimeUnit
import org.schabi.newpipe.extractor.downloader.Request as NpRequest

val AppScope = CoroutineScope(SupervisorJob() + Dispatchers.Main.immediate)

class App : Application() {
    override fun onCreate() {
        super.onCreate()
        NewPipe.init(NpDownloader(), Localization("en", "US"), ContentCountry("US"))
        PoToken.init(this)
        org.schabi.newpipe.extractor.services.youtube.extractors.YoutubeStreamExtractor.setPoTokenProvider(PoToken)
        Prefs.init(this)
        YT.cookie = Prefs.cookie
        Player.init(this)
        Downloads.init(this)
    }
}

object Net {
    const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64; rv:140.0) Gecko/20100101 Firefox/140.0"
    const val ACCENT = 0xFFE53935
    val http: OkHttpClient = OkHttpClient.Builder()
        .connectTimeout(20, TimeUnit.SECONDS)
        .readTimeout(30, TimeUnit.SECONDS)
        .build()
}

/** HTTP bridge for the stream extractor. */
class NpDownloader : Downloader() {
    override fun execute(request: NpRequest): Response {
        val method = request.httpMethod()
        val data = request.dataToSend()
        val body = data?.toRequestBody() ?: if (method == "POST") ByteArray(0).toRequestBody() else null
        val b = okhttp3.Request.Builder().method(method, body).url(request.url()).header("User-Agent", Net.UA)
        request.headers().forEach { (k, vs) -> b.removeHeader(k); vs.forEach { v -> b.addHeader(k, v) } }
        Net.http.newCall(b.build()).execute().use { r ->
            if (r.code == 429) throw ReCaptchaException("reCaptcha challenge", request.url())
            return Response(r.code, r.message, r.headers.toMultimap(), r.body?.string(), r.request.url.toString())
        }
    }
}

object Prefs {
    private lateinit var ctx: Context
    val appCtx: Context get() = ctx
    fun init(c: Context) { ctx = c.applicationContext }
    private val sp get() = ctx.getSharedPreferences("ytplus", Context.MODE_PRIVATE)
    var cookie: String?
        get() = sp.getString("cookie", null)
        set(v) { sp.edit().putString("cookie", v).apply() }
    var quality: Int
        get() = sp.getInt("quality", 720)
        set(v) { sp.edit().putInt("quality", v).apply() }
    var autoplay: Boolean
        get() = sp.getBoolean("autoplay", true)
        set(v) { sp.edit().putBoolean("autoplay", v).apply() }
    var recent: List<String>
        get() = sp.getString("recent", "")!!.split("\n").filter { it.isNotBlank() }
        set(v) { sp.edit().putString("recent", v.take(12).joinToString("\n")).apply() }
    fun addRecent(q: String) { recent = listOf(q) + recent.filter { it != q } }
}

/** Global UI state. */
object Ui {
    var accountVersion by mutableIntStateOf(0)
    var account by mutableStateOf<Triple<String, String?, String>?>(null)
    var pip by mutableStateOf(false)
    var shortsStart by mutableStateOf<Item?>(null)
    var saveTarget by mutableStateOf<String?>(null)      // video id for the "Save to playlist" sheet
    var downloadTarget by mutableStateOf<Item?>(null)    // video for the download quality sheet

    fun setCookie(c: String?) {
        Prefs.cookie = c
        YT.cookie = c
        YT.reset()
        account = null
        if (c == null) CookieManager.getInstance().removeAllCookies(null)
        Feeds.clear()
        accountVersion++
    }
}

fun ytThumb(id: String) = "https://i.ytimg.com/vi/$id/hqdefault.jpg"

fun fmtCount(n: Long): String = when {
    n < 0 -> ""
    n < 1_000 -> "$n"
    n < 1_000_000 -> trim(n / 1_000.0) + "K"
    n < 1_000_000_000 -> trim(n / 1_000_000.0) + "M"
    else -> trim(n / 1_000_000_000.0) + "B"
}
private fun trim(d: Double) = if (d >= 10) d.toLong().toString() else String.format("%.1f", d).removeSuffix(".0")

fun fmtDuration(sec: Long): String? {
    if (sec <= 0) return null
    val h = sec / 3600; val m = (sec % 3600) / 60; val s = sec % 60
    return if (h > 0) String.format("%d:%02d:%02d", h, m, s) else String.format("%d:%02d", m, s)
}
