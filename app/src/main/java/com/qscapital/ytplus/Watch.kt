package com.qscapital.ytplus

import android.graphics.Color as AColor
import androidx.annotation.OptIn
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.tween
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.PlayArrow
import androidx.compose.material.icons.filled.Share
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.alpha
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.lerp
import androidx.compose.ui.unit.sp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.text.HtmlCompat
import androidx.media3.common.util.UnstableApi
import androidx.media3.ui.PlayerView
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.InfoItem
import org.schabi.newpipe.extractor.comments.CommentsInfo
import org.schabi.newpipe.extractor.comments.CommentsInfoItem
import org.schabi.newpipe.extractor.stream.StreamInfoItem

fun idFromUrl(url: String?): String? =
    url?.let { Regex("(?:v=|/shorts/|youtu\\.be/|/embed/)([\\w-]{11})").find(it)?.groupValues?.get(1) }

fun channelIdFromUrl(url: String?): String? =
    url?.substringAfter("/channel/", "")?.substringBefore("/")?.substringBefore("?")?.takeIf { it.startsWith("UC") }

fun InfoItem.toItem(): Item? {
    val s = this as? StreamInfoItem ?: return null
    val id = idFromUrl(s.url) ?: return null
    val views = if (s.viewCount >= 0) fmtCount(s.viewCount) + " views" else ""
    return Item(if (s.isShortFormContent) Kind.SHORT else Kind.VIDEO, id, s.name, s.uploaderName ?: "",
        channelIdFromUrl(s.uploaderUrl), listOf(views, s.textualUploadDate ?: "").filter { it.isNotEmpty() }.joinToString(" · "),
        s.thumbnails.maxByOrNull { it.height }?.url ?: ytThumb(id), s.uploaderAvatars.firstOrNull()?.url, fmtDuration(s.duration))
}

@OptIn(UnstableApi::class)
@Composable
fun PlayerSurface(modifier: Modifier, controls: Boolean, onFullscreen: (Boolean) -> Unit) {
    AndroidView(
        factory = { ctx ->
            PlayerView(ctx).apply {
                player = Player.exo
                setBackgroundColor(AColor.BLACK)
                setShutterBackgroundColor(AColor.BLACK)
                setShowBuffering(PlayerView.SHOW_BUFFERING_WHEN_PLAYING)
                setShowNextButton(false); setShowPreviousButton(false)
                setFullscreenButtonClickListener { onFullscreen(it) }
            }
        },
        update = { v ->
            v.useController = controls
            if (!controls) v.hideController()
            v.setFullscreenButtonState(Player.fullscreen)
        },
        modifier = modifier.background(Color.Black),
    )
}

/** Watch page that shrinks into a mini player above the bottom bar (like the YouTube app). */
@Composable
fun WatchPanel(maxW: Dp, maxH: Dp, bottomGap: Dp, onFullscreen: (Boolean) -> Unit) {
    val item = Player.current ?: return
    val full = Player.fullscreen
    val f by animateFloatAsState(if (Player.expanded || full) 1f else 0f, tween(220), label = "watch")
    val status = WindowInsets.statusBars.asPaddingValues().calculateTopPadding()
    val miniH = 60.dp
    val panelH = if (full) maxH else lerp(miniH, maxH, f)
    val bottomPad = if (full) 0.dp else lerp(bottomGap, 0.dp, f)
    val topPad = if (full) 0.dp else status * f
    val playerW = if (full) maxW else lerp(miniH * 16f / 9f, maxW, f)
    val playerH = if (full) maxH else playerW * 9f / 16f
    var drag by remember { mutableFloatStateOf(0f) }
    val expandedUi = f > 0.95f

    Box(Modifier.fillMaxSize()) {
        Column(
            Modifier.align(Alignment.BottomCenter).padding(bottom = bottomPad).fillMaxWidth().height(panelH)
                .background(MaterialTheme.colorScheme.background).padding(top = topPad)
        ) {
            if (!expandedUi && !full) HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
            Row(verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(playerW, playerH)) {
                    PlayerSurface(Modifier.fillMaxSize(), controls = expandedUi, onFullscreen = onFullscreen)
                    if (!expandedUi) Box(Modifier.matchParentSize().clickable { Player.expanded = true })
                    if (expandedUi && !full) IconButton(onClick = { Player.expanded = false }, modifier = Modifier.align(Alignment.TopStart)) {
                        Icon(Ic.ChevronDown, "Minimize", tint = Color.White)
                    }
                    if (Player.loading && expandedUi) CircularProgressIndicator(Modifier.align(Alignment.Center).size(36.dp), color = Color.White)
                }
                if (!expandedUi && !full) MiniBar(item, Modifier.weight(1f))
            }
            if (f > 0.05f && !full) {
                Box(Modifier.alpha(f).fillMaxSize().pointerInput(Unit) {
                    detectVerticalDragGestures(onDragEnd = { if (drag > 140f) Player.expanded = false; drag = 0f }) { _, dy -> drag += dy }
                }) { WatchDetails(item) }
            }
        }
    }
}

@Composable
private fun MiniBar(item: Item, modifier: Modifier) {
    val i = Player.info
    Row(modifier.clickable { Player.expanded = true }.padding(start = 10.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) {
            Text(i?.name ?: item.title, fontSize = 13.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, fontWeight = FontWeight.Medium)
            Text(i?.uploaderName ?: item.channel, fontSize = 12.sp, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        IconButton(onClick = { if (Player.exo.isPlaying) Player.exo.pause() else Player.exo.play() }) {
            Icon(if (Player.playing) Ic.Pause else Icons.Filled.PlayArrow, "Play/Pause")
        }
        IconButton(onClick = { Player.close() }) { Icon(Icons.Filled.Close, "Close") }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun WatchDetails(item: Item) {
    val ctx = LocalContext.current
    val i = Player.info
    var descOpen by remember(item.id) { mutableStateOf(false) }
    var comments by remember(item.id) { mutableStateOf(false) }
    var liked by remember(item.id) { mutableStateOf(false) }
    var qMenu by remember { mutableStateOf(false) }
    val related = remember(i) { i?.relatedItems?.mapNotNull { it.toItem() } ?: emptyList() }
    val channelId = channelIdFromUrl(i?.uploaderUrl) ?: item.channelId

    LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
        item {
            Player.error?.let { e ->
                Row(Modifier.fillMaxWidth().padding(12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Text("Couldn't play: $e", color = Color(0xFFFF6B6B), fontSize = 13.sp, modifier = Modifier.weight(1f))
                    TextButton(onClick = { Player.retry() }) { Text("Retry") }
                }
            }
            Column(Modifier.fillMaxWidth().clickable { descOpen = !descOpen }.padding(horizontal = 12.dp, vertical = 10.dp)) {
                Text(i?.name ?: item.title, fontSize = 18.sp, lineHeight = 23.sp, fontWeight = FontWeight.Bold,
                    maxLines = if (descOpen) 6 else 2, overflow = TextOverflow.Ellipsis)
                Spacer(Modifier.height(4.dp))
                val views = i?.viewCount?.takeIf { it >= 0 }?.let { fmtCount(it) + " views" } ?: ""
                Text(listOf(views, i?.textualUploadDate ?: "").filter { it.isNotEmpty() }.joinToString("  ") + "  ...more",
                    fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                if (descOpen && i != null) {
                    Spacer(Modifier.height(8.dp))
                    Text(HtmlCompat.fromHtml(i.description?.content ?: "", HtmlCompat.FROM_HTML_MODE_COMPACT).toString(),
                        fontSize = 13.sp, lineHeight = 18.sp)
                }
            }
            Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp), verticalAlignment = Alignment.CenterVertically) {
                Avatar(i?.uploaderAvatars?.firstOrNull()?.url ?: item.avatar, 36.dp,
                    Modifier.clickable(enabled = channelId != null) { channelId?.let { Nav.push(Route.Channel(it)) } })
                Column(Modifier.weight(1f).padding(horizontal = 12.dp)) {
                    Text(i?.uploaderName ?: item.channel, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 1)
                    i?.uploaderSubscriberCount?.takeIf { it >= 0 }?.let {
                        Text(fmtCount(it) + " subscribers", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
                SubscribeButton(channelId)
            }
            LazyRow(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                item {
                    Pill(Icons.Filled.ThumbUp, i?.likeCount?.takeIf { it >= 0 }?.let { fmtCount(it + if (liked) 1 else 0) } ?: "Like", liked) {
                        val on = !liked
                        if (YT.signedIn) liked = on
                        ioAction(ctx, if (on) "Liked" else "Like removed") { YT.like(item.id, if (on) "like" else "removelike") }
                    }
                }
                item { Pill(Ic.ThumbDown, "") { ioAction(ctx, "Disliked") { YT.like(item.id, "dislike") } } }
                item { Pill(Icons.Filled.Share, "Share") { share(ctx, item.id) } }
                item { Pill(Ic.WatchLater, "Save") { ioAction(ctx, "Saved to Watch later") { YT.watchLater(item.id) } } }
                item { Pill(Ic.Download, "Download") { download(ctx, item.id) } }
                item {
                    Box {
                        Pill(Ic.Tune, "${Player.quality}p") { qMenu = true }
                        DropdownMenu(expanded = qMenu, onDismissRequest = { qMenu = false }) {
                            Player.qualities().forEach { q ->
                                DropdownMenuItem(text = { Text("${q}p", fontWeight = if (q == Player.quality) FontWeight.Bold else FontWeight.Normal) },
                                    onClick = { qMenu = false; Player.setQuality(q) })
                            }
                        }
                    }
                }
            }
            Column(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 6.dp).clip(RoundedCornerShape(12.dp))
                .background(MaterialTheme.colorScheme.surfaceVariant).clickable { comments = true }.padding(12.dp)) {
                Text("Comments", fontSize = 14.sp, fontWeight = FontWeight.Bold)
                Text("Tap to read comments", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            Spacer(Modifier.height(8.dp))
        }
        items(related, key = { "r" + it.id }) { VideoCard(it) }
    }

    if (comments) ModalBottomSheet(onDismissRequest = { comments = false }) { CommentsList("https://www.youtube.com/watch?v=${item.id}") }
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
private fun CommentsList(url: String) {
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
