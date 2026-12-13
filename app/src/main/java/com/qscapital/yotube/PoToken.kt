package com.qscapital.yotube

import android.annotation.SuppressLint
import android.content.Context
import android.os.Handler
import android.os.Looper
import android.util.Base64
import android.webkit.JavascriptInterface
import android.webkit.WebView
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import org.schabi.newpipe.extractor.NewPipe
import org.schabi.newpipe.extractor.services.youtube.InnertubeClientRequestInfo
import org.schabi.newpipe.extractor.services.youtube.PoTokenProvider
import org.schabi.newpipe.extractor.services.youtube.PoTokenResult
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import java.util.concurrent.CompletableFuture
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.TimeUnit

/**
 * Proves to YouTube that YoTube is a real browser (fixes "Sign in to confirm you're not a bot").
 * Runs YouTube's own check page in a hidden WebView and mints the tokens YouTube asks for.
 */
object PoToken : PoTokenProvider {
    private const val KEY = "AIzaSyDyT5W0Jh49F30Pqqtyfdf7pDLFKLJoAnw"
    private const val REQ = "O43z0dpjhgX20SCx4KAo"
    private const val UA = "Mozilla/5.0 (Windows NT 10.0; Win64; x64) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Safari/537.36"
    private lateinit var app: Context
    private val main = Handler(Looper.getMainLooper())

    private var web: WebView? = null
    private var expires = 0L
    private var visitor: String? = null
    private var streamingPot: String? = null
    private val pending = ConcurrentHashMap<String, CompletableFuture<String>>()
    private var ready: CompletableFuture<Unit>? = null

    fun init(c: Context) { app = c.applicationContext }

    override fun getWebClientPoToken(videoId: String): PoTokenResult? = try {
        get(videoId, false)
    } catch (e: Exception) {
        runCatching { get(videoId, true) }.getOrNull()
    }

    @Synchronized private fun get(videoId: String, force: Boolean): PoTokenResult {
        if (force || web == null || System.currentTimeMillis() > expires) {
            val info = InnertubeClientRequestInfo.ofWebClient()
            info.clientInfo.clientVersion = YoutubeParsingHelper.getClientVersion()
            visitor = YoutubeParsingHelper.getVisitorDataFromInnertube(info, NewPipe.getPreferredLocalization(),
                NewPipe.getPreferredContentCountry(), YoutubeParsingHelper.getYouTubeHeaders(),
                YoutubeParsingHelper.YOUTUBEI_V1_URL, null, false)
            start()
            streamingPot = mint(visitor!!)
        }
        return PoTokenResult(visitor!!, mint(videoId), streamingPot!!)
    }

    // ---------- set up the check ----------

    private fun post(url: String, body: String): String {
        val r = okhttp3.Request.Builder().url(url).post(body.toRequestBody("application/json+protobuf".toMediaType()))
            .header("User-Agent", UA).header("Accept", "application/json").header("x-goog-api-key", KEY)
            .header("x-user-agent", "grpc-web-javascript/0.1").build()
        Net.http.newCall(r).execute().use { if (it.code != 200) error("check failed ${it.code}"); return it.body!!.string() }
    }

    private fun challenge(raw: String): String {
        val outer = JSONArray(raw)
        val data = if (outer.length() > 1 && outer.opt(1) is String) {
            val bytes = b64(outer.getString(1)).map { (it + 97).toByte() }.toByteArray()
            JSONArray(String(bytes))
        } else outer.getJSONArray(0)
        fun firstString(a: JSONArray?) = a?.let { arr -> (0 until arr.length()).map { arr.opt(it) }.firstOrNull { it is String } as String? }
        return JSONObject()
            .put("interpreterJavascript", JSONObject().put("privateDoNotAccessOrElseSafeScriptWrappedValue", firstString(data.optJSONArray(1))))
            .put("program", data.getString(4)).put("globalName", data.getString(5)).toString()
    }

    private fun b64(s: String): ByteArray = Base64.decode(s.replace('-', '+').replace('_', '/').replace('.', '='), Base64.DEFAULT)
    private fun u8(bytes: ByteArray) = "new Uint8Array([" + bytes.joinToString(",") { (it.toInt() and 0xff).toString() } + "])"

    private fun start() {
        val f = CompletableFuture<Unit>(); ready = f
        val old = web
        main.post {
            old?.destroy()
            @SuppressLint("SetJavaScriptEnabled")
            val w = WebView(app)
            w.settings.javaScriptEnabled = true
            w.settings.userAgentString = UA
            w.settings.blockNetworkLoads = true
            w.addJavascriptInterface(Bridge, "Bridge")
            web = w
            val html = app.assets.open("botguard.html").bufferedReader().readText()
                .replace("</script>", "\nBridge.loaded()</script>")
            w.loadDataWithBaseURL("https://www.youtube.com", html, "text/html", "utf-8", null)
        }
        f.get(30, TimeUnit.SECONDS)
    }

    private object Bridge {
        @JavascriptInterface fun loaded() {
            Thread {
                try {
                    val data = challenge(post("https://www.youtube.com/api/jnn/v1/Create", "[\"$REQ\"]"))
                    main.post {
                        web?.evaluateJavascript("""
                            try { runBotGuard($data).then(function(r){ window.sig = r.signal; Bridge.checked(r.response); },
                                function(e){ Bridge.failed(String(e)); }); } catch (e) { Bridge.failed(String(e)); }
                        """.trimIndent(), null)
                    }
                } catch (e: Exception) { ready?.completeExceptionally(e) }
            }.start()
        }

        @JavascriptInterface fun checked(response: String) {
            Thread {
                try {
                    val it = JSONArray(post("https://www.youtube.com/api/jnn/v1/GenerateIT", "[\"$REQ\", \"$response\"]"))
                    val ttl = it.optLong(1, 3600)
                    expires = System.currentTimeMillis() + (ttl - 600).coerceAtLeast(300) * 1000
                    val token = u8(b64(it.getString(0)))
                    main.post { web?.evaluateJavascript("window.integrity = $token;") { ready?.complete(Unit) } }
                } catch (e: Exception) { ready?.completeExceptionally(e) }
            }.start()
        }

        @JavascriptInterface fun failed(msg: String) { ready?.completeExceptionally(IllegalStateException(msg)) }

        @JavascriptInterface fun minted(id: String, csv: String) {
            val bytes = csv.split(",").filter { it.isNotEmpty() }.map { it.toInt().toByte() }.toByteArray()
            pending.remove(id)?.complete(Base64.encodeToString(bytes, Base64.NO_WRAP).replace('+', '-').replace('/', '_'))
        }

        @JavascriptInterface fun mintFailed(id: String, msg: String) { pending.remove(id)?.completeExceptionally(IllegalStateException(msg)) }
    }

    private fun mint(id: String): String {
        val f = CompletableFuture<String>(); pending[id] = f
        val bytes = u8(id.toByteArray())
        main.post {
            web?.evaluateJavascript("""
                try { var t = mint(window.sig, window.integrity, $bytes); Bridge.minted(${JSONObject.quote(id)}, Array.prototype.join.call(t, ",")); }
                catch (e) { Bridge.mintFailed(${JSONObject.quote(id)}, String(e)); }
            """.trimIndent(), null)
        }
        return f.get(15, TimeUnit.SECONDS)
    }
}
