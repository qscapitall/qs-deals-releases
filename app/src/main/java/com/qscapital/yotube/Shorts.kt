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
private class ShortSlot(val exo: ExoPlayer) { var id: String? = null; var info by mutableStateOf<StreamInfo?>(null) }

@OptIn(ExperimentalMaterial3Api::class)
@androidx.annotation.OptIn(UnstableApi::class)
@Composable
fun ShortsScreen() {
    val ctx = LocalContext.current
    val st = Feeds.get("shorts${Ui.accountVersion}") { shortsPage(it) }
    LaunchedEffect(st) { if (!st.started) st.load() }
    LaunchedEffect(Unit) { Player.exo.pause(); Player.expanded = false }

    val start = Ui.shortsStart
    val items = remember(st.items.size, start) {
        if (start == null) st.items.toList() else listOf(start) + st.items.filter { it.id != start.id }
    }
    // 3 players: previous, current, next -> swiping is instant
    val slots = remember { List(3) { ShortSlot(Player.newExo(ctx).apply { repeatMode = MPlayer.REPEAT_MODE_ONE }) } }
    DisposableEffect(Unit) { onDispose { slots.forEach { it.exo.release() }; Ui.shortsStart = null } }
    var comments by remember { mutableStateOf<String?>(null) }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (items.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (st.error != null) Text(st.error ?: "", color = Color.White) else CircularProgressIndicator(color = Color.White)
            }
        } else {
            val pager = rememberPagerState { items.size }
            LaunchedEffect(pager.currentPage, items.size) {
                if (pager.currentPage >= items.size - 4) st.load()
                // prepare current, next and the one after; play only the current
                for (off in 0..2) {
                    val pg = pager.currentPage + off
                    val it = items.getOrNull(pg) ?: continue
                    val slot = slots[pg % 3]
                    if (slot.id != it.id) {
                        slot.id = it.id; slot.info = null
                        slot.exo.stop(); slot.exo.clearMediaItems()
                        val res = withContext(Dispatchers.IO) { runCatching { val i = Player.fetch(it.id); i to Player.source(i, it, 720) }.getOrNull() }
                        if (res != null && slot.id == it.id) { slot.info = res.first; slot.exo.setMediaSource(res.second); slot.exo.prepare() }
                    }
                }
                slots.forEachIndexed { idx, sl ->
                    if (idx == pager.currentPage % 3) { sl.exo.seekTo(0); sl.exo.play() } else sl.exo.pause()
                }
            }
            VerticalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1, key = { items[it].id }) { page ->
                val s = items[page]
                val slot = slots[page % 3]
                val active = pager.currentPage == page
                Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null) {
                    if (slot.exo.isPlaying) slot.exo.pause() else slot.exo.play()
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
                        ShortAction(Icons.Filled.ThumbUp, ci?.likeCount?.takeIf { it >= 0 }?.let { fmtCount(it) } ?: "Like") {
                            ioAction(ctx, "Liked") { YT.like(s.id, "like") } }
                        ShortAction(Ic.ThumbDown, "Dislike") { ioAction(ctx, "Disliked") { YT.like(s.id, "dislike") } }
                        ShortAction(Ic.Comment, "Comments") { comments = s.id }
                        ShortAction(Icons.Filled.Share, "Share") { share(ctx, s.id) }
                    }
                    if (active && ci == null) CircularProgressIndicator(Modifier.align(Alignment.Center).size(32.dp), color = Color.White, strokeWidth = 2.dp)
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
private fun ShortAction(icon: ImageVector, label: String, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable(onClick = onClick)) {
        Box(Modifier.size(40.dp).background(Color(0x33000000), CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, label, tint = Color.White, modifier = Modifier.size(22.dp))
        }
        Text(label, color = Color.White, fontSize = 11.sp)
    }
}
