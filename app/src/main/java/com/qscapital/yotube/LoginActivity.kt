package com.qscapital.yotube

import android.annotation.SuppressLint
import android.os.Bundle
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.ComponentActivity

/** Google sign-in page; saves the YouTube session cookies when done. */
class LoginActivity : ComponentActivity() {
    @SuppressLint("SetJavaScriptEnabled")
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val cm = CookieManager.getInstance()
        cm.removeAllCookies(null)
        val wv = WebView(this)
        cm.setAcceptThirdPartyCookies(wv, true)
        wv.settings.javaScriptEnabled = true
        wv.settings.domStorageEnabled = true
        wv.settings.userAgentString = wv.settings.userAgentString.replace("; wv", "")
        wv.webViewClient = object : WebViewClient() {
            override fun onPageFinished(view: WebView, url: String) { check(url) }
        }
        setContentView(wv)
        wv.loadUrl("https://accounts.google.com/ServiceLogin?service=youtube&passive=true&hl=en" +
            "&continue=https%3A%2F%2Fwww.youtube.com%2Fsignin%3Faction_handle_signin%3Dtrue%26hl%3Den%26next%3D%252F")
    }

    private fun check(url: String) {
        if (!url.contains("youtube.com")) return
        val c = CookieManager.getInstance().getCookie("https://www.youtube.com") ?: return
        if (c.contains("SAPISID=")) {
            CookieManager.getInstance().flush()
            Ui.setCookie(c)
            finish()
        }
    }
}
