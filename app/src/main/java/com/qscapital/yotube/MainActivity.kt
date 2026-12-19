package com.qscapital.yotube

import android.Manifest
import android.app.PictureInPictureParams
import android.content.ComponentName
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.res.Configuration
import android.os.Build
import android.os.Bundle
import android.util.Rational
import androidx.activity.ComponentActivity
import androidx.activity.addCallback
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Home
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveableStateHolder
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.core.view.WindowCompat
import androidx.core.view.WindowInsetsCompat
import androidx.core.view.WindowInsetsControllerCompat
import androidx.media3.session.MediaController
import androidx.media3.session.SessionToken
import com.google.common.util.concurrent.ListenableFuture
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

class MainActivity : ComponentActivity() {
    companion object { const val ACTION_OPEN_PLAYER = "com.qscapital.yotube.OPEN_PLAYER" }
    private var controller: ListenableFuture<MediaController>? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            // Whole app 10% smaller (closer to YouTube's sizes)
            val d = androidx.compose.ui.platform.LocalDensity.current
            androidx.compose.runtime.CompositionLocalProvider(
                androidx.compose.ui.platform.LocalDensity provides androidx.compose.ui.unit.Density(d.density * 0.9f, d.fontScale)
            ) { YtTheme { Root(::setFullscreen) } }
        }
        onBackPressedDispatcher.addCallback(this) { if (!handleBack()) moveTaskToBack(true) }
        if (Build.VERSION.SDK_INT >= 33)
            registerForActivityResult(ActivityResultContracts.RequestPermission()) {}.launch(Manifest.permission.POST_NOTIFICATIONS)
        handleIntent(intent)
        Updater.check(this, manual = false)
    }

    override fun onStart() {
        super.onStart()
        if (controller == null) controller = MediaController.Builder(this,
            SessionToken(this, ComponentName(this, PlaybackService::class.java))).buildAsync()
    }

    override fun onDestroy() {
        controller?.let { MediaController.releaseFuture(it) }; controller = null
        super.onDestroy()
    }

    override fun onNewIntent(intent: Intent) { super.onNewIntent(intent); handleIntent(intent) }

    private fun handleIntent(i: Intent?) {
        if (i?.action == ACTION_OPEN_PLAYER) { // tapped the notification: bring the video window back
            if (Player.current != null) { Player.hidden = false; Player.expanded = false }
            return
        }
        val raw = when (i?.action) {
            Intent.ACTION_VIEW -> i.dataString
            Intent.ACTION_SEND -> i.getStringExtra(Intent.EXTRA_TEXT)
            else -> null
        } ?: return
        val id = idFromUrl(raw) ?: return
        Player.open(Item(Kind.VIDEO, id, "", thumb = ytThumb(id)))
    }

    private fun handleBack(): Boolean {
        when {
            Player.fullscreen -> setFullscreen(false)
            Player.current != null && Player.expanded && !Player.hidden -> Player.expanded = false
            Nav.stack.isNotEmpty() -> Nav.stack.removeAt(Nav.stack.lastIndex)
            Nav.tab != Route.Home -> Nav.tab = Route.Home
            else -> return false
        }
        return true
    }

    fun setFullscreen(on: Boolean) {
        Player.fullscreen = on
        if (on) Player.expanded = true
        val c = WindowCompat.getInsetsController(window, window.decorView)
        if (on) {
            c.systemBarsBehavior = WindowInsetsControllerCompat.BEHAVIOR_SHOW_TRANSIENT_BARS_BY_SWIPE
            c.hide(WindowInsetsCompat.Type.systemBars())
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_SENSOR_LANDSCAPE
        } else {
            c.show(WindowInsetsCompat.Type.systemBars())
            requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_UNSPECIFIED
        }
    }

    // Home button while a video plays -> picture-in-picture (like the YouTube app).
    override fun onUserLeaveHint() {
        super.onUserLeaveHint()
        if (Player.current != null && !Player.hidden && Player.exo.isPlaying) runCatching {
            enterPictureInPictureMode(PictureInPictureParams.Builder().setAspectRatio(Rational(16, 9)).build())
        }
    }

    override fun onPictureInPictureModeChanged(inPip: Boolean, newConfig: Configuration) {
        super.onPictureInPictureModeChanged(inPip, newConfig)
        Ui.pip = inPip
        if (!inPip && !lifecycle.currentState.isAtLeast(androidx.lifecycle.Lifecycle.State.STARTED)) pipClosed()
    }

    override fun onStop() {
        super.onStop()
        if (Ui.pip) pipClosed()
    }

    // Floating window outside the app closed (X or dragged away): stop the video but keep it in the
    // notification; pressing play there continues as audio only.
    private fun pipClosed() {
        if (Player.current == null) return
        Player.exo.pause()
        Player.hidden = true; Player.expanded = false; Player.fullscreen = false
    }
}

@Composable
fun Root(onFullscreen: (Boolean) -> Unit) {
    LaunchedEffect(Ui.accountVersion) {
        if (YT.signedIn && Ui.account == null)
            Ui.account = withContext(Dispatchers.IO) { runCatching { YT.account() }.getOrNull() }
    }
    // Keep the screen on while a video is playing (turns off normally when paused or finished)
    val act = androidx.compose.ui.platform.LocalContext.current as android.app.Activity
    val awake = Player.playing && Player.current != null && !Player.hidden
    LaunchedEffect(awake) {
        if (awake) act.window.addFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else act.window.clearFlags(android.view.WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
    }
    if (Ui.pip) { VideoSurface(Modifier.fillMaxSize().background(androidx.compose.ui.graphics.Color.Black), zoom = false); return }
    val holder = rememberSaveableStateHolder()
    BoxWithConstraints(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.background)) {
        val navInset = WindowInsets.navigationBars.asPaddingValues().calculateBottomPadding()
        val barH = 52.dp
        Column(Modifier.fillMaxSize()) {
            Box(Modifier.weight(1f)) {
                val r = Nav.stack.lastOrNull() ?: Nav.tab
                holder.SaveableStateProvider(r.toString() + (if (r == Nav.tab) "" else Nav.stack.size)) {
                    when (r) {
                        Route.Home -> HomeScreen()
                        Route.Shorts -> ShortsScreen()
                        Route.Subs -> SubsScreen()
                        Route.You -> YouScreen()
                        is Route.Search -> SearchScreen(r)
                        is Route.Channel -> ChannelScreen(r)
                        is Route.ListPage -> ListScreen(r)
                        Route.Downloads -> DownloadsScreen()
                    }
                }
            }
            if (!Player.fullscreen) BottomBar(barH)
        }
        UpdateDialog()
        Ui.saveTarget?.let { SaveSheet(it) { Ui.saveTarget = null } }
        Ui.downloadTarget?.let { DownloadSheet(it) { Ui.downloadTarget = null } }
        val onShorts = Nav.tab == Route.Shorts && Nav.stack.isEmpty()
        if (Player.current != null && !(onShorts && !Player.expanded && !Player.fullscreen))
            PlayerLayer(maxWidth, maxHeight, barH + navInset, onFullscreen)
    }
}

@Composable
private fun BottomBar(h: androidx.compose.ui.unit.Dp) {
    Column(Modifier.fillMaxWidth().background(MaterialTheme.colorScheme.background)) {
        HorizontalDivider(thickness = 0.5.dp, color = MaterialTheme.colorScheme.outlineVariant)
        Row(Modifier.fillMaxWidth().navigationBarsPadding().height(h), verticalAlignment = Alignment.CenterVertically) {
            Tab(Route.Home, Icons.Filled.Home, "Home")
            Tab(Route.Shorts, Ic.Shorts, "Shorts")
            val ctx = androidx.compose.ui.platform.LocalContext.current
            Box(Modifier.weight(1f).fillMaxHeight().clickable(remember { MutableInteractionSource() }, null) {
                runCatching { ctx.startActivity(Intent(Intent.ACTION_VIEW, android.net.Uri.parse("https://www.youtube.com/upload"))) }
            }, contentAlignment = Alignment.Center) { Icon(Ic.Create, "Create", Modifier.size(36.dp)) }
            Tab(Route.Subs, Ic.Subs, "Subscriptions")
            Tab(Route.You, Ic.Library, "You", avatar = Ui.account?.second)
        }
    }
}

@Composable
private fun RowScope.Tab(r: Route, icon: ImageVector, label: String, avatar: String? = null) {
    val sel = Nav.tab == r
    Column(Modifier.weight(1f).fillMaxHeight().clickable(remember { MutableInteractionSource() }, null) {
        Nav.stack.clear(); Player.expanded = false; Nav.tab = r
    }, horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
        if (avatar != null) Avatar(avatar, 24.dp, if (sel) Modifier.background(MaterialTheme.colorScheme.onSurface, androidx.compose.foundation.shape.CircleShape).padding(1.5.dp) else Modifier)
        else Icon(icon, label, Modifier.size(24.dp), tint = if (sel) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
        Text(label, fontSize = 10.sp, fontWeight = if (sel) FontWeight.Medium else FontWeight.Normal,
            color = if (sel) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.onSurfaceVariant)
    }
}
