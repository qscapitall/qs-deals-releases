package com.qscapital.qtube

import android.Manifest
import android.app.PictureInPictureParams
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.util.Rational
import android.widget.EditText
import androidx.activity.OnBackPressedCallback
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import org.mozilla.geckoview.AllowOrDeny
import org.mozilla.geckoview.GeckoResult
import org.mozilla.geckoview.GeckoSession
import org.mozilla.geckoview.GeckoSession.PermissionDelegate
import org.mozilla.geckoview.GeckoSession.PromptDelegate
import org.mozilla.geckoview.GeckoSession.PromptDelegate.*
import org.mozilla.geckoview.GeckoSessionSettings
import org.mozilla.geckoview.GeckoView
import org.mozilla.geckoview.MediaSession

class MainActivity : AppCompatActivity() {
    private val HOME = "https://m.youtube.com/"
    private lateinit var view: GeckoView
    private lateinit var session: GeckoSession
    private var canBack = false
    private var fullscreen = false
    private var pip = false
    private var pendingFile: FilePrompt? = null
    private var pendingFileResult: GeckoResult<PromptResponse>? = null

    private val pickFile = registerForActivityResult(ActivityResultContracts.GetContent()) { uri ->
        val p = pendingFile; val r = pendingFileResult
        pendingFile = null; pendingFileResult = null
        if (p != null && r != null) r.complete(if (uri != null) p.confirm(this, uri) else p.dismiss())
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        view = GeckoView(this)
        setContentView(view)
        newSession()
        val start = ytUrl(intent) ?: HOME
        Gecko.whenReady { session.loadUri(start) }

        if (Build.VERSION.SDK_INT >= 33)
            registerForActivityResult(ActivityResultContracts.RequestPermission()) {}
                .launch(Manifest.permission.POST_NOTIFICATIONS)

        onBackPressedDispatcher.addCallback(this, object : OnBackPressedCallback(true) {
            override fun handleOnBackPressed() {
                when {
                    fullscreen -> session.exitFullScreen()
                    canBack -> session.goBack()
                    else -> moveTaskToBack(true) // keep playing in background
                }
            }
        })
    }

    private fun newSession() {
        session = GeckoSession(
            GeckoSessionSettings.Builder()
                .userAgentMode(GeckoSessionSettings.USER_AGENT_MODE_MOBILE)
                .build()
        )
        session.navigationDelegate = object : GeckoSession.NavigationDelegate {
            override fun onCanGoBack(s: GeckoSession, b: Boolean) { canBack = b }
            override fun onLoadRequest(
                s: GeckoSession, request: GeckoSession.NavigationDelegate.LoadRequest
            ): GeckoResult<AllowOrDeny>? {
                val u = request.uri
                if (listOf("http", "about:", "data:", "blob:", "moz-extension:", "resource:").any { u.startsWith(it) })
                    return null
                // "Open in app" intents are ignored; mail/phone/etc. go to the system.
                if (!u.startsWith("intent:") && !u.startsWith("vnd.youtube"))
                    runCatching { startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(u))) }
                return GeckoResult.fromValue(AllowOrDeny.DENY)
            }
            override fun onNewSession(s: GeckoSession, uri: String): GeckoResult<GeckoSession>? {
                s.loadUri(uri); return null
            }
        }
        session.contentDelegate = object : GeckoSession.ContentDelegate {
            override fun onFullScreen(s: GeckoSession, full: Boolean) { setFullscreen(full) }
            override fun onCrash(s: GeckoSession) { restart() }
            override fun onKill(s: GeckoSession) { restart() }
        }
        session.mediaSessionDelegate = object : MediaSession.Delegate {
            override fun onActivated(s: GeckoSession, m: MediaSession) { Player.media = m }
            override fun onDeactivated(s: GeckoSession, m: MediaSession) {
                if (Player.media == m) { Player.media = null; Player.playing = false; Player.changed() }
            }
            override fun onMetadata(s: GeckoSession, m: MediaSession, meta: MediaSession.Metadata) {
                Player.title = meta.title?.takeIf { it.isNotBlank() } ?: "QTube"; Player.changed()
            }
            override fun onPlay(s: GeckoSession, m: MediaSession) { Player.media = m; Player.playing = true; Player.changed() }
            override fun onPause(s: GeckoSession, m: MediaSession) { Player.playing = false; Player.changed() }
            override fun onStop(s: GeckoSession, m: MediaSession) { Player.playing = false; Player.changed() }
        }
        session.permissionDelegate = object : PermissionDelegate {
            override fun onContentPermissionRequest(
                s: GeckoSession, perm: PermissionDelegate.ContentPermission
            ): GeckoResult<Int>? {
                val allow = perm.permission in listOf(
                    PermissionDelegate.PERMISSION_AUTOPLAY_AUDIBLE,
                    PermissionDelegate.PERMISSION_AUTOPLAY_INAUDIBLE,
                    PermissionDelegate.PERMISSION_STORAGE_ACCESS,
                    PermissionDelegate.PERMISSION_PERSISTENT_STORAGE,
                    PermissionDelegate.PERMISSION_MEDIA_KEY_SYSTEM_ACCESS
                )
                return GeckoResult.fromValue(
                    if (allow) PermissionDelegate.ContentPermission.VALUE_ALLOW
                    else PermissionDelegate.ContentPermission.VALUE_DENY
                )
            }
        }
        session.promptDelegate = Prompts()
        session.open(Gecko.get(this))
        view.setSession(session)
    }

    private fun restart() {
        runCatching { session.close() }
        view.releaseSession()
        newSession()
        session.loadUri(HOME)
    }

    private fun setFullscreen(full: Boolean) {
        fullscreen = full
        val c = WindowCompat.getInsetsController(window, window.decorView)
        if (full) {
            WindowCompat.setDecorFitsSystemWindows(window, false)
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            c.show(WindowInsetsCompat.Type.systemBars())
            WindowCompat.setDecorFitsSystemWindows(window, true)
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    // Home button while watching full screen -> picture-in-picture.
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (fullscreen && Player.playing) runCatching {
            enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build())
        }
    }

    override fun onPictureInPictureModeChanged(inPip: Boolean, cfg: Configuration) {
        super.onPictureInPictureModeChanged(inPip, cfg)
        pip = inPip
    }

    override fun onPause() {
        super.onPause()
        if (Player.playing && !isInPictureInPictureMode && !isChangingConfigurations) runCatching {
            startForegroundService(Intent(this, PlaybackService::class.java))
        }
    }

    override fun onStop() {
        super.onStop()
        if (pip) { Player.pause(); pip = false } // PiP window closed
        session.setActive(true)
    }

    override fun onResume() {
        super.onResume()
        stopService(Intent(this, PlaybackService::class.java))
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        ytUrl(intent)?.let { u -> Gecko.whenReady { session.loadUri(u) } }
    }

    private fun ytUrl(i: Intent?): String? {
        val raw = when (i?.action) {
            Intent.ACTION_VIEW -> i.dataString
            Intent.ACTION_SEND -> i.getStringExtra(Intent.EXTRA_TEXT)
            else -> null
        } ?: return null
        val m = Regex("https?://\\S+").find(raw)?.value ?: return null
        val u = Uri.parse(m)
        val host = u.host ?: return null
        return when {
            host.endsWith("youtu.be") -> "https://m.youtube.com/watch?v=" + (u.path ?: "").trim('/') +
                (u.getQueryParameter("t")?.let { "&t=$it" } ?: "")
            host.endsWith("youtube.com") -> m.replace(Regex("://(www\\.)?youtube\\.com"), "://m.youtube.com")
            else -> null
        }
    }

    /** Native dialogs for page alerts, menus and file uploads. */
    inner class Prompts : PromptDelegate {
        private val done = java.util.Collections.newSetFromMap(java.util.WeakHashMap<GeckoResult<PromptResponse>, Boolean>())
        private fun finish(r: GeckoResult<PromptResponse>, v: PromptResponse) { if (done.add(r)) r.complete(v) }

        override fun onAlertPrompt(s: GeckoSession, p: AlertPrompt): GeckoResult<PromptResponse> {
            val r = GeckoResult<PromptResponse>()
            AlertDialog.Builder(this@MainActivity).setTitle(p.title).setMessage(p.message)
                .setPositiveButton(android.R.string.ok) { _, _ -> }
                .setOnDismissListener { finish(r, p.dismiss()) }.show()
            return r
        }

        override fun onButtonPrompt(s: GeckoSession, p: ButtonPrompt): GeckoResult<PromptResponse> {
            val r = GeckoResult<PromptResponse>()
            AlertDialog.Builder(this@MainActivity).setTitle(p.title).setMessage(p.message)
                .setPositiveButton(android.R.string.ok) { _, _ -> finish(r, p.confirm(ButtonPrompt.Type.POSITIVE)) }
                .setNegativeButton(android.R.string.cancel) { _, _ -> finish(r, p.confirm(ButtonPrompt.Type.NEGATIVE)) }
                .setOnDismissListener { finish(r, p.dismiss()) }.show()
            return r
        }

        override fun onTextPrompt(s: GeckoSession, p: TextPrompt): GeckoResult<PromptResponse> {
            val r = GeckoResult<PromptResponse>()
            val input = EditText(this@MainActivity).apply { setText(p.defaultValue ?: "") }
            AlertDialog.Builder(this@MainActivity).setTitle(p.title).setMessage(p.message).setView(input)
                .setPositiveButton(android.R.string.ok) { _, _ -> finish(r, p.confirm(input.text.toString())) }
                .setOnDismissListener { finish(r, p.dismiss()) }.show()
            return r
        }

        override fun onChoicePrompt(s: GeckoSession, p: ChoicePrompt): GeckoResult<PromptResponse> {
            if (p.type == ChoicePrompt.Type.MULTIPLE) return GeckoResult.fromValue(p.dismiss())
            val flat = mutableListOf<ChoicePrompt.Choice>()
            fun add(cs: Array<ChoicePrompt.Choice>) {
                for (c in cs) if (c.items != null) add(c.items!!) else if (!c.separator && !c.disabled) flat += c
            }
            add(p.choices)
            val r = GeckoResult<PromptResponse>()
            AlertDialog.Builder(this@MainActivity).setTitle(p.title)
                .setItems(flat.map { it.label }.toTypedArray()) { _, i -> finish(r, p.confirm(flat[i])) }
                .setOnDismissListener { finish(r, p.dismiss()) }.show()
            return r
        }

        override fun onFilePrompt(s: GeckoSession, p: FilePrompt): GeckoResult<PromptResponse> {
            val r = GeckoResult<PromptResponse>()
            pendingFile = p; pendingFileResult = r
            pickFile.launch(p.mimeTypes?.firstOrNull()?.takeIf { it.isNotBlank() } ?: "*/*")
            return r
        }
    }
}
