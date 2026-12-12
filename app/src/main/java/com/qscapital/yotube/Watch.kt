package com.qscapital.yotube

import android.graphics.Bitmap
import android.graphics.Color as AColor
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.VectorConverter
import androidx.compose.animation.core.tween
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.calculateZoom
import androidx.compose.foundation.gestures.detectDragGestures
import androidx.compose.foundation.gestures.detectHorizontalDragGestures
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Settings
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.shadow
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.ImageBitmap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.text.HtmlCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil3.SingletonImageLoader
import coil3.request.ImageRequest
import coil3.request.SuccessResult
import coil3.request.allowHardware
import coil3.toBitmap
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.comments.CommentsInfo
import org.schabi.newpipe.extractor.comments.CommentsInfoItem
import org.schabi.newpipe.extractor.stream.Frameset
import org.schabi.newpipe.extractor.stream.StreamInfoItem
import kotlin.math.abs
import kotlin.math.roundToInt

fun idFromUrl(url: String?): String? =
    url?.let { Regex("(?:v=|/shorts/|youtu\\.be/|/embed/)([\\w-]{11})").find(it)?.groupValues?.get(1) }

fun channelIdFromUrl(url: String?): String? =
    url?.substringAfter("/channel/", "")?.substringBefore("/")?.substringBefore("?")?.takeIf { it.startsWith("UC") }

fun InfoItem.toItem(): Item? {
    val s = this as? StreamInfoItem ?: return null
    val id = idFromUrl(s.url) ?: return null
    val views = if (s.viewCount >= 0) fmtCount(s.viewCount) + " views" else ""
    return Item(if (s.isShortFormContent) Kind.SHORT else Kind.VIDEO, id, s.name, s.uploaderName ?: "",
        channelIdFromUrl(s.uploaderUrl), listOf(views, agoText(s.uploadDate, s.textualUploadDate)).filter { it.isNotEmpty() }.joinToString(" · "),
        s.thumbnails.maxByOrNull { it.height }?.url ?: ytThumb(id), s.uploaderAvatars.firstOrNull()?.url, fmtDuration(s.duration))
}


fun fmtTime(ms: Long): String {
    val s = (ms / 1000).coerceAtLeast(0)
    val h = s / 3600; val m = (s % 3600) / 60; val sec = s % 60
    return if (h > 0) String.format("%d:%02d:%02d", h, m, sec) else String.format("%d:%02d", m, sec)
}

object Win { var corner by mutableIntStateOf(3) } // 0 TL, 1 TR, 2 BL, 3 BR (default)

@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun VideoSurface(modifier: Modifier, zoom: Boolean) {
    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                useController = false
                player = Player.exo
                setBackgroundColor(AColor.BLACK)
                setShutterBackgroundColor(AColor.BLACK)
                setKeepContentOnPlayerReset(true)
            }
        },
        update = { it.resizeMode = if (zoom) AspectRatioFrameLayout.RESIZE_MODE_ZOOM else AspectRatioFrameLayout.RESIZE_MODE_FIT },
        modifier = modifier,
    )
}

/**
 * The video in three states: watch page (expanded), small floating window you can drag to any corner,
 * and full screen. Swipe the video down to shrink it; tap the window to open it again.
 */
@Composable
fun PlayerLayer(W: Dp, H: Dp, bottomGap: Dp, onFullscreen: (Boolean) -> Unit) {
    val item = Player.current ?: return
    if (Player.hidden) return
    val d = LocalDensity.current
    val scope = rememberCoroutineScope()
    val full = Player.fullscreen
    val status = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val Wpx = with(d) { W.toPx() }; val Hpx = with(d) { H.toPx() }
    val fw = with(d) { minOf(200.dp, W * 0.46f).toPx() }; val fh = fw * 9f / 16f
    val m = with(d) { 12.dp.toPx() }
    fun cornerPos(c: Int): Offset {
        val x = if (c % 2 == 1) Wpx - fw - m else m
        val y = if (c >= 2) Hpx - with(d) { bottomGap.toPx() } - fh - m else with(d) { (status + 60.dp).toPx() }
        return Offset(x, y)
    }
    val t = remember { Animatable(if (Player.expanded) 1f else 0f) }
    val pos = remember { Animatable(cornerPos(Win.corner), Offset.VectorConverter) }
    var dragging by remember { mutableStateOf(false) }
    LaunchedEffect(Player.expanded) { if (!dragging) t.animateTo(if (Player.expanded) 1f else 0f, tween(260)) }
    LaunchedEffect(Wpx, Hpx, bottomGap) { pos.snapTo(cornerPos(Win.corner)) }

    val tv = if (full) 1f else t.value
    val ex = Offset(0f, with(d) { status.toPx() }); val ew = Wpx; val eh = Wpx * 9f / 16f
    val x = if (full) 0f else pos.value.x + (ex.x - pos.value.x) * tv
    val y = if (full) 0f else pos.value.y + (ex.y - pos.value.y) * tv
    val w = if (full) Wpx else fw + (ew - fw) * tv
    val h = if (full) Hpx else fh + (eh - fh) * tv
    val floating = !full && tv < 0.5f

    Box(Modifier.fillMaxSize()) {
        // watch page behind the video
        if (!full && tv > 0.4f) {
            Box(Modifier.fillMaxSize().graphicsLayer { alpha = tv; translationY = (1 - tv) * 300f }
                .background(MaterialTheme.colorScheme.background)
                .clickable(remember { MutableInteractionSource() }, null) {}) {
                Box(Modifier.fillMaxWidth().height(status).background(Color.Black))
                Column(Modifier.fillMaxSize().padding(top = status + W * 9f / 16f)) { WatchDetails(item) }
            }
        }
        val shape = RoundedCornerShape(if (floating) 12.dp else 0.dp)
        Box(Modifier.offset { IntOffset(x.roundToInt(), y.roundToInt()) }
            .size(with(d) { w.toDp() }, with(d) { h.toDp() })
            .then(if (floating) Modifier.shadow(10.dp, shape) else Modifier)
            .clip(shape).background(Color.Black)) {
            VideoSurface(Modifier.fillMaxSize(), zoom = full && Player.zoom)
            if (floating) {
                FloatingOverlay(onDrag = { delta -> scope.launch { pos.snapTo(pos.value + delta) } },
                    onDragEnd = {
                        val p = pos.value
                        if (p.x < -fw * 0.45f || p.x > Wpx - fw * 0.55f) {
                            Player.hideWindow() // swiped off the side: video gone, audio keeps playing
                            scope.launch { pos.snapTo(cornerPos(Win.corner)) }
                        } else {
                            val c = (if (p.x + fw / 2 > Wpx / 2) 1 else 0) + (if (p.y + fh / 2 > Hpx / 2) 2 else 0)
                            Win.corner = c
                            scope.launch { pos.animateTo(cornerPos(c), tween(220)) }
                        }
                    })
            } else {
                Controls(item, full, onFullscreen,
                    onSwipe = { dy -> dragging = true; scope.launch { t.snapTo((1f - dy / (Hpx * 0.45f)).coerceIn(0f, 1f)) } },
                    onSwipeEnd = {
                        dragging = false
                        if (t.value < 0.8f) Player.expanded = false
                        scope.launch { t.animateTo(if (Player.expanded) 1f else 0f, tween(220)) }
                    })
            }
        }
    }
}

@Composable
private fun FloatingOverlay(onDrag: (Offset) -> Unit, onDragEnd: () -> Unit) {
    Box(Modifier.fillMaxSize()
        .pointerInput(Unit) { detectDragGestures(onDragEnd = onDragEnd, onDragCancel = onDragEnd) { c, delta -> c.consume(); onDrag(delta) } }
        .pointerInput(Unit) { detectTapGestures { Player.expanded = true } }) {
        IconButton(onClick = { Player.hideWindow() }, modifier = Modifier.align(Alignment.TopEnd).size(32.dp)) {
            Icon(Icons.Filled.Close, "Close video", tint = Color.White, modifier = Modifier.size(18.dp).background(Color(0x66000000), CircleShape).padding(2.dp))
        }
        IconButton(onClick = { if (Player.exo.isPlaying) Player.exo.pause() else Player.exo.play() },
            modifier = Modifier.align(Alignment.Center).size(40.dp)) {
            Icon(if (Player.playing) Ic.Pause else Icons.Filled.PlayArrow, "Play/Pause", tint = Color.White,
                modifier = Modifier.size(28.dp).background(Color(0x55000000), CircleShape).padding(3.dp))
        }
        if (Player.buffering) CircularProgressIndicator(Modifier.align(Alignment.Center).size(30.dp), color = Color.White, strokeWidth = 2.dp)
    }
}

// ---------------- player controls (YouTube-style) ----------------

@Composable
private fun Controls(item: Item, full: Boolean, onFullscreen: (Boolean) -> Unit, onSwipe: (Float) -> Unit, onSwipeEnd: () -> Unit) {
    var visible by remember { mutableStateOf(true) }
    var poke by remember { mutableIntStateOf(0) }
    var posMs by remember { mutableLongStateOf(0L) }
    var durMs by remember { mutableLongStateOf(0L) }
    var bufMs by remember { mutableLongStateOf(0L) }
    var scrub by remember { mutableStateOf<Long?>(null) }
    var ripple by remember { mutableStateOf<Pair<Boolean, Int>?>(null) } // forward?, seconds
    var rippleKey by remember { mutableIntStateOf(0) }
    var hold2x by remember { mutableStateOf(false) }
    var holdEnded by remember { mutableLongStateOf(0L) }
    var settings by remember { mutableStateOf(false) }
    val scope = rememberCoroutineScope()

    LaunchedEffect(Unit) {
        while (true) {
            posMs = Player.exo.currentPosition; durMs = Player.exo.duration.coerceAtLeast(0); bufMs = Player.exo.bufferedPosition
            delay(250)
        }
    }
    LaunchedEffect(visible, Player.playing, poke, scrub) { if (visible && Player.playing && scrub == null) { delay(3000); visible = false } }
    LaunchedEffect(rippleKey) { if (ripple != null) { delay(700); ripple = null } }

    val info = Player.info
    val chapters = remember(info) { info?.streamSegments?.map { it.startTimeSeconds * 1000L }?.filter { it > 0 } ?: emptyList() }
    val shownPos = scrub ?: posMs
    val chapterTitle = info?.streamSegments?.lastOrNull { it.startTimeSeconds * 1000L <= shownPos }?.title

    fun seekBy(sec: Int) {
        val fwd = sec > 0
        Player.exo.seekTo((Player.exo.currentPosition + sec * 1000L).coerceIn(0, maxOf(0L, Player.exo.duration)))
        val prev = ripple
        ripple = fwd to (if (prev != null && prev.first == fwd) prev.second + 10 else 10)
        rippleKey++
    }

    Box(Modifier.fillMaxSize()
        // pinch to zoom (full screen)
        .pointerInput(full) {
            if (!full) return@pointerInput
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                var acc = 1f
                do {
                    val e = awaitPointerEvent()
                    if (e.changes.size >= 2) { acc *= e.calculateZoom(); e.changes.forEach { it.consume() } }
                } while (e.changes.any { it.pressed })
                if (acc > 1.12f) Player.zoom = true else if (acc < 0.89f) Player.zoom = false
            }
        }
        // swipe down: shrink to floating window (or exit full screen); swipe up: full screen
        .pointerInput(full) {
            var acc = 0f
            detectVerticalDragGestures(
                onDragStart = { acc = 0f },
                onDragEnd = {
                    if (full) { if (acc > 120f) onFullscreen(false) }
                    else if (acc < -120f) { onSwipe(0f); onSwipeEnd(); onFullscreen(true) }
                    else onSwipeEnd()
                },
                onDragCancel = { if (!full) onSwipeEnd() },
            ) { c, dy -> c.consume(); acc += dy; if (!full && acc > 0) onSwipe(acc) }
        }
        // hold for 2x speed
        .pointerInput(Unit) {
            awaitEachGesture {
                awaitFirstDown(requireUnconsumed = false)
                var timedOut = true
                withTimeoutOrNull(450) { waitForUpOrCancellation(); timedOut = false }
                if (timedOut && currentEvent.changes.none { it.isConsumed } && currentEvent.changes.size == 1) {
                    hold2x = true; Player.exo.setPlaybackSpeed(2f)
                    waitForUpOrCancellation()
                    Player.exo.setPlaybackSpeed(Player.speed); hold2x = false; holdEnded = System.currentTimeMillis()
                }
            }
        }
        // tap: show/hide controls; double-tap left/right: -10s / +10s
        .pointerInput(Unit) {
            detectTapGestures(
                onTap = { if (System.currentTimeMillis() - holdEnded > 300) { visible = !visible; poke++ } },
                onDoubleTap = { o -> seekBy(if (o.x > size.width / 2f) 10 else -10) },
            )
        }) {

        if (visible || scrub != null) {
            Box(Modifier.fillMaxSize().background(Color(0x66000000)))
            // top row
            Row(Modifier.fillMaxWidth().align(Alignment.TopStart).padding(horizontal = if (full) 24.dp else 4.dp, vertical = if (full) 12.dp else 2.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { if (full) onFullscreen(false) else Player.expanded = false }) { Icon(Ic.ChevronDown, "Minimize", tint = Color.White) }
                if (full) Text(info?.name ?: item.title, color = Color.White, fontSize = 16.sp, fontWeight = FontWeight.Medium,
                    maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                else Spacer(Modifier.weight(1f))
                val caps = Player.captionOptions()
                if (caps.isNotEmpty()) IconButton(onClick = {
                    poke++
                    Player.selectCaptions(if (Player.captions != null) null else (caps.firstOrNull { it.first.startsWith("en") } ?: caps.first()).first)
                }) { Icon(Ic.CC, "Captions", tint = if (Player.captions != null) Color.White else Color(0xB3FFFFFF)) }
                IconButton(onClick = { settings = true; poke++ }) { Icon(Icons.Filled.Settings, "Settings", tint = Color.White) }
            }
            // center
            Row(Modifier.align(Alignment.Center), horizontalArrangement = Arrangement.spacedBy(if (full) 72.dp else 40.dp),
                verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = { seekBy(-10); poke++ }) { Icon(Ic.Replay, "Back 10 seconds", tint = Color.White, modifier = Modifier.size(30.dp)) }
                Box(Modifier.size(60.dp).clip(CircleShape).background(Color(0x55000000))
                    .clickable { if (Player.exo.isPlaying) Player.exo.pause() else { if (Player.exo.playbackState == androidx.media3.common.Player.STATE_ENDED) Player.exo.seekTo(0); Player.exo.play() }; poke++ },
                    contentAlignment = Alignment.Center) {
                    if (Player.buffering || Player.loading) CircularProgressIndicator(Modifier.size(36.dp), color = Color.White, strokeWidth = 3.dp)
                    else Icon(if (Player.playing) Ic.Pause else Icons.Filled.PlayArrow, "Play/Pause", tint = Color.White, modifier = Modifier.size(36.dp))
                }
                IconButton(onClick = { seekBy(10); poke++ }) { Icon(Ic.Forward, "Forward 10 seconds", tint = Color.White, modifier = Modifier.size(30.dp)) }
            }
            // bottom: time + fullscreen + seek bar
            Column(Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(horizontal = if (full) 24.dp else 0.dp, vertical = if (full) 16.dp else 0.dp)) {
                Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text(fmtTime(shownPos) + " / " + fmtTime(durMs) + (chapterTitle?.let { " · $it" } ?: ""),
                        color = Color.White, fontSize = 12.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                    IconButton(onClick = { onFullscreen(!full) }) {
                        Icon(if (full) Ic.FullscreenExit else Ic.Fullscreen, "Full screen", tint = Color.White,
                            modifier = Modifier.size(34.dp).background(Color(0x55000000), CircleShape).padding(6.dp))
                    }
                }
                SeekBar(shownPos, durMs, bufMs, chapters, true, onScrub = { scrub = it; poke++ }, onSeek = { Player.exo.seekTo(it); scrub = null })
            }
            scrub?.let { s -> PreviewThumb(s, chapterTitle, Modifier.align(Alignment.Center)) }
        } else if (!full) {
            SeekBar(posMs, durMs, bufMs, chapters, false, Modifier.align(Alignment.BottomStart), onScrub = {}, onSeek = {})
        }

        ripple?.let { (fwd, secs) ->
            Column(Modifier.align(if (fwd) Alignment.CenterEnd else Alignment.CenterStart).padding(horizontal = 40.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Icon(if (fwd) Ic.Forward else Ic.Replay, null, tint = Color.White, modifier = Modifier.size(32.dp))
                Text("${if (fwd) "+" else "-"}$secs seconds", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium)
            }
        }
        if (hold2x) Row(Modifier.align(Alignment.TopCenter).padding(top = 12.dp).clip(RoundedCornerShape(16.dp))
            .background(Color(0x99000000)).padding(horizontal = 12.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("2x", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
            Icon(Ic.Forward, null, tint = Color.White, modifier = Modifier.size(16.dp).padding(start = 4.dp))
        }
        Player.error?.let { e ->
            Column(Modifier.align(Alignment.Center).background(Color(0xCC000000), RoundedCornerShape(12.dp)).padding(16.dp),
                horizontalAlignment = Alignment.CenterHorizontally) {
                Text("Couldn't play this video", color = Color.White, fontWeight = FontWeight.Medium)
                Text(e, color = Color(0xFFBBBBBB), fontSize = 12.sp, maxLines = 2)
                TextButton(onClick = { Player.retry() }) { Text("Retry", color = Color.White) }
            }
        }
    }
    if (settings) SettingsSheet { settings = false }
}

@Composable
private fun SeekBar(pos: Long, dur: Long, buf: Long, chapters: List<Long>, interactive: Boolean, modifier: Modifier = Modifier,
                    onScrub: (Long?) -> Unit, onSeek: (Long) -> Unit) {
    var widthPx by remember { mutableFloatStateOf(1f) }
    var dragX by remember { mutableStateOf<Float?>(null) }
    val accent = Accent
    fun at(x: Float) = if (dur <= 0) 0L else ((x / widthPx).coerceIn(0f, 1f) * dur).toLong()
    Canvas(modifier.fillMaxWidth().height(if (interactive) 28.dp else 3.dp)
        .then(if (interactive) Modifier
            .pointerInput(dur) { detectTapGestures { o -> onSeek(at(o.x)) } }
            .pointerInput(dur) {
                detectHorizontalDragGestures(
                    onDragStart = { o -> dragX = o.x; onScrub(at(o.x)) },
                    onDragEnd = { dragX?.let { onSeek(at(it)) }; dragX = null; onScrub(null) },
                    onDragCancel = { dragX = null; onScrub(null) },
                ) { c, dx -> c.consume(); dragX = (dragX ?: 0f) + dx; onScrub(at(dragX!!)) }
            } else Modifier)) {
        widthPx = size.width
        val th = if (dragX != null) 5.dp.toPx() else 3.dp.toPx()
        val cy = if (interactive) size.height - 10.dp.toPx() else size.height - th / 2
        val gap = 2.dp.toPx()
        fun frac(v: Long) = if (dur <= 0) 0f else (v.toFloat() / dur).coerceIn(0f, 1f)
        val cuts = listOf(0f) + chapters.map { frac(it) }.filter { it in 0.001f..0.999f } + listOf(1f)
        for (i in 0 until cuts.size - 1) {
            val a = cuts[i] * size.width + if (i > 0) gap / 2 else 0f
            val b = cuts[i + 1] * size.width - if (i < cuts.size - 2) gap / 2 else 0f
            if (b <= a) continue
            fun seg(end: Float, color: Color) {
                val e = minOf(b, end); if (e > a) drawRect(color, Offset(a, cy - th / 2), Size(e - a, th))
            }
            seg(b, Color(0x4DFFFFFF)); seg(frac(buf) * size.width, Color(0x80FFFFFF)); seg(frac(pos) * size.width, accent)
        }
        if (interactive) drawCircle(accent, radius = if (dragX != null) 8.dp.toPx() else 6.dp.toPx(), center = Offset(frac(pos) * size.width, cy))
    }
}

@Composable
private fun PreviewThumb(ms: Long, chapter: String?, modifier: Modifier) {
    val ctx = LocalContext.current
    val fs: Frameset? = remember(Player.info) { Player.info?.previewFrames?.filter { it.frameWidth <= 260 }?.maxByOrNull { it.frameWidth } ?: Player.info?.previewFrames?.firstOrNull() }
    var bmp by remember { mutableStateOf<ImageBitmap?>(null) }
    val pages = remember(fs) { mutableMapOf<String, Bitmap>() }
    LaunchedEffect(ms / 1000, fs) {
        val f = fs ?: return@LaunchedEffect
        val per = f.framesPerPageX * f.framesPerPageY
        if (per <= 0 || f.durationPerFrame <= 0) return@LaunchedEffect
        val abs = minOf((ms / f.durationPerFrame).toInt(), maxOf(0, f.totalCount - 1))
        val page = abs / per; val rel = abs % per
        val url = f.urls.getOrNull(page) ?: return@LaunchedEffect
        val src = pages[url] ?: withContext(Dispatchers.IO) {
            val r = SingletonImageLoader.get(ctx).execute(ImageRequest.Builder(ctx).data(url).allowHardware(false).build())
            (r as? SuccessResult)?.image?.toBitmap()
        }?.also { pages[url] = it } ?: return@LaunchedEffect
        val l = (rel % f.framesPerPageX) * f.frameWidth; val tp = (rel / f.framesPerPageX) * f.frameHeight
        if (l + f.frameWidth <= src.width && tp + f.frameHeight <= src.height)
            bmp = Bitmap.createBitmap(src, l, tp, f.frameWidth, f.frameHeight).asImageBitmap()
    }
    Column(modifier, horizontalAlignment = Alignment.CenterHorizontally) {
        bmp?.let { Image(it, null, Modifier.size(160.dp, 90.dp).clip(RoundedCornerShape(8.dp)).background(Color.Black)) }
        chapter?.let { Text(it, color = Color.White, fontSize = 12.sp, maxLines = 1, modifier = Modifier.padding(top = 4.dp)) }
        Text(fmtTime(ms), color = Color.White, fontSize = 14.sp, fontWeight = FontWeight.Bold)
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun SettingsSheet(onDismiss: () -> Unit) {
    var page by remember { mutableStateOf("main") }
    ModalBottomSheet(onDismissRequest = onDismiss) {
        Column(Modifier.fillMaxWidth().padding(bottom = 24.dp)) {
            when (page) {
                "main" -> {
                    SetRow(Ic.Tune, "Quality", "${Player.quality}p") { page = "q" }
                    SetRow(Ic.Speed, "Playback speed", if (Player.speed == 1f) "Normal" else "${Player.speed}x") { page = "s" }
                    SetRow(Ic.CC, "Captions", Player.captionOptions().firstOrNull { it.first == Player.captions }?.second ?: "Off") { page = "c" }
                    SetRow(Ic.Loop, "Loop video", if (Player.loop) "On" else "Off") { Player.toggleLoop() }
                    SetRow(Ic.Sleep, "Sleep timer", when { Player.sleepAtEnd -> "End of video"; Player.sleepEndsAt != null -> "On"; else -> "Off" }) { page = "z" }
                    SetRow(Ic.Autoplay, "Autoplay next video", if (Player.autoplay) "On" else "Off") { Player.toggleAutoplay() }
                }
                "q" -> Player.qualities().ifEmpty { listOf(Player.quality) }.forEach { q -> Pick("${q}p", q == Player.quality) { Player.changeQuality(q); onDismiss() } }
                "s" -> listOf(0.25f, 0.5f, 0.75f, 1f, 1.25f, 1.5f, 1.75f, 2f).forEach { v ->
                    Pick(if (v == 1f) "Normal" else "${v}x", v == Player.speed) { Player.changeSpeed(v); onDismiss() } }
                "c" -> {
                    Pick("Off", Player.captions == null) { Player.selectCaptions(null); onDismiss() }
                    Player.captionOptions().forEach { (tag, name) -> Pick(name, tag == Player.captions) { Player.selectCaptions(tag); onDismiss() } }
                }
                "z" -> listOf(0 to "Off", 15 to "15 minutes", 30 to "30 minutes", 45 to "45 minutes", 60 to "1 hour", -1 to "End of video").forEach { (mins, l) ->
                    Pick(l, false) { Player.sleep(mins); onDismiss() } }
            }
        }
    }
}

@Composable
private fun SetRow(icon: ImageVector, label: String, value: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(22.dp))
        Text(label, fontSize = 15.sp, modifier = Modifier.weight(1f).padding(start = 18.dp))
        Text("$value  ›", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun Pick(label: String, selected: Boolean, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 20.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.size(22.dp)) { if (selected) Icon(Icons.Filled.Check, null, Modifier.size(22.dp)) }
        Text(label, fontSize = 15.sp, modifier = Modifier.padding(start = 18.dp))
    }
}

// ---------------- watch page under the video ----------------

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WatchDetails(item: Item) {
    val ctx = LocalContext.current
    val i = Player.info
    var descOpen by remember(item.id) { mutableStateOf(false) }
    var comments by remember(item.id) { mutableStateOf(false) }
    var liked by remember(item.id) { mutableStateOf(false) }
    var disliked by remember(item.id) { mutableStateOf(false) }
    var topComment by remember(item.id) { mutableStateOf<Comment?>(null) }
    var commentCount by remember(item.id) { mutableStateOf<String?>(null) }
    LaunchedEffect(item.id) {
        val p = withContext(Dispatchers.IO) { runCatching { Comments.first(item.id) }.getOrNull() }
        topComment = p?.items?.firstOrNull(); commentCount = p?.count
    }
    val related = remember(i) { i?.relatedItems?.mapNotNull { it.toItem() } ?: emptyList() }
    val channelId = channelIdFromUrl(i?.uploaderUrl) ?: item.channelId

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            if (Player.loading) LinearProgressIndicator(Modifier.fillMaxWidth().height(2.dp), color = Accent)
            Column(Modifier.fillMaxWidth().clickable { descOpen = !descOpen }.padding(horizontal = 12.dp, vertical = 12.dp)) {
                Text(i?.name ?: item.title, fontSize = 18.sp, lineHeight = 24.sp, fontWeight = FontWeight.Bold,
                    maxLines = if (descOpen) 8 else 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(6.dp))
                val views = i?.viewCount?.takeIf { it >= 0 }?.let { fmtCount(it) + " views" } ?: ""
                val tag = i?.tags?.firstOrNull()?.let { "#" + it.replace(" ", "") } ?: ""
                Text(listOf(views, agoText(i?.uploadDate, i?.textualUploadDate), tag).filter { it.isNotEmpty() }.joinToString(" · ") + "  ...more",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 1, overflow = TextOverflow.Ellipsis)
                if (descOpen && i != null) {
                    Spacer(Modifier.height(10.dp))
                    Text(HtmlCompat.fromHtml(i.description?.content ?: "", HtmlCompat.FROM_HTML_MODE_COMPACT).toString(),
                        fontSize = 13.sp, lineHeight = 18.sp, modifier = Modifier.clip(RoundedCornerShape(12.dp))
                            .background(MaterialTheme.colorScheme.surfaceVariant).padding(12.dp).fillMaxWidth())
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Avatar(i?.uploaderAvatars?.firstOrNull()?.url ?: item.avatar, 36.dp,
                    Modifier.clickable(enabled = channelId != null) { channelId?.let { Player.expanded = false; Nav.push(Route.Channel(it)) } })
                Text(i?.uploaderName ?: item.channel, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1,
                    overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 10.dp).weight(1f, fill = false))
                i?.uploaderSubscriberCount?.takeIf { it >= 0 }?.let {
                    Text(fmtCount(it), fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(start = 8.dp))
                }
                Spacer(Modifier.weight(1f).widthIn(min = 8.dp))
                SubscribeButton(channelId)
            }
            LazyRow(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 10.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Row(Modifier.height(36.dp).clip(RoundedCornerShape(18.dp)).background(MaterialTheme.colorScheme.surfaceVariant),
                        verticalAlignment = Alignment.CenterVertically) {
                        Row(Modifier.fillMaxHeight().clickable {
                            val on = !liked
                            if (YT.signedIn) { liked = on; if (on) disliked = false }
                            ioAction(ctx, if (on) "Liked" else "Like removed") { YT.like(item.id, if (on) "like" else "removelike") }
                        }.padding(start = 14.dp, end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                            Icon(Icons.Filled.ThumbUp, "Like", Modifier.size(20.dp), tint = if (liked) Accent else MaterialTheme.colorScheme.onSurface)
                            Spacer(Modifier.width(6.dp))
                            Text(i?.likeCount?.takeIf { it >= 0 }?.let { fmtCount(it + if (liked) 1 else 0) } ?: "Like", fontSize = 14.sp, fontWeight = FontWeight.Medium)
                        }
                        Box(Modifier.width(1.dp).height(22.dp).background(MaterialTheme.colorScheme.outlineVariant))
                        Box(Modifier.fillMaxHeight().clickable {
                            val on = !disliked
                            if (YT.signedIn) { disliked = on; if (on) liked = false }
                            ioAction(ctx, if (on) "Disliked" else "Dislike removed") { YT.like(item.id, if (on) "dislike" else "removelike") }
                        }.padding(start = 12.dp, end = 14.dp), contentAlignment = Alignment.Center) {
                            Icon(Ic.ThumbDown, "Dislike", Modifier.size(20.dp), tint = if (disliked) Accent else MaterialTheme.colorScheme.onSurface)
                        }
                    }
                }
                item { Pill(Icons.Filled.Share, "Share") { share(ctx, item.id) } }
                item { Pill(Ic.Download, "Download") { Ui.downloadTarget = item } }
                item { Pill(Ic.Playlist, "Save") { if (YT.signedIn) Ui.saveTarget = item.id else toast(ctx, "Sign in first (You tab)") } }
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 4.dp).clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant).clickable { comments = true }.padding(12.dp)) {
                Row {
                    Text("Comments", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                    commentCount?.let { Text("  $it", fontSize = 13.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
                }
                val c = topComment
                if (c != null) Row(Modifier.padding(top = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(c.avatar, 24.dp)
                    Text(c.text,
                        fontSize = 13.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(start = 8.dp))
                } else Text("Tap to read comments", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(12.dp))
        }
        items(related, key = { "r" + it.kind.name + it.id }) { VideoCard(it) }
    }

    if (comments) ModalBottomSheet(onDismissRequest = { comments = false }) { CommentsPanel(item.id) }
}

@Composable
private fun Pill(icon: ImageVector, label: String, active: Boolean = false, onClick: () -> Unit) {
    Row(Modifier.height(36.dp).clip(RoundedCornerShape(18.dp))
        .background(if (active) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.surfaceVariant)
        .clickable(onClick = onClick).padding(horizontal = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        val c = if (active) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSurface
        Icon(icon, null, Modifier.size(18.dp), tint = c)
        if (label.isNotEmpty()) { Spacer(Modifier.width(6.dp)); Text(label, fontSize = 13.sp, fontWeight = FontWeight.Medium, color = c) }
    }
}


@Composable
fun CommentsList(url: String) {
    var list by remember(url) { mutableStateOf<List<CommentsInfoItem>?>(null) }
    LaunchedEffect(url) {
        list = withContext(Dispatchers.IO) {
            runCatching { CommentsInfo.getInfo(url).relatedItems.filterIsInstance<CommentsInfoItem>() }.getOrDefault(emptyList())
        }
    }
    Column(Modifier.fillMaxHeight(0.85f)) {
        Text("Comments", fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.padding(horizontal = 16.dp, vertical = 8.dp))
        val l = list
        if (l == null) Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        else LazyColumn {
            items(l) { c ->
                Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 10.dp)) {
                    Avatar(c.uploaderAvatars.firstOrNull()?.url, 28.dp)
                    Column(Modifier.padding(start = 12.dp)) {
                        Text("${c.uploaderName} · ${c.textualUploadDate ?: ""}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        Text(HtmlCompat.fromHtml(c.commentText?.content ?: "", HtmlCompat.FROM_HTML_MODE_COMPACT).toString(), fontSize = 14.sp)
                        if (c.likeCount > 0) Text("${fmtCount(c.likeCount.toLong())} likes", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
        }
    }
}
