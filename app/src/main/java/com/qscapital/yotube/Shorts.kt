package com.qscapital.yotube

import android.graphics.Color as AColor
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.pager.VerticalPager
import androidx.compose.foundation.pager.rememberPagerState
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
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
import androidx.media3.ui.AspectRatioFrameLayout
import androidx.media3.ui.PlayerView
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

private fun shortsPage(cont: String?): Page {
    if (cont != null) { val p = YT.search("#shorts", cont); return Page(p.items.filter { it.kind == Kind.SHORT }, p.cont) }
    val home = runCatching { YT.browse("FEwhat_to_watch").items.filter { it.kind == Kind.SHORT } }.getOrDefault(emptyList())
    val s = YT.search("#shorts")
    return Page(home + s.items.filter { it.kind == Kind.SHORT }, s.cont)
}

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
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
    val sp = remember { Player.newExo(ctx).apply { repeatMode = MPlayer.REPEAT_MODE_ONE } }
    DisposableEffect(Unit) { onDispose { sp.release(); Ui.shortsStart = null } }

    Box(Modifier.fillMaxSize().background(Color.Black)) {
        if (items.isEmpty()) {
            Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                if (st.error != null) Text(st.error ?: "", color = Color.White) else CircularProgressIndicator(color = Color.White)
            }
            return@Box
        }
        val pager = rememberPagerState { items.size }
        var curInfo by remember { mutableStateOf<org.schabi.newpipe.extractor.stream.StreamInfo?>(null) }
        var comments by remember { mutableStateOf<String?>(null) }
        LaunchedEffect(pager.currentPage, items.size) {
            if (pager.currentPage >= items.size - 3) st.load()
            val it = items.getOrNull(pager.currentPage) ?: return@LaunchedEffect
            sp.stop(); sp.clearMediaItems()
            curInfo = null
            val res = withContext(Dispatchers.IO) { runCatching { val i = Player.fetch(it.id); i to Player.source(i, it, 720) }.getOrNull() }
            if (res != null) { curInfo = res.first; sp.setMediaSource(res.second); sp.prepare(); sp.play() }
        }
        VerticalPager(pager, Modifier.fillMaxSize(), beyondViewportPageCount = 1, key = { items[it].id }) { page ->
            val s = items[page]
            val active = pager.currentPage == page
            Box(Modifier.fillMaxSize().clickable(remember { MutableInteractionSource() }, null) {
                if (sp.isPlaying) sp.pause() else sp.play()
            }) {
                AsyncImage(s.thumb, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                if (active) AndroidView(factory = { c ->
                    PlayerView(c).apply {
                        useController = false
                        resizeMode = AspectRatioFrameLayout.RESIZE_MODE_ZOOM
                        setShutterBackgroundColor(AColor.TRANSPARENT)
                        setBackgroundColor(AColor.TRANSPARENT)
                        player = sp
                    }
                }, modifier = Modifier.fillMaxSize())
                Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()
                    .background(Brush.verticalGradient(listOf(Color.Transparent, Color(0x99000000))))
                    .padding(start = 14.dp, end = 72.dp, bottom = 18.dp, top = 40.dp)) {
                    val ci = if (active) curInfo else null
                    val chName = ci?.uploaderName ?: s.channel
                    Row(verticalAlignment = Alignment.CenterVertically) {
                        Avatar(ci?.uploaderAvatars?.firstOrNull()?.url, 32.dp)
                        if (chName.isNotEmpty()) Text("@" + chName.replace(" ", ""), color = Color.White, fontWeight = FontWeight.Bold,
                            fontSize = 14.sp, maxLines = 1, modifier = Modifier.padding(horizontal = 8.dp).weight(1f, fill = false))
                        SubscribeButton(channelIdFromUrl(ci?.uploaderUrl))
                    }
                    Spacer(Modifier.height(8.dp))
                    Text(s.title, color = Color.White, fontSize = 14.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
                    if (s.meta.isNotEmpty()) Text(s.meta, color = Color(0xFFDDDDDD), fontSize = 12.sp)
                }
                Column(Modifier.align(Alignment.BottomEnd).padding(end = 8.dp, bottom = 24.dp),
                    horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.spacedBy(14.dp)) {
                    ShortAction(Icons.Filled.ThumbUp, "Like") { ioAction(ctx, "Liked") { YT.like(s.id, "like") } }
                    ShortAction(Ic.ThumbDown, "Dislike") { ioAction(ctx, "Disliked") { YT.like(s.id, "dislike") } }
                    ShortAction(Ic.Comment, "Comments") { comments = s.id }
                    ShortAction(Icons.Filled.Share, "Share") { share(ctx, s.id) }
                    ShortAction(Ic.Download, "Save") { download(ctx, s.id) }
                }
            }
        }
        Row(Modifier.statusBarsPadding().padding(start = 16.dp, end = 4.dp).height(48.dp).fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
            Text("Shorts", color = Color.White, fontSize = 20.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
            IconButton(onClick = { Nav.push(Route.Search(null)) }) { Icon(androidx.compose.material.icons.Icons.Filled.Search, "Search", tint = Color.White) }
        }
        comments?.let { id ->
            androidx.compose.material3.ModalBottomSheet(onDismissRequest = { comments = null }) { CommentsList("https://www.youtube.com/watch?v=$id") }
        }
    }
}

@Composable
private fun ShortAction(icon: androidx.compose.ui.graphics.vector.ImageVector, label: String, onClick: () -> Unit) {
    Column(horizontalAlignment = Alignment.CenterHorizontally, modifier = Modifier.clickable(onClick = onClick)) {
        Box(Modifier.size(46.dp).background(Color(0x44000000), androidx.compose.foundation.shape.CircleShape), contentAlignment = Alignment.Center) {
            Icon(icon, label, tint = Color.White, modifier = Modifier.size(26.dp))
        }
        Text(label, color = Color.White, fontSize = 11.sp)
    }
}
