package com.qscapital.yotube

import android.content.Intent
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyRow
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.Search
import androidx.compose.material.icons.filled.Check
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import coil3.compose.AsyncImage
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

@Composable
fun Chip(text: String, selected: Boolean, onClick: () -> Unit) {
    Box(Modifier.height(32.dp).clip(RoundedCornerShape(8.dp))
        .background(if (selected) MaterialTheme.colorScheme.onSurface else MaterialTheme.colorScheme.surfaceVariant)
        .clickable(onClick = onClick).padding(horizontal = 12.dp), contentAlignment = Alignment.Center) {
        Text(text, fontSize = 14.sp, fontWeight = FontWeight.Medium,
            color = if (selected) MaterialTheme.colorScheme.surface else MaterialTheme.colorScheme.onSurface)
    }
}

@Composable
fun HomeScreen() {
    val v = Ui.accountVersion
    var chip by rememberSaveable { mutableStateOf<String?>(null) } // continuation token of the chosen topic
    val home = Feeds.get("home$v") { c -> if (c == null) YT.browse("FEwhat_to_watch") else YT.browse("", cont = c) }
    var chips by remember(v) { mutableStateOf(listOf<Pair<String, String>>()) }
    LaunchedEffect(v) {
        if (chips.isEmpty()) chips = withContext(Dispatchers.IO) {
            runCatching { YT.parse(YT.post("browse", org.json.JSONObject().put("browseId", "FEwhat_to_watch"))).chips }.getOrDefault(emptyList())
        }
    }
    Column(Modifier.fillMaxSize()) {
        MainTopBar()
        if (chips.isNotEmpty()) LazyRow(contentPadding = PaddingValues(start = 12.dp, end = 12.dp, top = 4.dp, bottom = 10.dp),
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            item {
                Box(Modifier.size(44.dp, 32.dp).clip(RoundedCornerShape(8.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
                    .clickable { Nav.push(Route.Search(null)) }, contentAlignment = Alignment.Center) { Icon(Ic.Explore, "Explore", Modifier.size(20.dp)) }
            }
            item { Chip("All", chip == null) { chip = null } }
            items(chips, key = { it.first }) { (t, tok) -> Chip(t, chip == tok) { chip = tok } }
        }
        val c = chip
        val st = if (c == null) home else Feeds.get("chip:$c") { cont -> YT.browse("", cont = cont ?: c) }
        FeedList(st, empty = { if (!YT.signedIn) SignInPrompt("Sign in to see videos picked for you") else Text("Nothing here yet", Modifier.padding(24.dp)) })
    }
}

@Composable
fun SubsScreen() {
    val v = Ui.accountVersion
    var filter by rememberSaveable { mutableStateOf("All") }
    Column(Modifier.fillMaxSize()) {
        MainTopBar()
        if (!YT.signedIn) { SignInPrompt("Sign in to see your subscriptions"); return@Column }
        val chans = Feeds.get("chans$v") { c -> if (c == null) YT.browse("FEchannels") else YT.browse("", cont = c) }
        LaunchedEffect(chans) { if (!chans.started) chans.load() }
        val feed = Feeds.get("subs$v") { c -> if (c == null) YT.browse("FEsubscriptions") else YT.browse("", cont = c) }
        FeedList(feed, filter = { when (filter) { "Videos" -> it.kind == Kind.VIDEO; "Shorts" -> it.kind == Kind.SHORT; else -> true } },
            header = {
                item {
                    LazyRow(contentPadding = PaddingValues(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(14.dp)) {
                        items(chans.items.filter { it.kind == Kind.CHANNEL }, key = { it.id }) { ch ->
                            Column(Modifier.width(60.dp).clickable { Nav.push(Route.Channel(ch.id)) }, horizontalAlignment = Alignment.CenterHorizontally) {
                                Avatar(ch.thumb, 56.dp)
                                Text(ch.title, fontSize = 11.sp, maxLines = 1, overflow = TextOverflow.Ellipsis,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 4.dp))
                            }
                        }
                    }
                }
                item {
                    Row(Modifier.padding(start = 12.dp, end = 12.dp, bottom = 12.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        listOf("All", "Videos", "Shorts").forEach { f -> Chip(f, filter == f) { filter = f } }
                    }
                }
            })
    }
}

@Composable
fun YouScreen() {
    val ctx = LocalContext.current
    val v = Ui.accountVersion
    var qOpen by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().height(48.dp).padding(horizontal = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Spacer(Modifier.weight(1f))
            IconButton(onClick = { Nav.push(Route.Search(null)) }) { Icon(Icons.Filled.Search, "Search") }
        }
        if (!YT.signedIn) {
            SignInPrompt("Sign in to see your history, playlists and likes")
            MenuRow(Ic.Download, "Downloads") { Nav.push(Route.Downloads) }
            MenuRow(Ic.Download, "Check for updates") { Updater.check(ctx, manual = true) }
            return@Column
        }
        val hist = Feeds.get("hist$v") { c -> if (c == null) YT.browse("FEhistory") else YT.browse("", cont = c) }
        val pls = Feeds.get("pls$v") { c -> if (c == null) YT.browse("FEplaylist_aggregation") else YT.browse("", cont = c) }
        LaunchedEffect(hist, pls) { if (!hist.started) hist.load(); if (!pls.started) pls.load() }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 24.dp)) {
            item {
                Row(Modifier.padding(start = 16.dp, end = 16.dp, top = 4.dp, bottom = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(Ui.account?.second, 72.dp)
                    Column(Modifier.padding(start = 14.dp)) {
                        Text(Ui.account?.first ?: "Your account", fontSize = 24.sp, fontWeight = FontWeight.Bold)
                        Text(listOf(Ui.account?.third ?: "", "View channel ›").filter { it.isNotEmpty() }.joinToString(" · "),
                            fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            item {
                Row(Modifier.padding(start = 16.dp, bottom = 16.dp)) {
                    Row(Modifier.height(32.dp).clip(RoundedCornerShape(16.dp)).background(MaterialTheme.colorScheme.surfaceVariant)
                        .padding(horizontal = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Check, null, Modifier.size(16.dp), tint = Accent)
                        Spacer(Modifier.width(6.dp))
                        Text("Ad-free · Background play", fontSize = 13.sp, fontWeight = FontWeight.Medium)
                    }
                }
            }
            item { SectionHeader("History") { Nav.push(Route.ListPage("History", "FEhistory")) } }
            item { MiniRow(hist.items.filter { it.kind == Kind.VIDEO }) { Player.open(it) } }
            item { SectionHeader("Playlists") { Nav.push(Route.ListPage("Playlists", "FEplaylist_aggregation")) } }
            item {
                MiniRow(pls.items.filter { it.kind == Kind.PLAYLIST }) {
                    Nav.push(Route.ListPage(it.title, if (it.id.startsWith("VL")) it.id else "VL" + it.id))
                }
            }
            item { Spacer(Modifier.height(8.dp)) }
            item { MenuRow(Ic.Download, "Downloads") { Nav.push(Route.Downloads) } }
            item { MenuRow(Ic.WatchLater, "Watch later") { Nav.push(Route.ListPage("Watch later", "VLWL")) } }
            item { MenuRow(Icons.Filled.ThumbUp, "Liked videos") { Nav.push(Route.ListPage("Liked videos", "VLLL")) } }
            item { HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant) }
            item { MenuRow(Ic.Tune, "Default video quality: ${Player.quality}p") { qOpen = true } }
            item { MenuRow(Ic.Autoplay, "Autoplay next video: " + if (Player.autoplay) "On" else "Off") { Player.toggleAutoplay() } }
            item { MenuRow(Ic.Download, "Check for updates") { Updater.check(ctx, manual = true) } }
            item { MenuRow(Icons.AutoMirrored.Filled.ArrowBack, "Sign out") { Ui.setCookie(null) } }
        }
    }
    if (qOpen) AlertDialog(onDismissRequest = { qOpen = false }, confirmButton = {},
        title = { Text("Default quality") },
        text = {
            Column {
                listOf(2160, 1440, 1080, 720, 480, 360, 240, 144).forEach { q ->
                    Text("${q}p", fontSize = 16.sp, fontWeight = if (q == Player.quality) FontWeight.Bold else FontWeight.Normal,
                        modifier = Modifier.fillMaxWidth().clickable { Player.changeQuality(q); qOpen = false }.padding(vertical = 10.dp))
                }
            }
        })
}

@Composable
fun MiniRow(list: List<Item>, onClick: (Item) -> Unit) {
    LazyRow(contentPadding = PaddingValues(horizontal = 16.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        items(list.take(20), key = { it.kind.name + it.id }) { h ->
            Column(Modifier.width(150.dp).clickable { onClick(h) }) {
                Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp))
                    .background(MaterialTheme.colorScheme.surfaceVariant)) {
                    AsyncImage(h.thumb, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                    h.duration?.let { Badge(it, Modifier.align(Alignment.BottomEnd).padding(4.dp)) }
                }
                Text(h.title, fontSize = 13.sp, lineHeight = 17.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                Text(h.channel.ifEmpty { h.meta }, fontSize = 11.sp, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    Spacer(Modifier.height(16.dp))
}

@Composable
fun SectionHeader(title: String, onAll: (() -> Unit)? = null) {
    Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 8.dp, top = 8.dp, bottom = 8.dp), verticalAlignment = Alignment.CenterVertically) {
        Text(title, fontSize = 18.sp, fontWeight = FontWeight.Bold, modifier = Modifier.weight(1f))
        if (onAll != null) OutlinedButton(onClick = onAll, contentPadding = PaddingValues(horizontal = 12.dp, vertical = 0.dp),
            modifier = Modifier.height(32.dp)) { Text("View all", fontSize = 13.sp) }
    }
}

@Composable
fun MenuRow(icon: ImageVector, text: String, onClick: () -> Unit) {
    Row(Modifier.fillMaxWidth().clickable(onClick = onClick).padding(horizontal = 16.dp, vertical = 14.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Icon(icon, null, Modifier.size(24.dp))
        Spacer(Modifier.width(20.dp))
        Text(text, fontSize = 15.sp)
    }
}

@Composable
fun SearchScreen(r: Route.Search) {
    val ctx = LocalContext.current
    var text by rememberSaveable { mutableStateOf(r.q ?: "") }
    var query by rememberSaveable { mutableStateOf(r.q) }
    var filter by rememberSaveable { mutableStateOf<String?>(null) }
    var sugg by remember { mutableStateOf(listOf<String>()) }
    val focus = remember { FocusRequester() }
    val kb = LocalSoftwareKeyboardController.current
    fun go(s: String) { if (s.isBlank()) return; text = s; query = s; Prefs.addRecent(s); kb?.hide() }
    val voice = androidx.activity.compose.rememberLauncherForActivityResult(
        androidx.activity.result.contract.ActivityResultContracts.StartActivityForResult()) { res ->
        res.data?.getStringArrayListExtra(android.speech.RecognizerIntent.EXTRA_RESULTS)?.firstOrNull()?.let { go(it) }
    }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { Nav.stack.removeLastOrNull() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            TextField(value = text, onValueChange = { text = it }, singleLine = true,
                placeholder = { Text("Search YoTube") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { go(text) }),
                shape = RoundedCornerShape(24.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent,
                    cursorColor = Accent),
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).focusRequester(focus))
            Spacer(Modifier.width(6.dp))
            IconButton(onClick = {
                runCatching {
                    voice.launch(Intent(android.speech.RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
                        .putExtra(android.speech.RecognizerIntent.EXTRA_LANGUAGE_MODEL, android.speech.RecognizerIntent.LANGUAGE_MODEL_FREE_FORM))
                }.onFailure { toast(ctx, "Voice search isn't available") }
            }, modifier = Modifier.clip(androidx.compose.foundation.shape.CircleShape).background(MaterialTheme.colorScheme.surfaceVariant)) {
                Icon(Ic.Mic, "Voice search", Modifier.size(20.dp))
            }
        }
        val q = query
        if (q == null || text != q) {
            LaunchedEffect(text) {
                delay(120)
                sugg = if (text.isBlank()) Prefs.recent
                else withContext(Dispatchers.IO) { runCatching { YT.suggestions(text) }.getOrDefault(emptyList()) }
            }
            val recent = Prefs.recent.toSet()
            LazyColumn(Modifier.fillMaxSize()) {
                items(sugg) { s ->
                    Row(Modifier.fillMaxWidth().clickable { go(s) }.padding(start = 16.dp, end = 4.dp, top = 2.dp, bottom = 2.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(if (s in recent) Ic.History else Icons.Filled.Search, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(18.dp))
                        Text(s, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis, modifier = Modifier.weight(1f))
                        IconButton(onClick = { text = s }) { Icon(Ic.Insert, "Use", Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant) }
                    }
                }
            }
        } else {
            Row(Modifier.padding(horizontal = 12.dp, vertical = 8.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                listOf(null to "All", "video" to "Videos", "short" to "Shorts", "channel" to "Channels").forEach { (k, l) -> Chip(l, filter == k) { filter = k } }
            }
            val f = filter
            FeedList(Feeds.get("search:$q:$f") { c -> YT.search(q, c, f) })
        }
    }
    LaunchedEffect(Unit) { if (r.q == null) runCatching { focus.requestFocus() } }
}

object Channels { val headers = mutableStateMapOf<String, ChannelHeader>() }

@Composable
fun ChannelScreen(r: Route.Channel) {
    val st = Feeds.get("ch:${r.id}") { c ->
        if (c == null) { val (h, p) = YT.channel(r.id); Channels.headers[r.id] = h; p }
        else YT.browse("", cont = c)
    }
    val h = Channels.headers[r.id]
    Column(Modifier.fillMaxSize()) {
        BackBar(h?.name ?: "")
        FeedList(st, header = {
            item {
                Column(Modifier.fillMaxWidth()) {
                    h?.banner?.let {
                        AsyncImage(it, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxWidth()
                            .padding(horizontal = 12.dp).aspectRatio(6.2f).clip(RoundedCornerShape(10.dp)))
                    }
                    Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                        Avatar(h?.avatar, 72.dp)
                        Column(Modifier.padding(start = 14.dp).weight(1f)) {
                            Text(h?.name ?: "", fontSize = 22.sp, fontWeight = FontWeight.Bold, maxLines = 2)
                            Text(h?.meta ?: "", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, maxLines = 3)
                        }
                    }
                    SubscribeButton(r.id, Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                    Spacer(Modifier.height(16.dp))
                }
            }
        })
    }
}

@Composable
fun SubscribeButton(channelId: String?, modifier: Modifier = Modifier, compact: Boolean = false) {
    val ctx = LocalContext.current
    var subbed by remember(channelId) { mutableStateOf(false) }
    Button(onClick = {
        if (channelId == null) return@Button
        val on = !subbed
        if (YT.signedIn) subbed = on
        ioAction(ctx, if (on) "Subscribed" else "Unsubscribed") { YT.subscribe(channelId, on) }
    }, modifier = modifier.height(if (compact) 28.dp else 34.dp), contentPadding = PaddingValues(horizontal = if (compact) 10.dp else 14.dp),
        colors = if (subbed) ButtonDefaults.buttonColors(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurface)
        else ButtonDefaults.buttonColors(MaterialTheme.colorScheme.onSurface, MaterialTheme.colorScheme.surface)) {
        Text(if (subbed) "Subscribed" else "Subscribe", fontSize = if (compact) 12.sp else 14.sp, fontWeight = FontWeight.Medium)
    }
}

@Composable
fun ListScreen(r: Route.ListPage) {
    Column(Modifier.fillMaxSize()) {
        BackBar(r.title)
        FeedList(Feeds.get("list:${r.browseId}:${Ui.accountVersion}") { c ->
            if (c == null) YT.browse(r.browseId) else YT.browse("", cont = c)
        }, compact = true)
    }
}

