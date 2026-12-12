package com.qscapital.yotube

import android.content.Context
import android.content.Intent
import android.widget.Toast
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyListScope
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.AccountCircle
import androidx.compose.material.icons.filled.MoreVert
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Share
import androidx.compose.material3.*
import androidx.compose.material3.pulltorefresh.PullToRefreshBox
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.graphics.vector.addPathNodes
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

// ---------- theme ----------

@Composable
fun YtTheme(content: @Composable () -> Unit) {
    val cs = if (isSystemInDarkTheme()) darkColorScheme(
        background = Color(0xFF0F0F0F), surface = Color(0xFF0F0F0F), surfaceVariant = Color(0xFF272727),
        surfaceContainer = Color(0xFF212121), surfaceContainerLow = Color(0xFF212121), surfaceContainerHigh = Color(0xFF282828),
        onBackground = Color(0xFFF1F1F1), onSurface = Color(0xFFF1F1F1), onSurfaceVariant = Color(0xFFAAAAAA),
        primary = Color(0xFFF1F1F1), onPrimary = Color(0xFF0F0F0F), secondaryContainer = Color(0xFF272727),
        outlineVariant = Color(0xFF3F3F3F),
    ) else lightColorScheme(
        background = Color.White, surface = Color.White, surfaceVariant = Color(0xFFF2F2F2),
        surfaceContainer = Color(0xFFF2F2F2), surfaceContainerLow = Color(0xFFF2F2F2), surfaceContainerHigh = Color(0xFFEAEAEA),
        onBackground = Color(0xFF0F0F0F), onSurface = Color(0xFF0F0F0F), onSurfaceVariant = Color(0xFF606060),
        primary = Color(0xFF0F0F0F), onPrimary = Color.White, secondaryContainer = Color(0xFFF2F2F2),
        outlineVariant = Color(0xFFE5E5E5),
    )
    MaterialTheme(colorScheme = cs) {
        // Text and icons follow the theme (white in dark mode, black in light mode)
        CompositionLocalProvider(LocalContentColor provides cs.onBackground) { content() }
    }
}

val Accent = Color(0xFFE53935)

private fun icon(name: String, d: String) = ImageVector.Builder(name, 24.dp, 24.dp, 24f, 24f)
    .addPath(addPathNodes(d), fill = SolidColor(Color.Black)).build()

object Ic {
    val Pause = icon("pause", "M6 19h4V5H6v14zm8-14v14h4V5h-4z")
    val Shorts = icon("bolt", "M7 2v11h3v9l7-12h-4l4-8z")
    val Subs = icon("subs", "M20 8H4V6h16v2zm-2-6H6v2h12V2zm4 10v8c0 1.1-.9 2-2 2H4c-1.1 0-2-.9-2-2v-8c0-1.1.9-2 2-2h16c1.1 0 2 .9 2 2zm-6 4l-6-3.27v6.53L16 16z")
    val Library = icon("lib", "M4 6H2v14c0 1.1.9 2 2 2h14v-2H4V6zm16-4H8c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h12c1.1 0 2-.9 2-2V4c0-1.1-.9-2-2-2zm-8 12.5v-9l6 4.5-6 4.5z")
    val ThumbDown = icon("down", "M15 3H6c-.83 0-1.54.5-1.84 1.22l-3.02 7.05c-.09.23-.14.47-.14.73v2c0 1.1.9 2 2 2h6.31l-.95 4.57-.03.32c0 .41.17.79.44 1.06L9.83 23l6.59-6.59c.36-.36.58-.86.58-1.41V5c0-1.1-.9-2-2-2zm4 0v12h4V3h-4z")
    val Download = icon("dl", "M19 9h-4V3H9v6H5l7 7 7-7zM5 18v2h14v-2H5z")
    val History = icon("hist", "M13 3c-4.97 0-9 4.03-9 9H1l3.89 3.89.07.14L9 12H6c0-3.87 3.13-7 7-7s7 3.13 7 7-3.13 7-7 7c-1.93 0-3.68-.79-4.94-2.06l-1.42 1.42C8.27 19.99 10.51 21 13 21c4.97 0 9-4.03 9-9s-4.03-9-9-9zm-1 5v5l4.28 2.54.72-1.21-3.5-2.08V8H12z")
    val WatchLater = icon("wl", "M16.24 7.76C15.07 6.59 13.54 6 12 6v6l-4.24 4.24c2.34 2.34 6.14 2.34 8.49 0 2.34-2.34 2.34-6.14-.01-8.48zM12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm0 18c-4.42 0-8-3.58-8-8s3.58-8 8-8 8 3.58 8 8-3.58 8-8 8z")
    val Playlist = icon("pl", "M19 9H2v2h17V9zm0-4H2v2h17V5zM2 15h13v-2H2v2zm15-2v6l5-3-5-3z")
    val ChevronDown = icon("chev", "M16.59 8.59L12 13.17 7.41 8.59 6 10l6 6 6-6z")
    val Tune = icon("tune", "M3 17v2h6v-2H3zM3 5v2h10V5H3zm10 16v-2h8v-2h-8v-2h-2v6h2zM7 9v2H3v2h4v2h2V9H7zm14 4v-2H11v2h10zm-6-4h2V7h4V5h-4V3h-2v6z")
    val Bell = icon("bell", "M12 22c1.1 0 2-.9 2-2h-4c0 1.1.89 2 2 2zm6-6v-5c0-3.07-1.64-5.64-4.5-6.32V4c0-.83-.67-1.5-1.5-1.5s-1.5.67-1.5 1.5v.68C7.63 5.36 6 7.92 6 11v5l-2 2v1h16v-1l-2-2zm-2 1H8v-6c0-2.48 1.51-4.5 4-4.5s4 2.02 4 4.5v6z")
    val Mic = icon("mic", "M12 14c1.66 0 2.99-1.34 2.99-3L15 5c0-1.66-1.34-3-3-3S9 3.34 9 5v6c0 1.66 1.34 3 3 3zm5.3-3c0 3-2.54 5.1-5.3 5.1S6.7 14 6.7 11H5c0 3.41 2.72 6.23 6 6.72V21h2v-3.28c3.28-.48 6-3.3 6-6.72h-1.7z")
    val Insert = icon("ins", "M5 15h2V8.41L18.59 20 20 18.59 8.41 7H15V5H5z")
    val CC = icon("cc", "M19 4H5c-1.11 0-2 .9-2 2v12c0 1.1.89 2 2 2h14c1.1 0 2-.9 2-2V6c0-1.1-.9-2-2-2zm-8 7H9.5v-.5h-2v3h2V13H11v1c0 .55-.45 1-1 1H7c-.55 0-1-.45-1-1v-4c0-.55.45-1 1-1h3c.55 0 1 .45 1 1v1zm7 0h-1.5v-.5h-2v3h2V13H18v1c0 .55-.45 1-1 1h-3c-.55 0-1-.45-1-1v-4c0-.55.45-1 1-1h3c.55 0 1 .45 1 1v1z")
    val Fullscreen = icon("fs", "M7 14H5v5h5v-2H7v-3zm-2-4h2V7h3V5H5v5zm12 7h-3v2h5v-5h-2v3zM14 5v2h3v3h2V5h-5z")
    val FullscreenExit = icon("fsx", "M5 16h3v3h2v-5H5v2zm3-8H5v2h5V5H8v3zm6 11h2v-3h3v-2h-5v5zm2-11V5h-2v5h5V8h-3z")
    val Replay = icon("rep", "M12 5V1L7 6l5 5V7c3.31 0 6 2.69 6 6s-2.69 6-6 6-6-2.69-6-6H4c0 4.42 3.58 8 8 8s8-3.58 8-8-3.58-8-8-8z")
    val Forward = icon("fwd", "M12 5V1l5 5-5 5V7c-3.31 0-6 2.69-6 6s2.69 6 6 6 6-2.69 6-6h2c0 4.42-3.58 8-8 8s-8-3.58-8-8 3.58-8 8-8z")
    val Speed = icon("spd", "M20.38 8.57l-1.23 1.85a8 8 0 0 1-.22 7.58H5.07A8 8 0 0 1 15.58 6.85l1.85-1.23A10 10 0 0 0 3.35 19a2 2 0 0 0 1.72 1h13.85a2 2 0 0 0 1.74-1 10 10 0 0 0-.27-10.44zm-9.79 6.84a2 2 0 0 0 2.83 0l5.66-8.49-8.49 5.66a2 2 0 0 0 0 2.83z")
    val Loop = icon("loop", "M7 7h10v3l4-4-4-4v3H5v6h2V7zm10 10H7v-3l-4 4 4 4v-3h12v-6h-2v4z")
    val Sleep = icon("sleep", "M9.27 4.49c-1.63 7.54 3.75 12.41 7.66 13.8C15.54 19.38 13.81 20 12 20c-4.41 0-8-3.59-8-8 0-3.45 2.2-6.4 5.27-7.51zm2.72-2.48C6.4 2.01 2 6.54 2 12c0 5.52 4.48 10 10 10 3.8 0 7.08-2.11 8.79-5.21-7.67-.22-11.75-8.12-8.8-14.78z")
    val Autoplay = icon("ap", "M12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm-2 14.5v-9l6 4.5-6 4.5z")
    val Comment = icon("cmt", "M21.99 4c0-1.1-.89-2-1.99-2H4c-1.1 0-2 .9-2 2v12c0 1.1.9 2 2 2h14l4 4-.01-18z")
    val Create = icon("add", "M13 7h-2v4H7v2h4v4h2v-4h4v-2h-4V7zm-1-5C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm0 18c-4.41 0-8-3.59-8-8s3.59-8 8-8 8 3.59 8 8-3.59 8-8 8z")
    val Explore = icon("exp", "M12 10.9c-.61 0-1.1.49-1.1 1.1s.49 1.1 1.1 1.1c.61 0 1.1-.49 1.1-1.1s-.49-1.1-1.1-1.1zM12 2C6.48 2 2 6.48 2 12s4.48 10 10 10 10-4.48 10-10S17.52 2 12 2zm2.19 12.19L6 18l3.81-8.19L18 6l-3.81 8.19z")
}

// ---------- navigation ----------

sealed interface Route {
    data object Home : Route
    data object Shorts : Route
    data object Subs : Route
    data object You : Route
    data class Search(val q: String?) : Route
    data class Channel(val id: String) : Route
    data class ListPage(val title: String, val browseId: String) : Route
    data object Downloads : Route
}

object Nav {
    var tab by mutableStateOf<Route>(Route.Home)
    val stack = mutableStateListOf<Route>()
    fun push(r: Route) { Player.expanded = false; stack.add(r) }
}

// ---------- feeds ----------

class FeedState(private val loader: (String?) -> Page) {
    val items = mutableStateListOf<Item>()
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var started by mutableStateOf(false)
    var end = false
    private var cont: String? = null

    fun load(refresh: Boolean = false) {
        if (loading) return
        if (!refresh && started && end) return
        loading = true; error = null; started = true
        val token = if (refresh) null else cont
        AppScope.launch {
            try {
                val p = withContext(Dispatchers.IO) { loader(token) }
                if (refresh) items.clear()
                val seen = items.map { it.kind.name + it.id }.toHashSet()
                items.addAll(p.items.filter { seen.add(it.kind.name + it.id) })
                cont = p.cont; end = p.cont == null
            } catch (e: Exception) {
                error = e.message ?: "Something went wrong"
            } finally { loading = false }
        }
    }
}

object Feeds {
    private val map = HashMap<String, FeedState>()
    fun get(key: String, loader: (String?) -> Page) = map.getOrPut(key) { FeedState(loader) }
    fun clear() = map.clear()
    fun removeEverywhere(id: String) = map.values.forEach { st -> st.items.removeAll { it.id == id } }
}

/** "5 seconds ago", "2 days ago"... */
fun ago(date: java.time.OffsetDateTime?): String? {
    date ?: return null
    val s = java.time.Duration.between(date, java.time.OffsetDateTime.now()).seconds.coerceAtLeast(1)
    fun f(n: Long, u: String) = "$n $u${if (n == 1L) "" else "s"} ago"
    return when {
        s < 60 -> f(s, "second"); s < 3600 -> f(s / 60, "minute"); s < 86400 -> f(s / 3600, "hour")
        s < 7 * 86400 -> f(s / 86400, "day"); s < 30 * 86400 -> f(s / (7 * 86400), "week")
        s < 365 * 86400 -> f(s / (30 * 86400), "month"); else -> f(s / (365 * 86400), "year")
    }
}

/** Turns any date text (ISO or YouTube's own) into "x ago". */
fun agoText(wrapper: org.schabi.newpipe.extractor.localization.DateWrapper?, textual: String?): String {
    ago(runCatching { wrapper?.offsetDateTime() }.getOrNull())?.let { return it }
    val t = textual ?: return ""
    if (Regex("^\\d{4}-\\d{2}-\\d{2}").containsMatchIn(t)) {
        runCatching { return ago(java.time.OffsetDateTime.parse(t)) ?: "" }
        runCatching { return ago(java.time.LocalDate.parse(t.take(10)).atStartOfDay().atOffset(java.time.ZoneOffset.UTC)) ?: "" }
    }
    return t
}

/** Joins parts so mixed Arabic / English text doesn't get scrambled. */
fun metaLine(vararg parts: String) = parts.filter { it.isNotBlank() }.joinToString(" · ") { "\u2068$it\u2069" }

fun toast(ctx: Context, s: String) = Toast.makeText(ctx, s, Toast.LENGTH_SHORT).show()

fun share(ctx: Context, id: String) {
    ctx.startActivity(Intent.createChooser(Intent(Intent.ACTION_SEND).setType("text/plain")
        .putExtra(Intent.EXTRA_TEXT, "https://youtu.be/$id"), "Share"))
}

fun download(ctx: Context, id: String) {
    val i = Intent(Intent.ACTION_SEND).setType("text/plain").setPackage("com.qscapital.downloader")
        .putExtra(Intent.EXTRA_TEXT, "https://youtu.be/$id")
    runCatching { ctx.startActivity(i) }.onFailure { toast(ctx, "Install Downloader Master to download") }
}

fun ioAction(ctx: Context, done: String, block: () -> Unit) {
    if (!YT.signedIn) { toast(ctx, "Sign in first (You tab)"); return }
    AppScope.launch {
        val r = withContext(Dispatchers.IO) { runCatching(block) }
        toast(ctx, if (r.isSuccess) done else "Failed: ${r.exceptionOrNull()?.message}")
    }
}

// ---------- shared pieces ----------

@Composable
fun Avatar(url: String?, size: androidx.compose.ui.unit.Dp, modifier: Modifier = Modifier) {
    AsyncImage(model = url, contentDescription = null, contentScale = ContentScale.Crop,
        modifier = modifier.size(size).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceVariant))
}

@Composable
fun Logo() {
    Row(verticalAlignment = Alignment.CenterVertically) {
        androidx.compose.foundation.Image(painterResource(R.drawable.logo_mark), null, Modifier.size(26.dp))
        Spacer(Modifier.width(4.dp))
        Text("YoTube", fontWeight = FontWeight.Bold, fontSize = 20.sp, letterSpacing = (-0.8).sp,
            color = MaterialTheme.colorScheme.onBackground)
    }
}

@Composable
fun MainTopBar() {
    Row(Modifier.fillMaxWidth().statusBarsPadding().height(48.dp).padding(start = 14.dp, end = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Logo()
        Spacer(Modifier.weight(1f))
        IconButton(onClick = { Nav.stack.clear(); Nav.tab = Route.Subs }) { Icon(Ic.Bell, "Notifications") }
        IconButton(onClick = { Nav.push(Route.Search(null)) }) { Icon(Icons.Filled.Search, "Search") }
    }
}

@Composable
fun BackBar(title: String, actions: @Composable RowScope.() -> Unit = {}) {
    Row(Modifier.fillMaxWidth().statusBarsPadding().height(48.dp).padding(end = 4.dp),
        verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = { Nav.stack.removeLastOrNull() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
        Text(title, fontSize = 18.sp, fontWeight = FontWeight.Medium, maxLines = 1,
            overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
        actions()
    }
}

@Composable
fun Badge(text: String, modifier: Modifier = Modifier) {
    Text(text, color = Color.White, fontSize = 12.sp, fontWeight = FontWeight.Medium,
        modifier = modifier.clip(RoundedCornerShape(4.dp)).background(Color(0xCC000000)).padding(horizontal = 4.dp, vertical = 1.dp))
}

@Composable
fun MoreMenu(v: Item) {
    val ctx = LocalContext.current
    var open by remember { mutableStateOf(false) }
    Box {
        IconButton(onClick = { open = true }, modifier = Modifier.size(34.dp)) {
            Icon(Icons.Filled.MoreVert, "More", Modifier.size(18.dp))
        }
        DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
            DropdownMenuItem(text = { Text("Save to playlist") }, leadingIcon = { Icon(Ic.Playlist, null) },
                onClick = { open = false; if (YT.signedIn) Ui.saveTarget = v.id else toast(ctx, "Sign in first (You tab)") })
            if (v.notInterested != null) DropdownMenuItem(text = { Text("Not interested") }, leadingIcon = { Icon(Icons.Filled.Close, null) },
                onClick = {
                    open = false
                    Feeds.removeEverywhere(v.id)
                    ioAction(ctx, "Got it. We'll show fewer videos like this") { YT.notInterested(v.notInterested) }
                })
            DropdownMenuItem(text = { Text("Download") }, leadingIcon = { Icon(Ic.Download, null) },
                onClick = { open = false; Ui.downloadTarget = v })
            DropdownMenuItem(text = { Text("Share") }, leadingIcon = { Icon(Icons.Filled.Share, null) },
                onClick = { open = false; share(ctx, v.id) })
        }
    }
}

@Composable
fun VideoCard(v: Item, prefetch: Boolean = false) {
    if (prefetch) LaunchedEffect(v.id) { Player.prefetch(v.id) }
    Column(Modifier.fillMaxWidth().clickable { Player.open(v) }.padding(bottom = 18.dp)) {
        Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).background(MaterialTheme.colorScheme.surfaceVariant)) {
            AsyncImage(model = v.thumb, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            v.duration?.let { Badge(it, Modifier.align(Alignment.BottomEnd).padding(8.dp)) }
        }
        Row(Modifier.padding(start = 12.dp, top = 10.dp)) {
            Avatar(v.avatar, 36.dp, Modifier.clickable(enabled = v.channelId != null) { v.channelId?.let { Nav.push(Route.Channel(it)) } })
            Column(Modifier.weight(1f).padding(start = 12.dp, end = 4.dp)) {
                Text(v.title, fontSize = 14.sp, lineHeight = 19.sp, maxLines = 2, overflow = TextOverflow.Ellipsis,
                    color = MaterialTheme.colorScheme.onSurface)
                Spacer(Modifier.height(2.dp))
                Text(metaLine(v.channel, *v.meta.split(" · ").toTypedArray()), fontSize = 12.sp,
                    lineHeight = 16.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
            MoreMenu(v)
        }
    }
}

@Composable
fun CompactCard(v: Item, onClick: () -> Unit = { Player.open(v) }) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 12.dp, vertical = 6.dp)) {
        Box(Modifier.width(160.dp).aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant)) {
            AsyncImage(model = v.thumb, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
            v.duration?.let { Badge(it, Modifier.align(Alignment.BottomEnd).padding(4.dp)) }
        }
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Text(v.title, fontSize = 14.sp, lineHeight = 18.sp, maxLines = 2, overflow = TextOverflow.Ellipsis)
            Text(metaLine(v.channel, *v.meta.split(" · ").toTypedArray()), fontSize = 12.sp,
                maxLines = 2, overflow = TextOverflow.Ellipsis, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
        if (v.kind == Kind.VIDEO) MoreMenu(v)
    }
}

@Composable
fun ChannelRow(v: Item) {
    Row(Modifier.fillMaxWidth().clickable { Nav.push(Route.Channel(v.id)) }.padding(horizontal = 12.dp, vertical = 10.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.width(160.dp), contentAlignment = Alignment.Center) { Avatar(v.thumb, 80.dp) }
        Column(Modifier.weight(1f).padding(start = 10.dp)) {
            Text(v.title, fontSize = 15.sp, fontWeight = FontWeight.Medium, maxLines = 2)
            Text(v.meta, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 2)
        }
    }
}

@Composable
fun ShortsShelf(shorts: List<Item>) {
    Column(Modifier.padding(bottom = 18.dp)) {
        Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Icon(Ic.Shorts, null, tint = Accent, modifier = Modifier.size(22.dp))
            Spacer(Modifier.width(6.dp))
            Text("Shorts", fontSize = 18.sp, fontWeight = FontWeight.Bold)
        }
        LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            items(shorts, key = { it.id }) { s ->
                Box(Modifier.width(150.dp).aspectRatio(9f / 16f).clip(RoundedCornerShape(10.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { Ui.shortsStart = s; Nav.stack.clear(); Nav.tab = Route.Shorts }) {
                    AsyncImage(model = s.thumb, contentDescription = null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    Column(Modifier.align(Alignment.BottomStart).fillMaxWidth()
                        .background(androidx.compose.ui.graphics.Brush.verticalGradient(listOf(Color.Transparent, Color(0xAA000000))))
                        .padding(8.dp)) {
                        Text(s.title, color = Color.White, fontSize = 13.sp, fontWeight = FontWeight.Medium, maxLines = 2, overflow = TextOverflow.Ellipsis)
                        if (s.meta.isNotEmpty()) Text(s.meta, color = Color(0xFFDDDDDD), fontSize = 11.sp, maxLines = 1)
                    }
                }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FeedList(
    state: FeedState,
    compact: Boolean = false,
    filter: (Item) -> Boolean = { true },
    header: (LazyListScope.() -> Unit)? = null,
    empty: @Composable () -> Unit = { Text("Nothing here", Modifier.padding(24.dp)) },
) {
    LaunchedEffect(state) { if (!state.started) state.load() }
    val list = rememberLazyListState()
    val nearEnd by remember {
        derivedStateOf {
            val l = list.layoutInfo
            l.totalItemsCount > 0 && (l.visibleItemsInfo.lastOrNull()?.index ?: 0) >= l.totalItemsCount - 4
        }
    }
    LaunchedEffect(nearEnd, state.items.size) { if (nearEnd && !state.end && state.error == null) state.load() }
    val miniPad = 8.dp
    val all = state.items.filter(filter)
    val shortsOnly = all.isNotEmpty() && all.all { it.kind == Kind.SHORT }
    val shorts = if (shortsOnly) emptyList() else all.filter { it.kind == Kind.SHORT }
    val rest = if (shortsOnly) all else all.filter { it.kind != Kind.SHORT }
    PullToRefreshBox(isRefreshing = state.loading && state.items.isNotEmpty() && !state.end && false,
        onRefresh = { state.load(refresh = true) }, modifier = Modifier.fillMaxSize()) {
        LazyColumn(state = list, modifier = Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = miniPad)) {
            header?.invoke(this)
            itemsIndexed(rest, key = { _, it -> it.kind.name + it.id }) { idx, v ->
                when {
                    v.kind == Kind.CHANNEL -> ChannelRow(v)
                    v.kind == Kind.PLAYLIST -> CompactCard(v) { Nav.push(Route.ListPage(v.title, if (v.id.startsWith("VL")) v.id else "VL" + v.id)) }
                    compact -> CompactCard(v)
                    else -> VideoCard(v, prefetch = idx < 3)
                }
                if (idx == 1 && shorts.isNotEmpty() && !compact) ShortsShelf(shorts)
            }
            if (rest.size < 2 && shorts.isNotEmpty() && !compact) item { ShortsShelf(shorts) }
            if (state.loading) item {
                Box(Modifier.fillMaxWidth().padding(24.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator(Modifier.size(28.dp), strokeWidth = 3.dp)
                }
            }
            state.error?.let { e ->
                item {
                    Column(Modifier.fillMaxWidth().padding(24.dp), horizontalAlignment = Alignment.CenterHorizontally) {
                        Text(e, color = MaterialTheme.colorScheme.onSurfaceVariant, fontSize = 13.sp)
                        TextButton(onClick = { state.load() }) { Text("Retry") }
                    }
                }
            }
            if (!state.loading && state.started && state.items.isEmpty() && state.error == null) item { empty() }
        }
    }
}

@Composable
fun SignInPrompt(text: String) {
    val ctx = LocalContext.current
    Column(Modifier.fillMaxWidth().padding(32.dp), horizontalAlignment = Alignment.CenterHorizontally) {
        Icon(Icons.Filled.AccountCircle, null, Modifier.size(72.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(12.dp))
        Text(text, fontSize = 15.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
        Spacer(Modifier.height(16.dp))
        OutlinedButton(onClick = { ctx.startActivity(Intent(ctx, LoginActivity::class.java)) }) { Text("Sign in") }
    }
}
