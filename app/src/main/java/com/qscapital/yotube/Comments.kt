package com.qscapital.yotube

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.Send
import androidx.compose.material.icons.filled.Close
import androidx.compose.material.icons.filled.ThumbUp
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject

data class Comment(
    val id: String, val author: String, val avatar: String?, val text: String, val time: String,
    val likes: String, val replies: Int, val repliesToken: String?,
    val like: String?, val unlike: String?, val dislike: String?, val undislike: String?,
    val replyParams: String?, val liked: Boolean,
)

data class CommentPage(
    val items: List<Comment>, val cont: String?, val sorts: List<Pair<String, String>>,
    val createParams: String?, val count: String?,
)

/** Comments through the YouTube account API: read, sort, post, reply, like / dislike. */
object Comments {
    private val firstPages = HashMap<String, CommentPage>()

    fun first(videoId: String): CommentPage {
        synchronized(firstPages) { firstPages[videoId] }?.let { return it }
        val j = YT.post("next", JSONObject().put("videoId", videoId))
        var token: String? = null
        fun scan(x: Any?) {
            if (token != null) return
            when (x) {
                is JSONObject -> {
                    val isComments = x.optString("sectionIdentifier") == "comment-item-section" ||
                        x.optString("panelIdentifier").contains("comments") || x.optString("targetId").contains("comments")
                    if (isComments) YT.find(x, "continuationCommand")?.optString("token")?.takeIf { it.isNotEmpty() }?.let { token = it; return }
                    val ks = x.keys(); while (ks.hasNext()) scan(x.opt(ks.next()))
                }
                is JSONArray -> for (i in 0 until x.length()) scan(x.opt(i))
            }
        }
        scan(j)
        val t = token ?: return CommentPage(emptyList(), null, emptyList(), null, null)
        val p = load(t)
        synchronized(firstPages) { firstPages[videoId] = p }
        return p
    }

    fun forget(videoId: String) = synchronized(firstPages) { firstPages.remove(videoId) }

    fun load(token: String): CommentPage = parse(YT.post("next", JSONObject().put("continuation", token)))

    private fun parse(j: JSONObject): CommentPage {
        val ent = HashMap<String, JSONObject>()
        j.optJSONObject("frameworkUpdates")?.optJSONObject("entityBatchUpdate")?.optJSONArray("mutations")?.let { m ->
            for (i in 0 until m.length()) {
                val o = m.optJSONObject(i) ?: continue
                o.optJSONObject("payload")?.let { ent[o.optString("entityKey")] = it }
            }
        }
        val out = mutableListOf<Comment>()
        var cont: String? = null
        fun walk(x: Any?) {
            when (x) {
                is JSONArray -> for (i in 0 until x.length()) walk(x.opt(i))
                is JSONObject -> {
                    val ks = x.keys()
                    while (ks.hasNext()) {
                        val k = ks.next()
                        if (k == "frameworkUpdates") continue
                        val v = x.opt(k); val o = v as? JSONObject
                        when {
                            o != null && k == "commentThreadRenderer" -> {
                                val rt = o.optJSONObject("replies")?.let { YT.find(it, "continuationCommand")?.optString("token") }
                                val vm = YT.find(o, "commentViewModel")?.let { it.optJSONObject("commentViewModel") ?: it }
                                val c = if (vm != null && vm.has("commentKey")) fromVm(vm, ent, rt)
                                        else o.optJSONObject("comment")?.optJSONObject("commentRenderer")?.let { fromOld(it, rt) }
                                c?.let { out += it }
                            }
                            o != null && k == "commentViewModel" && (o.has("commentKey") || o.optJSONObject("commentViewModel")?.has("commentKey") == true) ->
                                fromVm(o.optJSONObject("commentViewModel") ?: o, ent, null)?.let { out += it }
                            o != null && k == "commentRenderer" -> fromOld(o, null)?.let { out += it }
                            o != null && k == "continuationItemRenderer" ->
                                YT.find(o, "continuationCommand")?.optString("token")?.takeIf { it.isNotEmpty() }?.let { cont = it }
                            else -> walk(v)
                        }
                    }
                }
            }
        }
        walk(j)
        val sorts = mutableListOf<Pair<String, String>>()
        YT.find(j, "sortFilterSubMenuRenderer")?.optJSONArray("subMenuItems")?.let { a ->
            for (i in 0 until a.length()) {
                val it = a.optJSONObject(i) ?: continue
                val tok = YT.find(it, "continuationCommand")?.optString("token") ?: continue
                sorts += it.optString("title") to tok
            }
        }
        val count = YT.find(j, "commentsHeaderRenderer")?.let { YT.txt(it.optJSONObject("countText")) }
        return CommentPage(out.distinctBy { it.id }, cont, sorts, YT.str(j, "createCommentParams"), count)
    }

    private fun action(o: JSONObject?) = o?.let { YT.find(it, "performCommentActionEndpoint")?.optString("action")?.ifEmpty { null } }

    private fun fromVm(vm: JSONObject, ent: Map<String, JSONObject>, repliesToken: String?): Comment? {
        val ce = ent[vm.optString("commentKey")]?.optJSONObject("commentEntityPayload") ?: return null
        val props = ce.optJSONObject("properties"); val author = ce.optJSONObject("author"); val tb = ce.optJSONObject("toolbar")
        val surface = ent[vm.optString("toolbarSurfaceKey")]?.optJSONObject("engagementToolbarSurfaceEntityPayload")
        val state = ent[vm.optString("toolbarStateKey")]?.optJSONObject("engagementToolbarStateEntityPayload")
        return Comment(
            id = props?.optString("commentId") ?: vm.optString("commentId"),
            author = author?.optString("displayName") ?: "",
            avatar = author?.optString("avatarThumbnailUrl")?.ifEmpty { null },
            text = props?.optJSONObject("content")?.optString("content") ?: "",
            time = props?.optString("publishedTime") ?: "",
            likes = tb?.optString("likeCountNotliked")?.trim() ?: "",
            replies = tb?.optString("replyCount")?.filter { it.isDigit() }?.toIntOrNull() ?: 0,
            repliesToken = repliesToken,
            like = action(surface?.optJSONObject("likeCommand")), unlike = action(surface?.optJSONObject("unlikeCommand")),
            dislike = action(surface?.optJSONObject("dislikeCommand")), undislike = action(surface?.optJSONObject("undislikeCommand")),
            replyParams = YT.str(surface?.optJSONObject("replyCommand"), "createReplyParams") ?: YT.str(surface, "createReplyParams"),
            liked = state?.optString("likeState") == "TOOLBAR_LIKE_STATE_LIKED",
        )
    }

    private fun fromOld(o: JSONObject, repliesToken: String?): Comment? {
        val id = o.optString("commentId").ifEmpty { return null }
        val bt = o.optJSONObject("actionButtons")
        val likeB = YT.find(bt, "likeButton")?.optJSONObject("toggleButtonRenderer")
        val disB = YT.find(bt, "dislikeButton")?.optJSONObject("toggleButtonRenderer")
        return Comment(id, YT.txt(o.optJSONObject("authorText")), YT.thumb(o.optJSONObject("authorThumbnail")).ifEmpty { null },
            YT.txt(o.optJSONObject("contentText")), YT.txt(o.optJSONObject("publishedTimeText")), YT.txt(o.optJSONObject("voteCount")),
            o.optInt("replyCount", 0), repliesToken,
            action(likeB?.optJSONObject("defaultServiceEndpoint")), action(likeB?.optJSONObject("toggledServiceEndpoint")),
            action(disB?.optJSONObject("defaultServiceEndpoint")), action(disB?.optJSONObject("toggledServiceEndpoint")),
            YT.str(o, "createReplyParams"), likeB?.optBoolean("isToggled") == true)
    }

    fun post(createParams: String, text: String) {
        YT.post("comment/create_comment", JSONObject().put("createCommentParams", createParams).put("commentText", text))
    }

    fun reply(replyParams: String, text: String) {
        YT.post("comment/create_comment_reply", JSONObject().put("createReplyParams", replyParams).put("commentText", text))
    }

    fun act(token: String) {
        YT.post("comment/perform_comment_action", JSONObject().put("actions", JSONArray().put(token)))
    }
}

@Composable
fun CommentsPanel(videoId: String) {
    val ctx = LocalContext.current
    val scope = rememberCoroutineScope()
    var page by remember(videoId) { mutableStateOf<CommentPage?>(null) }
    val list = remember(videoId) { mutableStateListOf<Comment>() }
    var cont by remember(videoId) { mutableStateOf<String?>(null) }
    var loading by remember(videoId) { mutableStateOf(true) }
    var sort by remember(videoId) { mutableIntStateOf(0) }
    var text by remember { mutableStateOf("") }
    var replyTo by remember { mutableStateOf<Comment?>(null) }
    val replies = remember(videoId) { mutableStateMapOf<String, List<Comment>>() }

    fun loadFirst(token: String?) {
        loading = true
        scope.launch {
            val p = withContext(Dispatchers.IO) { runCatching { if (token == null) Comments.first(videoId) else Comments.load(token) }.getOrNull() }
            if (token == null || page == null) page = p
            list.clear(); p?.let { list.addAll(it.items); cont = it.cont }
            loading = false
        }
    }
    LaunchedEffect(videoId) { loadFirst(null) }

    val state = rememberLazyListState()
    val nearEnd by remember { derivedStateOf { (state.layoutInfo.visibleItemsInfo.lastOrNull()?.index ?: 0) >= state.layoutInfo.totalItemsCount - 3 } }
    LaunchedEffect(nearEnd, cont) {
        val c = cont
        if (nearEnd && c != null && !loading) {
            loading = true
            val p = withContext(Dispatchers.IO) { runCatching { Comments.load(c) }.getOrNull() }
            cont = p?.cont; p?.let { pg -> list.addAll(pg.items.filter { n -> list.none { it.id == n.id } }) }
            loading = false
        }
    }

    Column(Modifier.fillMaxHeight(0.88f).imePadding()) {
        Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Text("Comments", fontSize = 17.sp, fontWeight = FontWeight.Bold)
            page?.count?.let { Text("  $it", fontSize = 14.sp, color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        val sorts = page?.sorts ?: emptyList()
        if (sorts.isNotEmpty()) Row(Modifier.padding(horizontal = 16.dp, vertical = 6.dp), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            sorts.forEachIndexed { i, (label, tok) -> Chip(label, sort == i) { if (sort != i) { sort = i; loadFirst(tok) } } }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        LazyColumn(Modifier.weight(1f), state = state) {
            items(list, key = { it.id }) { c ->
                CommentRow(c, onReply = { replyTo = c }) 
                val rs = replies[c.id]
                if (c.replies > 0 && c.repliesToken != null) {
                    if (rs == null) Text("${c.replies} ${if (c.replies == 1) "reply" else "replies"}", color = Color(0xFF3EA6FF), fontSize = 13.sp,
                        fontWeight = FontWeight.Medium, modifier = Modifier.padding(start = 52.dp, bottom = 8.dp).clickable {
                            scope.launch {
                                val p = withContext(Dispatchers.IO) { runCatching { Comments.load(c.repliesToken) }.getOrNull() }
                                replies[c.id] = p?.items ?: emptyList()
                            }
                        }.padding(vertical = 4.dp))
                    else rs.forEach { r -> Box(Modifier.padding(start = 40.dp)) { CommentRow(r, small = true, onReply = { replyTo = r }) } }
                }
            }
            if (loading) item { Box(Modifier.fillMaxWidth().padding(20.dp), contentAlignment = Alignment.Center) { CircularProgressIndicator(Modifier.size(26.dp), strokeWidth = 2.dp) } }
            if (!loading && list.isEmpty()) item { Text("No comments yet", Modifier.padding(20.dp), color = MaterialTheme.colorScheme.onSurfaceVariant) }
        }
        HorizontalDivider(color = MaterialTheme.colorScheme.outlineVariant)
        replyTo?.let { r ->
            Row(Modifier.fillMaxWidth().padding(start = 16.dp, end = 4.dp), verticalAlignment = Alignment.CenterVertically) {
                Text("Replying to ${r.author}", fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.weight(1f))
                IconButton(onClick = { replyTo = null }, Modifier.size(32.dp)) { Icon(Icons.Filled.Close, "Cancel reply", Modifier.size(16.dp)) }
            }
        }
        Row(Modifier.fillMaxWidth().padding(horizontal = 12.dp, vertical = 8.dp), verticalAlignment = Alignment.CenterVertically) {
            Avatar(Ui.account?.second, 28.dp)
            TextField(value = text, onValueChange = { text = it },
                placeholder = { Text(if (replyTo != null) "Add a reply..." else "Add a comment...", fontSize = 14.sp) },
                textStyle = LocalTextStyle.current.copy(fontSize = 14.sp), maxLines = 4,
                colors = TextFieldDefaults.colors(focusedContainerColor = Color.Transparent, unfocusedContainerColor = Color.Transparent,
                    focusedIndicatorColor = Color.Transparent, unfocusedIndicatorColor = Color.Transparent, cursorColor = Accent),
                modifier = Modifier.weight(1f))
            IconButton(enabled = text.isNotBlank(), onClick = {
                val msg = text.trim(); val r = replyTo
                if (!YT.signedIn) { toast(ctx, "Sign in first (You tab)"); return@IconButton }
                val params = if (r != null) r.replyParams else page?.createParams
                if (params == null) { toast(ctx, if (r != null) "Replies are off here" else "Comments are turned off"); return@IconButton }
                text = ""; replyTo = null
                val mine = Comment("local-${System.currentTimeMillis()}", Ui.account?.third?.ifEmpty { null } ?: Ui.account?.first ?: "You",
                    Ui.account?.second, msg, "just now", "", 0, null, null, null, null, null, null, false)
                if (r != null) replies[r.id] = (replies[r.id] ?: emptyList()) + mine else list.add(0, mine)
                ioAction(ctx, if (r != null) "Reply posted" else "Comment posted") {
                    if (r != null) Comments.reply(params, msg) else Comments.post(params, msg)
                    Comments.forget(videoId)
                }
            }) { Icon(Icons.AutoMirrored.Filled.Send, "Post", tint = if (text.isNotBlank()) Accent else MaterialTheme.colorScheme.onSurfaceVariant) }
        }
    }
}

@Composable
private fun CommentRow(c: Comment, small: Boolean = false, onReply: () -> Unit) {
    val ctx = LocalContext.current
    var liked by remember(c.id) { mutableStateOf(c.liked) }
    var disliked by remember(c.id) { mutableStateOf(false) }
    val base = c.likes.filter { it.isDigit() }.toIntOrNull()
    Row(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 10.dp)) {
        Avatar(c.avatar, if (small) 24.dp else 30.dp)
        Column(Modifier.padding(start = 10.dp).weight(1f)) {
            Text(listOf(c.author, c.time).filter { it.isNotEmpty() }.joinToString(" · "), fontSize = 12.sp,
                color = MaterialTheme.colorScheme.onSurfaceVariant)
            Text(c.text, fontSize = 14.sp, lineHeight = 19.sp, modifier = Modifier.padding(top = 2.dp))
            Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(top = 2.dp)) {
                IconButton(onClick = {
                    val on = !liked
                    val tok = if (on) c.like else c.unlike
                    if (YT.signedIn && tok != null) { liked = on; if (on) disliked = false }
                    if (tok == null) toast(ctx, "Sign in first (You tab)") else ioAction(ctx, if (on) "Liked" else "Like removed") { Comments.act(tok) }
                }, Modifier.size(34.dp)) { Icon(Icons.Filled.ThumbUp, "Like", Modifier.size(16.dp), tint = if (liked) Accent else MaterialTheme.colorScheme.onSurface) }
                val shown = when { base != null -> (base + if (liked && !c.liked) 1 else 0).toString(); else -> c.likes }
                if (shown.isNotEmpty() && shown != "0") Text(shown, fontSize = 12.sp, color = MaterialTheme.colorScheme.onSurfaceVariant)
                IconButton(onClick = {
                    val on = !disliked
                    val tok = if (on) c.dislike else c.undislike
                    if (YT.signedIn && tok != null) { disliked = on; if (on) liked = false }
                    if (tok == null) toast(ctx, "Sign in first (You tab)") else ioAction(ctx, if (on) "Disliked" else "Dislike removed") { Comments.act(tok) }
                }, Modifier.padding(start = 8.dp).size(34.dp)) { Icon(Ic.ThumbDown, "Dislike", Modifier.size(16.dp), tint = if (disliked) Accent else MaterialTheme.colorScheme.onSurface) }
                IconButton(onClick = onReply, Modifier.padding(start = 8.dp).size(34.dp)) { Icon(Ic.Comment, "Reply", Modifier.size(16.dp)) }
            }
        }
    }
}
