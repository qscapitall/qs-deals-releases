package com.qscapital.ytplus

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
fun HomeScreen() {
    val v = Ui.accountVersion
    Column(Modifier.fillMaxSize()) {
        MainTopBar()
        FeedList(Feeds.get("home$v") { c -> if (c == null) YT.browse("FEwhat_to_watch") else YT.browse("", cont = c) },
            empty = { if (!YT.signedIn) SignInPrompt("Sign in to see videos picked for you") else Text("Nothing here yet", Modifier.padding(24.dp)) })
    }
}

@Composable
fun SubsScreen() {
    val v = Ui.accountVersion
    Column(Modifier.fillMaxSize()) {
        MainTopBar()
        if (!YT.signedIn) SignInPrompt("Sign in to see your subscriptions")
        else FeedList(Feeds.get("subs$v") { c -> if (c == null) YT.browse("FEsubscriptions") else YT.browse("", cont = c) })
    }
}

@Composable
fun YouScreen() {
    val ctx = LocalContext.current
    val v = Ui.accountVersion
    var qOpen by remember { mutableStateOf(false) }
    Column(Modifier.fillMaxSize()) {
        MainTopBar()
        if (!YT.signedIn) { SignInPrompt("Sign in to see your history, playlists and likes"); return@Column }
        val hist = Feeds.get("hist$v") { c -> if (c == null) YT.browse("FEhistory") else YT.browse("", cont = c) }
        val pls = Feeds.get("pls$v") { c -> if (c == null) YT.browse("FEplaylist_aggregation") else YT.browse("", cont = c) }
        LaunchedEffect(hist, pls) { if (!hist.started) hist.load(); if (!pls.started) pls.load() }
        LazyColumn(Modifier.fillMaxSize(), contentPadding = PaddingValues(bottom = 72.dp)) {
            item {
                Row(Modifier.padding(16.dp), verticalAlignment = Alignment.CenterVertically) {
                    Avatar(Ui.account?.second, 64.dp)
                    Column(Modifier.padding(start = 14.dp)) {
                        Text(Ui.account?.first ?: "Your account", fontSize = 22.sp, fontWeight = FontWeight.Bold)
                        Text("Signed in", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    }
                }
            }
            item { SectionHeader("History") { Nav.push(Route.ListPage("History", "FEhistory")) } }
            item {
                LazyRow(contentPadding = PaddingValues(horizontal = 12.dp), horizontalArrangement = Arrangement.spacedBy(10.dp)) {
                    items(hist.items.filter { it.kind != Kind.CHANNEL }.take(20), key = { it.kind.name + it.id }) { h ->
                        Column(Modifier.width(150.dp).clickable { Player.open(h) }) {
                            Box(Modifier.fillMaxWidth().aspectRatio(16f / 9f).clip(RoundedCornerShape(8.dp))
                                .background(MaterialTheme.colorScheme.surfaceVariant)) {
                                AsyncImage(h.thumb, null, contentScale = ContentScale.Crop, modifier = Modifier.fillMaxSize())
                                h.duration?.let { Badge(it, Modifier.align(Alignment.BottomEnd).padding(4.dp)) }
                            }
                            Text(h.title, fontSize = 13.sp, maxLines = 2, overflow = TextOverflow.Ellipsis, modifier = Modifier.padding(top = 6.dp))
                            Text(h.channel, fontSize = 11.sp, maxLines = 1, color = MaterialTheme.colorScheme.onSurfaceVariant)
                        }
                    }
                }
            }
            item { Spacer(Modifier.height(12.dp)) }
            item { MenuRow(Ic.History, "History") { Nav.push(Route.ListPage("History", "FEhistory")) } }
            item { MenuRow(Ic.WatchLater, "Watch later") { Nav.push(Route.ListPage("Watch later", "VLWL")) } }
            item { MenuRow(Icons.Filled.ThumbUp, "Liked videos") { Nav.push(Route.ListPage("Liked videos", "VLLL")) } }
            item { SectionHeader("Playlists", null) }
            items(pls.items.filter { it.kind == Kind.PLAYLIST }, key = { it.id }) { p ->
                CompactCard(p) { Nav.push(Route.ListPage(p.title, if (p.id.startsWith("VL")) p.id else "VL" + p.id)) }
            }
            item { HorizontalDivider(Modifier.padding(vertical = 8.dp), color = MaterialTheme.colorScheme.outlineVariant) }
            item { MenuRow(Ic.Tune, "Video quality: ${Player.quality}p") { qOpen = true } }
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
fun SectionHeader(title: String, onAll: (() -> Unit)?) {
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
    var text by rememberSaveable { mutableStateOf(r.q ?: "") }
    var query by rememberSaveable { mutableStateOf(r.q) }
    var sugg by remember { mutableStateOf(listOf<String>()) }
    val focus = remember { FocusRequester() }
    val kb = LocalSoftwareKeyboardController.current
    fun go(s: String) { if (s.isBlank()) return; text = s; query = s; kb?.hide() }
    Column(Modifier.fillMaxSize()) {
        Row(Modifier.fillMaxWidth().statusBarsPadding().padding(end = 8.dp, top = 4.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            IconButton(onClick = { Nav.stack.removeLastOrNull() }) { Icon(Icons.AutoMirrored.Filled.ArrowBack, "Back") }
            TextField(value = text, onValueChange = { text = it }, singleLine = true,
                placeholder = { Text("Search YouTube") },
                keyboardOptions = KeyboardOptions(imeAction = ImeAction.Search),
                keyboardActions = KeyboardActions(onSearch = { go(text) }),
                shape = RoundedCornerShape(24.dp),
                colors = TextFieldDefaults.colors(
                    focusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    unfocusedContainerColor = MaterialTheme.colorScheme.surfaceVariant,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent),
                modifier = Modifier.weight(1f).heightIn(min = 48.dp).focusRequester(focus))
        }
        val q = query
        if (q == null || text != q) {
            LaunchedEffect(text) {
                delay(120)
                sugg = withContext(Dispatchers.IO) { runCatching { YT.suggestions(text) }.getOrDefault(emptyList()) }
            }
            LazyColumn(Modifier.fillMaxSize()) {
                items(sugg) { s ->
                    Row(Modifier.fillMaxWidth().clickable { go(s) }.padding(horizontal = 16.dp, vertical = 12.dp),
                        verticalAlignment = Alignment.CenterVertically) {
                        Icon(Icons.Filled.Search, null, Modifier.size(20.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                        Spacer(Modifier.width(18.dp))
                        Text(s, fontSize = 15.sp, maxLines = 1, overflow = TextOverflow.Ellipsis)
                    }
                }
            }
        } else {
            FeedList(Feeds.get("search:$q") { c -> YT.search(q, c) })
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
fun SubscribeButton(channelId: String?, modifier: Modifier = Modifier) {
    val ctx = LocalContext.current
    var subbed by remember(channelId) { mutableStateOf(false) }
    Button(onClick = {
        if (channelId == null) return@Button
        val on = !subbed
        if (YT.signedIn) subbed = on
        ioAction(ctx, if (on) "Subscribed" else "Unsubscribed") { YT.subscribe(channelId, on) }
    }, modifier = modifier.height(36.dp), contentPadding = PaddingValues(horizontal = 16.dp),
        colors = if (subbed) ButtonDefaults.buttonColors(MaterialTheme.colorScheme.surfaceVariant, MaterialTheme.colorScheme.onSurface)
        else ButtonDefaults.buttonColors(MaterialTheme.colorScheme.onSurface, MaterialTheme.colorScheme.surface)) {
        Text(if (subbed) "Subscribed" else "Subscribe", fontSize = 14.sp, fontWeight = FontWeight.Medium)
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

