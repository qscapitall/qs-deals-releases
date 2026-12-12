package com.qscapital.yotube

import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.URLEncoder
import java.security.MessageDigest

enum class Kind { VIDEO, SHORT, PLAYLIST, CHANNEL }

data class Item(
    val kind: Kind, val id: String, val title: String,
    val channel: String = "", val channelId: String? = null, val meta: String = "",
    val thumb: String = "", val avatar: String? = null, val duration: String? = null,
    val notInterested: String? = null,
)

data class PlaylistOption(val id: String, val title: String, val contains: Boolean)

data class Page(val items: List<Item>, val cont: String?, val chips: List<Pair<String, String>> = emptyList())
data class ChannelHeader(val name: String, val avatar: String?, val banner: String?, val meta: String)

/** YouTube account API (the same one youtube.com uses), signed in with the user's cookies. */
object YT {
    private const val BASE = "https://www.youtube.com"
    @Volatile var cookie: String? = null
    private var clientVersion = "2.20261201.00.00"
    private var visitor: String? = null
    @Volatile private var inited = false
    val signedIn get() = cookie?.contains("SAPISID") == true

    fun reset() { inited = false; visitor = null }

    private fun get(url: String): String {
        val b = okhttp3.Request.Builder().url(url).header("User-Agent", Net.UA)
        cookie?.let { b.header("Cookie", it) }
        Net.http.newCall(b.build()).execute().use { return it.body?.string() ?: "" }
    }

    @Synchronized private fun ensureInit() {
        if (inited) return
        runCatching {
            val html = get("$BASE/?hl=en&gl=US")
            Regex("\"INNERTUBE_CLIENT_VERSION\":\"([^\"]+)\"").find(html)?.let { clientVersion = it.groupValues[1] }
            Regex("\"VISITOR_DATA\":\"([^\"]+)\"").find(html)?.let { visitor = it.groupValues[1] }
        }
        inited = true
    }

    private fun sha1(s: String) = MessageDigest.getInstance("SHA-1").digest(s.toByteArray())
        .joinToString("") { "%02x".format(it) }

    private fun authHeader(): String? {
        val c = cookie ?: return null
        val map = c.split(";").mapNotNull {
            val i = it.indexOf('='); if (i < 0) null else it.substring(0, i).trim() to it.substring(i + 1).trim()
        }.toMap()
        val ts = System.currentTimeMillis() / 1000
        val parts = mutableListOf<String>()
        map["SAPISID"]?.let { parts += "SAPISIDHASH ${ts}_${sha1("$ts $it $BASE")}" }
        map["__Secure-1PAPISID"]?.let { parts += "SAPISID1PHASH ${ts}_${sha1("$ts $it $BASE")}" }
        map["__Secure-3PAPISID"]?.let { parts += "SAPISID3PHASH ${ts}_${sha1("$ts $it $BASE")}" }
        return parts.joinToString(" ").ifEmpty { null }
    }

    fun post(ep: String, body: JSONObject): JSONObject {
        ensureInit()
        val client = JSONObject().put("clientName", "WEB").put("clientVersion", clientVersion)
            .put("hl", "en").put("gl", "US")
        visitor?.let { client.put("visitorData", it) }
        body.put("context", JSONObject().put("client", client))
        val b = okhttp3.Request.Builder().url("$BASE/youtubei/v1/$ep?prettyPrint=false")
            .post(body.toString().toRequestBody("application/json".toMediaType()))
            .header("User-Agent", Net.UA).header("Origin", BASE).header("X-Origin", BASE)
            .header("Referer", "$BASE/").header("X-Youtube-Client-Name", "1")
            .header("X-Youtube-Client-Version", clientVersion)
        cookie?.let { b.header("Cookie", it); b.header("X-Goog-AuthUser", "0") }
        authHeader()?.let { b.header("Authorization", it) }
        visitor?.let { b.header("X-Goog-Visitor-Id", it) }
        Net.http.newCall(b.build()).execute().use { r ->
            val s = r.body?.string() ?: "{}"
            if (!r.isSuccessful) throw IOException("YouTube error ${r.code}")
            return JSONObject(s)
        }
    }

    fun browse(id: String, params: String? = null, cont: String? = null): Page = parse(browseRaw(id, params, cont))

    private fun browseRaw(id: String, params: String? = null, cont: String? = null): JSONObject {
        val b = JSONObject()
        if (cont != null) b.put("continuation", cont) else { b.put("browseId", id); params?.let { b.put("params", it) } }
        return post("browse", b)
    }

    /** filter: null=all, "video", "short", "channel" */
    fun search(q: String, cont: String? = null, filter: String? = null): Page {
        val b = JSONObject()
        if (cont != null) b.put("continuation", cont) else {
            b.put("query", q)
            when (filter) { "video" -> b.put("params", "EgIQAQ=="); "short" -> b.put("params", "EgIQCQ=="); "channel" -> b.put("params", "EgIQAg==") }
        }
        return parse(post("search", b))
    }

    fun channel(id: String): Pair<ChannelHeader, Page> {
        var j = browseRaw(id, "EgZ2aWRlb3PyBgQKAjoA") // Videos tab
        var page = parse(j)
        if (page.items.isEmpty()) { j = browseRaw(id); page = parse(j) }
        val md = find(j, "channelMetadataRenderer")
        val ph = find(j, "pageHeaderViewModel")
        val name = md?.optString("title")?.ifEmpty { null }
            ?: ph?.let { find(it, "dynamicTextViewModel")?.optJSONObject("text")?.optString("content") } ?: ""
        val avatar = md?.optJSONObject("avatar")?.let { thumb(it) }?.ifEmpty { null }
            ?: ph?.let { find(it, "avatarViewModel")?.optJSONObject("image")?.let { i -> thumb(i) } }
        val banner = ph?.let { find(it, "imageBannerViewModel")?.optJSONObject("image")?.let { i -> thumb(i) } }
        val meta = ph?.optJSONObject("metadata")?.let { contents(it) }?.joinToString(" · ") ?: ""
        return ChannelHeader(name, avatar, banner?.ifEmpty { null }, meta) to page
    }

    fun subscribe(channelId: String, on: Boolean) {
        post(if (on) "subscription/subscribe" else "subscription/unsubscribe",
            JSONObject().put("channelIds", JSONArray().put(channelId)))
    }

    fun like(videoId: String, action: String) { // "like", "dislike", "removelike"
        post("like/$action", JSONObject().put("target", JSONObject().put("videoId", videoId)))
    }

    fun watchLater(videoId: String) {
        post("browse/edit_playlist", JSONObject().put("playlistId", "WL").put("actions",
            JSONArray().put(JSONObject().put("addedVideoId", videoId).put("action", "ACTION_ADD_VIDEO"))))
    }

    private fun isAd(o: JSONObject): Boolean {
        val t = o.toString()
        return t.contains("\"Sponsored\"") || t.contains("\"Ad\"") || t.contains("AD_BADGE") || t.contains("adSlot") || t.contains("\"isAd\":true")
    }

    private fun notInterestedToken(o: Any?): String? {
        when (o) {
            is JSONObject -> {
                val label = txt(o.optJSONObject("text")).ifEmpty { o.optJSONObject("title")?.optString("content") ?: "" }
                if (label.equals("Not interested", true)) str(o, "feedbackToken")?.let { return it }
                val ks = o.keys(); while (ks.hasNext()) { val r = notInterestedToken(o.opt(ks.next())); if (r != null) return r }
            }
            is JSONArray -> for (i in 0 until o.length()) { val r = notInterestedToken(o.opt(i)); if (r != null) return r }
        }
        return null
    }

    fun notInterested(token: String) {
        post("feedback", JSONObject().put("feedbackTokens", JSONArray().put(token))
            .put("isFeedbackTokenUnencrypted", false).put("shouldMerge", false))
    }

    /** Your playlists, and whether this video is already in each. */
    fun playlistsFor(videoId: String): List<PlaylistOption> {
        val j = post("playlist/get_add_to_playlist", JSONObject().put("videoIds", JSONArray().put(videoId)).put("excludeWatchLater", false))
        val out = mutableListOf<PlaylistOption>()
        fun walk(x: Any?) {
            when (x) {
                is JSONObject -> {
                    x.optJSONObject("playlistAddToOptionRenderer")?.let { r ->
                        out += PlaylistOption(r.optString("playlistId"), txt(r.optJSONObject("title")), r.optString("containsSelectedVideos") == "ALL")
                    }
                    val ks = x.keys(); while (ks.hasNext()) { val k = ks.next(); if (k != "playlistAddToOptionRenderer") walk(x.opt(k)) }
                }
                is JSONArray -> for (i in 0 until x.length()) walk(x.opt(i))
            }
        }
        walk(j)
        if (out.isEmpty()) {
            out += PlaylistOption("WL", "Watch later", false)
            browse("FEplaylist_aggregation").items.filter { it.kind == Kind.PLAYLIST }
                .forEach { out += PlaylistOption(it.id.removePrefix("VL"), it.title, false) }
        }
        return out.filter { it.id.isNotEmpty() }.distinctBy { it.id }
    }

    fun setInPlaylist(playlistId: String, videoId: String, add: Boolean) {
        val a = if (add) JSONObject().put("addedVideoId", videoId).put("action", "ACTION_ADD_VIDEO")
                else JSONObject().put("removedVideoId", videoId).put("action", "ACTION_REMOVE_VIDEO_BY_VIDEO_ID")
        post("browse/edit_playlist", JSONObject().put("playlistId", playlistId).put("actions", JSONArray().put(a)))
    }

    /** privacy: PRIVATE, UNLISTED or PUBLIC */
    fun createPlaylist(title: String, privacy: String, videoId: String) {
        post("playlist/create", JSONObject().put("title", title).put("privacyStatus", privacy).put("videoIds", JSONArray().put(videoId)))
    }

    fun account(): Triple<String, String?, String>? {
        val h = find(post("account/account_menu", JSONObject()), "activeAccountHeaderRenderer") ?: return null
        return Triple(txt(h.optJSONObject("accountName")), h.optJSONObject("accountPhoto")?.let { thumb(it) },
            txt(h.optJSONObject("channelHandle")))
    }

    fun suggestions(q: String): List<String> {
        if (q.isBlank()) return emptyList()
        val s = get("https://suggestqueries-clients6.youtube.com/complete/search?client=firefox&ds=yt&hl=en&q=" +
            URLEncoder.encode(q, "UTF-8"))
        val a = JSONArray(s).getJSONArray(1)
        return (0 until a.length()).map { a.getString(it) }
    }

    // ---------- parsing ----------

    private val itemKeys = setOf(
        "videoRenderer", "compactVideoRenderer", "gridVideoRenderer", "playlistVideoRenderer",
        "videoWithContextRenderer", "lockupViewModel", "reelItemRenderer", "shortsLockupViewModel",
        "channelRenderer", "gridChannelRenderer", "gridPlaylistRenderer", "playlistRenderer",
    )
    private val skipKeys = setOf("frameworkUpdates", "responseContext", "topbar", "trackingParams", "microformat",
        // ads and sponsored blocks: never shown
        "adSlotRenderer", "inFeedAdLayoutRenderer", "promotedSparklesWebRenderer", "promotedSparklesTextSearchRenderer",
        "promotedVideoRenderer", "compactPromotedVideoRenderer", "displayAdRenderer", "searchPyvRenderer",
        "adSlotAndLayoutRenderer", "statementBannerRenderer", "brandVideoSingletonRenderer", "brandVideoShelfRenderer",
        "merchandiseShelfRenderer", "movieOfferModuleRenderer", "bannerPromoRenderer", "mealbarPromoRenderer",
        "adBreakServiceRenderer", "playerLegacyDesktopWatchAdsRenderer", "companionSlotRenderer")

    fun parse(j: JSONObject): Page {
        val out = mutableListOf<Item>()
        val seen = HashSet<String>()
        var cont: String? = null
        val chips = mutableListOf<Pair<String, String>>()
        fun walk(x: Any?) {
            when (x) {
                is JSONArray -> for (i in 0 until x.length()) walk(x.opt(i))
                is JSONObject -> {
                    val keys = x.keys()
                    while (keys.hasNext()) {
                        val k = keys.next()
                        if (k in skipKeys) continue
                        val v = x.opt(k)
                        val o = v as? JSONObject
                        if (o != null && k in itemKeys) {
                            val item = runCatching { item(k, o)?.copy(notInterested = notInterestedToken(o)) }.getOrNull()
                            if (item != null && item.id.isNotEmpty() && item.title.isNotBlank() && !isAd(o) &&
                                seen.add(item.kind.name + item.id)) out += item
                        } else if (o != null && k == "chipCloudChipRenderer") {
                            val t = txt(o.optJSONObject("text"))
                            val tok = find(o, "continuationCommand")?.optString("token")
                            if (t.isNotEmpty() && !tok.isNullOrEmpty()) chips += t to tok
                        } else if (o != null && k == "continuationItemRenderer") {
                            find(o, "continuationCommand")?.optString("token")?.takeIf { it.isNotEmpty() }?.let { cont = it }
                        } else walk(v)
                    }
                }
            }
        }
        walk(j)
        return Page(out, cont, chips.distinctBy { it.first })
    }

    private fun item(k: String, o: JSONObject): Item? = when (k) {
        "lockupViewModel" -> lockup(o)
        "reelItemRenderer" -> Item(Kind.SHORT, o.optString("videoId"), txt(o.optJSONObject("headline")),
            meta = txt(o.optJSONObject("viewCountText")), thumb = thumb(o.optJSONObject("thumbnail")))
        "shortsLockupViewModel" -> {
            val id = find(o, "reelWatchEndpoint")?.optString("videoId")?.ifEmpty { null }
                ?: o.optString("entityId").removePrefix("shorts-shelf-item-")
            Item(Kind.SHORT, id, find(o, "primaryText")?.optString("content") ?: "",
                meta = find(o, "secondaryText")?.optString("content") ?: "",
                thumb = firstSources(o.optJSONObject("thumbnail") ?: o).ifEmpty { ytThumb(id) })
        }
        "channelRenderer", "gridChannelRenderer" -> {
            val id = o.optString("channelId")
            Item(Kind.CHANNEL, id, txt(o.optJSONObject("title")), channelId = id,
                meta = listOf(txt(o.optJSONObject("subscriberCountText")), txt(o.optJSONObject("videoCountText")))
                    .filter { it.isNotEmpty() }.joinToString(" · "),
                thumb = thumb(o.optJSONObject("thumbnail")))
        }
        "gridPlaylistRenderer", "playlistRenderer" -> Item(Kind.PLAYLIST, o.optString("playlistId"),
            txt(o.optJSONObject("title")), channel = txt(o.optJSONObject("shortBylineText") ?: o.optJSONObject("longBylineText")),
            meta = txt(o.optJSONObject("videoCountText")).ifEmpty { txt(o.optJSONObject("videoCountShortText")) },
            thumb = firstThumb(o))
        else -> video(o)
    }

    private fun video(o: JSONObject): Item? {
        val id = o.optString("videoId"); if (id.isEmpty()) return null
        val title = txt(o.optJSONObject("title")).ifEmpty { txt(o.optJSONObject("headline")) }
        val owner = o.optJSONObject("ownerText") ?: o.optJSONObject("longBylineText") ?: o.optJSONObject("shortBylineText")
        val chId = owner?.let { find(it, "browseEndpoint")?.optString("browseId") }
        val views = txt(o.optJSONObject("shortViewCountText")).ifEmpty { txt(o.optJSONObject("viewCountText")) }
        val meta = listOf(views, txt(o.optJSONObject("publishedTimeText"))).filter { it.isNotEmpty() }
            .joinToString(" · ").ifEmpty { txt(o.optJSONObject("videoInfo")) }
        val dur = txt(o.optJSONObject("lengthText")).ifEmpty {
            find(o, "thumbnailOverlayTimeStatusRenderer")?.let { txt(it.optJSONObject("text")) } ?: ""
        }
        val avatar = find(o, "channelThumbnailWithLinkRenderer")?.let { thumb(it.optJSONObject("thumbnail")) }
            ?: thumb(o.optJSONObject("channelThumbnail"))
        val short = find(o, "reelWatchEndpoint") != null
        return Item(if (short) Kind.SHORT else Kind.VIDEO, id, title, txt(owner), chId, meta,
            thumb(o.optJSONObject("thumbnail")).ifEmpty { ytThumb(id) }, avatar.ifEmpty { null }, dur.ifEmpty { null })
    }

    private fun lockup(o: JSONObject): Item? {
        val id = o.optString("contentId"); if (id.isEmpty()) return null
        val type = o.optString("contentType")
        val md = o.optJSONObject("metadata")?.optJSONObject("lockupMetadataViewModel")
        val title = md?.optJSONObject("title")?.optString("content") ?: ""
        val rows = md?.optJSONObject("metadata")?.optJSONObject("contentMetadataViewModel")?.optJSONArray("metadataRows")
        val lines = mutableListOf<String>()
        if (rows != null) for (i in 0 until rows.length()) {
            val parts = rows.optJSONObject(i)?.optJSONArray("metadataParts") ?: continue
            val l = (0 until parts.length()).mapNotNull { parts.optJSONObject(it)?.optJSONObject("text")?.optString("content") }
                .filter { it.isNotEmpty() }.joinToString(" · ")
            if (l.isNotEmpty()) lines += l
        }
        val channel = if (lines.size >= 2) lines[0] else ""
        val meta = if (lines.size >= 2) lines.drop(1).joinToString(" · ") else lines.firstOrNull() ?: ""
        val avatar = md?.let { find(it, "avatarViewModel")?.optJSONObject("image")?.let { i -> thumb(i) } }
        val chId = findBrowseId(o)
        val img = firstSources(o.optJSONObject("contentImage") ?: o)
        val badge = find(o, "thumbnailBadgeViewModel")?.optString("text")?.ifEmpty { null }
        val kind = when {
            type.contains("PLAYLIST") || type.contains("PODCAST") -> Kind.PLAYLIST
            type.contains("CHANNEL") -> Kind.CHANNEL
            find(o, "reelWatchEndpoint") != null -> Kind.SHORT
            else -> Kind.VIDEO
        }
        return Item(kind, id, title, channel, chId, meta,
            img.ifEmpty { if (kind == Kind.VIDEO) ytThumb(id) else "" }, avatar?.ifEmpty { null }, badge)
    }

    // ---------- json helpers ----------

    fun txt(o: JSONObject?): String {
        if (o == null) return ""
        o.optString("simpleText").let { if (it.isNotEmpty()) return it }
        o.optJSONArray("runs")?.let { r -> return (0 until r.length()).joinToString("") { r.optJSONObject(it)?.optString("text") ?: "" } }
        return o.optString("content")
    }

    private fun fix(u: String) = if (u.startsWith("//")) "https:$u" else u

    fun thumb(o: JSONObject?): String {
        val a = o?.optJSONArray("thumbnails") ?: o?.optJSONArray("sources") ?: return ""
        if (a.length() == 0) return ""
        return fix(a.optJSONObject(a.length() - 1)?.optString("url") ?: "")
    }

    private fun firstSources(o: Any?): String {
        when (o) {
            is JSONObject -> {
                o.optJSONArray("sources")?.let { if (it.length() > 0) return thumb(o) }
                val ks = o.keys(); while (ks.hasNext()) { val r = firstSources(o.opt(ks.next())); if (r.isNotEmpty()) return r }
            }
            is JSONArray -> for (i in 0 until o.length()) { val r = firstSources(o.opt(i)); if (r.isNotEmpty()) return r }
        }
        return ""
    }

    private fun firstThumb(o: Any?): String {
        when (o) {
            is JSONObject -> {
                o.optJSONArray("thumbnails")?.let { if (it.length() > 0 && it.optJSONObject(0)?.has("url") == true) return thumb(o) }
                val ks = o.keys(); while (ks.hasNext()) { val r = firstThumb(o.opt(ks.next())); if (r.isNotEmpty()) return r }
            }
            is JSONArray -> for (i in 0 until o.length()) { val r = firstThumb(o.opt(i)); if (r.isNotEmpty()) return r }
        }
        return ""
    }

    /** First string value stored under [key] anywhere inside [o]. */
    fun str(o: Any?, key: String): String? {
        when (o) {
            is JSONObject -> {
                (o.opt(key) as? String)?.takeIf { it.isNotEmpty() }?.let { return it }
                val ks = o.keys(); while (ks.hasNext()) { val r = str(o.opt(ks.next()), key); if (r != null) return r }
            }
            is JSONArray -> for (i in 0 until o.length()) { val r = str(o.opt(i), key); if (r != null) return r }
        }
        return null
    }

    fun find(o: Any?, key: String): JSONObject? {
        when (o) {
            is JSONObject -> {
                o.optJSONObject(key)?.let { return it }
                val ks = o.keys(); while (ks.hasNext()) { val r = find(o.opt(ks.next()), key); if (r != null) return r }
            }
            is JSONArray -> for (i in 0 until o.length()) { val r = find(o.opt(i), key); if (r != null) return r }
        }
        return null
    }

    private fun findBrowseId(o: Any?): String? {
        when (o) {
            is JSONObject -> {
                o.optJSONObject("browseEndpoint")?.optString("browseId")?.takeIf { it.startsWith("UC") }?.let { return it }
                val ks = o.keys(); while (ks.hasNext()) { val r = findBrowseId(o.opt(ks.next())); if (r != null) return r }
            }
            is JSONArray -> for (i in 0 until o.length()) { val r = findBrowseId(o.opt(i)); if (r != null) return r }
        }
        return null
    }

    private fun contents(o: Any?, out: MutableList<String> = mutableListOf()): List<String> {
        when (o) {
            is JSONObject -> {
                o.optString("content").takeIf { it.isNotBlank() && o.opt("content") is String }?.let { out += it }
                val ks = o.keys(); while (ks.hasNext()) { val k = ks.next(); if (k != "content") contents(o.opt(k), out) }
            }
            is JSONArray -> for (i in 0 until o.length()) contents(o.opt(i), out)
        }
        return out
    }
}
