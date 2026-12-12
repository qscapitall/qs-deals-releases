package com.qscapital.yotube

import android.view.LayoutInflater
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Favorite
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.media3.common.Player as MPlayer
import androidx.media3.common.util.UnstableApi
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.ui.input.pointer.pointerInput
import org.schabi.newpipe.extractor.stream.StreamInfo

private fun shortsPage(cont: String?): Page {
    if (cont != null) { val p = YT.search("#shorts", cont, "short"); return Page(p.items.filter { it.kind == Kind.SHORT }, p.cont) }
    // Load both sources at the same time so the tab opens fast
    return runBlocking(Dispatchers.IO) {
        val home = async { runCatching { YT.browse("FEwhat_to_watch").items.filter { it.kind == Kind.SHORT } }.getOrDefault(emptyList()) }
        val s = async { YT.search("#shorts", null, "short") }
        val sr = s.await()
        Page(home.await() + sr.items.filter { it.kind == Kind.SHORT }, sr.cont)
    }
}

/** One Short's player: loads ahead while you watch the one before it. */
private class ShortSlot(val exo: ExoPlayer) {
    var id: String? = null
    var info by mutableStateOf<StreamInfo?>(null)
    var ready by mutableStateOf(false)   // first frame is on screen
    var job: kotlinx.coroutines.Job? = null
    init {
        exo.addListener(object : MPlayer.Listener {
            override fun onRenderedFirstFrame() { ready = true }
        })
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun ShortsScreen() {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    val st = Feeds.get("shorts${Ui.accountVersion}") { shortsPage(it) }
    LaunchedEffect(st) { if (!st.started) st.load() }
    LaunchedEffect(Unit) { Player.exo.pause(); Player.expanded = false }

    val start = Ui.shortsStart
    val items = remember(st.items.size, start) {
        if (start == null) st.items.toList() else listOf(start) + st.items.filter { it.id != start.id }
    }
    // 3 players: previous, current, next -> swiping is instant
    val slots = remember { List(3) { ShortSlot(Player.newExo(ctx).apply { repeatMode = MPlayer.REPEAT_MODE_ONE }) } }
    var current by remember { mutableIntStateOf(0) }
    DisposableEffect(Unit) { onDispose { slots.forEach { it.job?.cancel(); it.exo.release() }; Ui.shortsStart = null } }
    // Shorts never play in the background: pause when you leave the app or turn the screen off
    val owner = androidx.compose.ui.platform.LocalLifecycleOwner.current
    DisposableEffect(owner) {
        val obs = androidx.lifecycle.LifecycleEventObserver { _, e ->
            when (e) {
                androidx.lifecycle.Lifecycle.Event.ON_STOP -> slots.forEach { it.exo.pause() }
                androidx.lifecycle.Lifecycle.Event.ON_START -> slots[current % 3].exo.play()
                else -> {}
            }
        }
        owner.lifecycle.addObserver(obs); onDispose { owner.lifecycle.removeObserver(obs) }
    }
    var comments by remember { mutableStateOf<String?>(null) }
    val liked = remember { mutableStateMapOf<String, Boolean>() }

    fun load(pg: Int) {
        val it = items.getOrNull(pg) ?: return
        val slot = slots[pg % 3]
        if (slot.id == it.id && (slot.info != null || slot.job?.isActive == true)) return
        slot.job?.cancel()
        slot.id = it.id; slot.info = null; slot.ready = false
        slot.exo.stop(); slot.exo.clearMediaItems()
        // not tied to the swipe: keeps loading even if you swipe again meanwhile
        slot.job = scope.launch {
            val res = withContext(Dispatchers.IO) { runCatching { val i = Player.fetch(it.id); i to Player.source(i, it, 480) }.getOrNull() }
            if (slot.id != it.id) return@launch
            if (res == null) { slot.id = null; return@launch }
            slot.info = res.first; slot.exo.setMediaSource(res.second); slot.exo.prepare()
            if (pg == current) slot.exo.play()
        }
    }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (items.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (st.error != null) Text(st.error ?: "", color = Color.White) else CircularProgressIndicator(color = Color.White)
            }
        } else {
            val pager = rememberPagerState { items.size }
            LaunchedEffect(pager.currentPage, items.size) {
                current = pager.currentPage
                if (pager.currentPage >= items.size - 4) st.load()
                load(pager.currentPage); load(pager.currentPage + 1); load(pager.currentPage + 2)
                slots.forEachIndexed { idx, sl ->
                    if (idx == pager.currentPage % 3) { if (sl.info != null) { sl.exo.seekTo(0); sl.exo.play() } } else sl.exo.pause()
                }
            }
            VerticalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1, key = { items[it].id }) { page ->
                val s = items[page]
                val slot = slots[page % 3]
                val active = pager.currentPage == page
                var heart by remember { mutableStateOf<androidx.compose.ui.geometry.Offset?>(null) }
                var heartKey by remember { mutableIntStateOf(0) }
                var hold2x by remember { mutableStateOf(false) }
                var holdEnded by remember { mutableLongStateOf(0L) }
                LaunchedEffect(heartKey) { if (heart != null) { kotlinx.coroutines.delay(800); heart = null } }
                Box(Modifier.fillMaxSize()
                    // press and hold: 2x speed
                    .pointerInput(slot) {
                        awaitEachGesture {
                            awaitFirstDown(requireUnconsumed = false)
                            var timedOut = true
                            withTimeoutOrNull(450) { waitForUpOrCancellation(); timedOut = false }
                            if (timedOut && currentEvent.changes.none { it.isConsumed }) {
                                hold2x = true; slot.exo.setPlaybackSpeed(2f)
                                waitForUpOrCancellation()
                                slot.exo.setPlaybackSpeed(1f); hold2x = false; holdEnded = System.currentTimeMillis()
                            }
                        }
                    }
                    // tap: pause/play, double-tap: like (with heart)
                    .pointerInput(slot, s.id) {
                        detectTapGestures(
                            onTap = { if (System.currentTimeMillis() - holdEnded > 300) { if (slot.exo.isPlaying) slot.exo.pause() else slot.exo.play() } },
                            onDoubleTap = { o ->
                                heart = o; heartKey++
                                if (liked[s.id] != true) { liked[s.id] = true; ioAction(ctx, "Liked") { YT.like(s.id, "like") } }
                            })
                    }) {
                    AsyncImage(s.thumb, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    AndroidView(factory = { c ->
                        (LayoutInflater.from(c).inflate(R.layout.texture_player, null) as PlayerView).apply { setBackgroundColor(0) }
                    }, update = { v -> slot.info; v.player = if (slot.id == s.id) slot.exo else null }, modifier = Modifier.fillMaxSize())
                    val ci = if (slot.id == s.id) slot.info else null
                    Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()
                        .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0x99000000))))
                        .padding(start = 12.dp, end = 68.dp, bottom = 16.dp, top = 36.dp)) {
                        val chName = ci?.uploaderName ?: s.channel
                        Row(verticalAlignment = Alignment.CenterVertically) {
                            Avatar(ci?.uploaderAvatars?.firstOrNull()?.url, 30.dp)
                            if (chName.isNotEmpty()) Text("@" + chName.replace(" ", ""), color = Color.White, fontWeight = FontWeight.Bold,
                                fontSize = 13.sp, maxLines = 1, modifier = Modifier.padding(horizontal = 8.dp).weight(1f, fill = false))
                            SubscribeButton(channelIdFromUrl(ci?.uploaderUrl), compact = true)
                        }
                        Spacer(Modifier.height(8.dp))
                        Text(ci?.name ?: s.title, color = Color.White, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    }
                    Column(Modifier.align(Alignment.BottomEnd).padding(end = 6.dp, bottom = 20.dp),
                        horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(12.dp)) {
                        val isLiked = liked[s.id] == true
                        ShortAction(Icons.Filled.ThumbUp, ci?.likeCount?.takeIf { it >= 0 }?.let { fmtCount(it + if (isLiked) 1 else 0) } ?: "Like",
                            tint = if (isLiked) Accent else Color.White) {
                            val on = !isLiked; liked[s.id] = on
                            ioAction(ctx, if (on) "Liked" else "Like removed") { YT.like(s.id, if (on) "like" else "removelike") }
                        }
                        ShortAction(Ic.ThumbDown, "Dislike") { ioAction(ctx, "Disliked") { YT.like(s.id, "dislike") } }
                        ShortAction(Ic.Comment, "Comments") { comments = s.id }
                        ShortAction(Icons.Filled.Share, "Share") { share(ctx, s.id) }
                    }
                    if (active && !slot.ready) CircularProgressIndicator(Modifier.align(Alignment.Center).size(32.dp), color = Color.White, strokeWidth = 2.dp)
                    heart?.let { o ->
                        val d = androidx.compose.ui.platform.LocalDensity.current
                        Icon(Icons.Filled.Favorite, null, tint = Accent, modifier = Modifier
                            .offset { androidx.compose.ui.unit.IntOffset((o.x - with(d) { 45.dp.toPx() }).toInt(), (o.y - with(d) { 45.dp.toPx() }).toInt()) }
                            .size(90.dp))
                    }
                    if (hold2x) Row(Modifier.align(Alignment.TopCenter).padding(top = 90.dp)
                        .background(Color(0x99000000), androidx.compose.foundation.shape.RoundedCornerShape(16.dp))
                        .padding(horizontal = 12.dp, vertical = 5.dp), verticalAlignment = Alignment.CenterVertically) {
                        Text("2x", color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Bold)
                        Icon(Ic.Forward, null, tint = Color.White, modifier = Modifier.size(16.dp).padding(start = 4.dp))
                    }
                }
            }
        }
        Row(Modifier.statusBarsPadding().padding(start = 14.dp, end = 4.dp).height(44.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Shorts", color = Color.White, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            IconButton(onClick = { Nav.push(Route.Search(null)) }) { Icon(Icons.Filled.Search, "Search", tint = Color.White) }
        }
    }
    comments?.let { id -> ModalBottomSheet(onDismissRequest = { comments = null }) { CommentsPanel(id) } }
}

@Composable
private fun ShortAction(icon: ImageVector, label: String, tint: Color = Color.White, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable(onClick = onClick)) {
        Box(Modifier.size(40.dp).background(Color(0x33000000), CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, label, tint = tint, modifier = Modifier.size(22.dp))
        }
        Text(label, color = Color.White, fontSize = 11.sp)
    }
}
