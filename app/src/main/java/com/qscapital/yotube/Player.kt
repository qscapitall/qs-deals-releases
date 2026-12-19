package com.qscapital.yotube

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
import androidx.media3.common.MimeTypes
import androidx.media3.common.Player as MPlayer
import androidx.media3.datasource.DataSource
import androidx.media3.datasource.DataSpec
import androidx.media3.datasource.DefaultHttpDataSource
import androidx.media3.datasource.HttpDataSource
import androidx.media3.datasource.TransferListener
import androidx.media3.exoplayer.ExoPlayer
import androidx.media3.exoplayer.dash.DashMediaSource
import androidx.media3.exoplayer.dash.manifest.DashManifestParser
import androidx.media3.exoplayer.hls.HlsMediaSource
import androidx.media3.exoplayer.source.MediaSource
import androidx.media3.exoplayer.source.MergingMediaSource
import androidx.media3.exoplayer.source.ProgressiveMediaSource
import androidx.media3.exoplayer.source.SingleSampleMediaSource
import androidx.media3.session.MediaSession
import androidx.media3.session.MediaSessionService
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.schabi.newpipe.extractor.MediaFormat
import org.schabi.newpipe.extractor.ServiceList
import org.schabi.newpipe.extractor.services.youtube.YoutubeParsingHelper
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeOtfDashManifestCreator
import org.schabi.newpipe.extractor.services.youtube.dashmanifestcreators.YoutubeProgressiveDashManifestCreator
import org.schabi.newpipe.extractor.stream.AudioStream
import org.schabi.newpipe.extractor.stream.DeliveryMethod
import org.schabi.newpipe.extractor.stream.Stream
import org.schabi.newpipe.extractor.stream.StreamInfo
import org.schabi.newpipe.extractor.stream.StreamType
import org.schabi.newpipe.extractor.stream.VideoStream
import java.io.ByteArrayInputStream
import java.io.IOException
import java.util.concurrent.atomic.AtomicInteger

/** The single video player + what it's playing (drives the mini player and watch page). */
object Player {
    lateinit var exo: ExoPlayer
    var quality by mutableIntStateOf(720)
    var current by mutableStateOf<Item?>(null)
    var info by mutableStateOf<StreamInfo?>(null)
    var loading by mutableStateOf(false)
    var error by mutableStateOf<String?>(null)
    var expanded by mutableStateOf(false)
    var fullscreen by mutableStateOf(false)
    var zoom by mutableStateOf(false)
    var playing by mutableStateOf(false)
    var buffering by mutableStateOf(false)
    /** Video window closed by the user; audio keeps playing in the notification. */
    var hidden by mutableStateOf(false)
    var autoplay by mutableStateOf(true)
    var loop by mutableStateOf(false)
    var speed by mutableFloatStateOf(1f)
    var captions by mutableStateOf<String?>(null)   // language tag or null = off
    var sleepEndsAt by mutableStateOf<Long?>(null)
    var sleepAtEnd by mutableStateOf(false)
    private var sleepJob: Job? = null
    private var offline = false
    private var tries = 0
    private var recovering = false
    private var job: Job? = null

    fun init(ctx: Context) {
        quality = Prefs.quality
        exo = newExo(ctx)
        autoplay = Prefs.autoplay
        exo.addListener(object : MPlayer.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
            override fun onPlayerError(e: androidx.media3.common.PlaybackException) { recover(e) }
            override fun onPlaybackStateChanged(state: Int) {
                if (state == MPlayer.STATE_READY && exo.currentPosition > 20_000) tries = 0
                buffering = state == MPlayer.STATE_BUFFERING
                if (state == MPlayer.STATE_ENDED) onEnded()
            }
        })
    }

    // Start playing after ~0.6s of video is buffered (default waits 2.5s)
    fun newExo(ctx: Context): ExoPlayer = ExoPlayer.Builder(ctx)
        .setLoadControl(androidx.media3.exoplayer.DefaultLoadControl.Builder()
            .setBufferDurationsMs(15_000, 50_000, 600, 1_500).build())
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000)
        .build()

    /** The stream broke (YouTube refused the next part): get fresh links and continue from the same second. */
    fun recover(e: androidx.media3.common.PlaybackException? = null) {
        val item = current ?: return
        if (offline || recovering) return
        if (tries >= 3) {
            error = "Playback stopped" + (e?.let { ": " + it.errorCodeName + (it.cause?.message?.let { m -> " ($m)" } ?: "") } ?: "")
            return
        }
        tries++; recovering = true; error = null
        val pos = exo.currentPosition
        synchronized(cache) { cache.remove(item.id) }
        AppScope.launch {
            try {
                val i = withContext(Dispatchers.IO) { fetch(item.id) }
                if (current?.id != item.id) return@launch
                info = i
                val src = withContext(Dispatchers.IO) { source(i, item, quality) }
                exo.setMediaSource(src, pos); exo.prepare(); exo.play()
            } catch (ex: CancellationException) { throw ex
            } catch (ex: Exception) { error = "Playback stopped: ${ex.message}"
            } finally { recovering = false }
        }
    }

    /** Play button: if the player is stuck after an error, reload and continue. */
    fun playOrRecover() {
        if (exo.playerError != null || (exo.playbackState == MPlayer.STATE_IDLE && current != null)) { tries = 0; recover() }
        else { if (exo.playbackState == MPlayer.STATE_ENDED) exo.seekTo(0); exo.play() }
    }

    private fun onEnded() {
        if (sleepAtEnd) { sleepAtEnd = false; return }
        if (loop) return
        if (!autoplay) return
        val cur = current ?: return
        val keepExpanded = expanded
        val next = info?.relatedItems?.mapNotNull { it.toItem() }?.firstOrNull { it.kind == Kind.VIDEO && it.id != cur.id }
        if (next != null) { open(next); expanded = keepExpanded; return }
        // no suggestions came with the video: ask YouTube for "up next"
        AppScope.launch {
            val n = withContext(Dispatchers.IO) {
                runCatching { YT.parse(YT.post("next", org.json.JSONObject().put("videoId", cur.id))).items
                    .firstOrNull { it.kind == Kind.VIDEO && it.id != cur.id } }.getOrNull()
            }
            if (n != null && current?.id == cur.id) { open(n); expanded = keepExpanded }
        }
    }

    fun toggleLoop() { loop = !loop; exo.repeatMode = if (loop) MPlayer.REPEAT_MODE_ONE else MPlayer.REPEAT_MODE_OFF }
    fun changeSpeed(v: Float) { speed = v; exo.setPlaybackSpeed(v) }
    fun toggleAutoplay() { autoplay = !autoplay; Prefs.autoplay = autoplay }

    fun selectCaptions(lang: String?) {
        captions = lang
        exo.trackSelectionParameters = exo.trackSelectionParameters.buildUpon()
            .setTrackTypeDisabled(C.TRACK_TYPE_TEXT, lang == null)
            .setPreferredTextLanguage(lang)
            .build()
    }

    fun captionOptions(): List<Pair<String, String>> = info?.subtitles
        ?.filter { it.format == MediaFormat.VTT && it.isUrl }
        ?.sortedBy { it.isAutoGenerated }
        ?.distinctBy { it.languageTag }
        ?.map { it.languageTag to (it.displayLanguageName + if (it.isAutoGenerated) " (auto-generated)" else "") }
        ?: emptyList()

    /** minutes > 0: pause after that many minutes; 0: off; -1: at end of video */
    fun sleep(minutes: Int) {
        sleepJob?.cancel(); sleepEndsAt = null; sleepAtEnd = false
        when {
            minutes > 0 -> {
                sleepEndsAt = System.currentTimeMillis() + minutes * 60_000L
                sleepJob = AppScope.launch { kotlinx.coroutines.delay(minutes * 60_000L); exo.pause(); sleepEndsAt = null }
            }
            minutes < 0 -> sleepAtEnd = true
        }
    }

    fun open(item: Item) {
        hidden = false; offline = false; tries = 0
        if (current?.id == item.id && error == null) { expanded = true; return }
        current = item; info = null; error = null; expanded = true; loading = true
        exo.stop(); exo.clearMediaItems()
        job?.cancel()
        job = AppScope.launch {
            try {
                val i = withContext(Dispatchers.IO) { fetch(item.id) }
                info = i
                val src = withContext(Dispatchers.IO) { source(i, item, quality) }
                i.relatedItems.firstNotNullOfOrNull { r -> r.toItem()?.takeIf { it.kind == Kind.VIDEO } }?.let { prefetch(it.id) }
                exo.setMediaSource(src); exo.prepare()
                exo.setPlaybackSpeed(speed)
                exo.repeatMode = if (loop) MPlayer.REPEAT_MODE_ONE else MPlayer.REPEAT_MODE_OFF
                selectCaptions(captions?.takeIf { l -> captionOptions().any { it.first == l } })
                exo.play()
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { error = e.message ?: "Can't play this video"
            } finally { loading = false }
        }
    }

    /** Plays a downloaded video from the phone (no internet needed). */
    fun openOffline(e: DlEntry) {
        job?.cancel(); hidden = false; offline = true
        current = Item(Kind.VIDEO, e.id, e.title, e.channel, thumb = Uri.fromFile(e.thumb).toString())
        info = null; error = null; loading = false; expanded = true
        val meta = MediaMetadata.Builder().setTitle(e.title).setArtist(e.channel).build()
        val f = androidx.media3.datasource.DefaultDataSource.Factory(Prefs.appCtx)
        val parts = listOfNotNull(e.video, e.audio).mapIndexed { idx, file ->
            ProgressiveMediaSource.Factory(f).createMediaSource(MediaItem.Builder().setUri(Uri.fromFile(file))
                .setMediaId(e.id + "#" + idx).apply { if (idx == 0) setMediaMetadata(meta) }.build())
        }
        if (parts.isEmpty()) { error = "File missing"; return }
        exo.setMediaSource(if (parts.size == 1) parts[0] else MergingMediaSource(true, *parts.toTypedArray()))
        exo.prepare(); exo.setPlaybackSpeed(speed); exo.play()
    }

    fun retry() { val c = current ?: return; current = null; open(c) }

    fun changeQuality(q: Int) {
        quality = q; Prefs.quality = q
        val i = info ?: return; val item = current ?: return
        val pos = exo.currentPosition
        AppScope.launch {
            runCatching {
                val s = withContext(Dispatchers.IO) { source(i, item, q) }
                exo.setMediaSource(s, pos); exo.prepare(); exo.play()
            }
        }
    }

    /** Removes the video window; the audio keeps playing in the notification. */
    fun hideWindow() { hidden = true; expanded = false; fullscreen = false }

    /** Stops everything. */
    fun close() {
        job?.cancel(); exo.stop(); exo.clearMediaItems()
        current = null; info = null; error = null; expanded = false; fullscreen = false; hidden = false
        sleep(0)
    }

    fun qualities(): List<Int> = info?.videoOnlyStreams?.map { it.height }?.filter { it in 144..2160 }
        ?.distinct()?.sortedDescending() ?: emptyList()

    private val cache = object : LinkedHashMap<String, StreamInfo>(32, 0.75f, true) {
        override fun removeEldestEntry(e: MutableMap.MutableEntry<String, StreamInfo>?) = size > 30
    }

    private val inFlight = java.util.Collections.synchronizedSet(HashSet<String>())

    /** Loads a video's details in the background so it starts instantly when tapped. */
    fun prefetch(id: String) {
        if (synchronized(cache) { cache.containsKey(id) } || !inFlight.add(id)) return
        kotlinx.coroutines.CoroutineScope(Dispatchers.IO).launch { runCatching { fetch(id) }; inFlight.remove(id) }
    }

    /** Video details + stream links (cached for a few minutes so Shorts/next videos start instantly). */
    fun fetch(id: String): StreamInfo {
        synchronized(cache) { cache[id] }?.let { return it }
        val url = "https://www.youtube.com/watch?v=$id"
        val i = try { StreamInfo.getInfo(ServiceList.YouTube, url) } catch (e: Exception) {
            // YouTube's bot check: wait a moment and try once more with a fresh identity
            YoutubeParsingHelper.resetClientVersion()
            Thread.sleep(800)
            StreamInfo.getInfo(ServiceList.YouTube, url)
        }
        synchronized(cache) { cache[id] = i }
        return i
    }

    fun source(i: StreamInfo, item: Item, q: Int): MediaSource {
        val thumb = item.thumb.ifEmpty { ytThumb(item.id) }
        val meta = MediaMetadata.Builder().setTitle(i.name).setArtist(i.uploaderName)
            .setArtworkUri(Uri.parse(thumb)).build()
        val base = MediaItem.Builder().setMediaId(item.id).setMediaMetadata(meta)
        val ds = YtDataSource.Factory()

        if (i.streamType == StreamType.LIVE_STREAM || i.streamType == StreamType.AUDIO_LIVE_STREAM) {
            i.hlsUrl?.takeIf { it.isNotEmpty() }?.let {
                return HlsMediaSource.Factory(DefaultHttpDataSource.Factory().setUserAgent(Net.UA))
                    .createMediaSource(base.setUri(it).build())
            }
            i.dashMpdUrl?.takeIf { it.isNotEmpty() }?.let {
                return DashMediaSource.Factory(ds).createMediaSource(base.setUri(it).build())
            }
        }

        val video = pickVideo(i.videoOnlyStreams, q)
        val audio = pickAudio(i.audioStreams)
        if (video != null && audio != null) {
            val parts = mutableListOf(
                stream(video, i, base.build(), ds),
                stream(audio, i, MediaItem.Builder().setMediaId(item.id + "#a").build(), ds))
            val subFactory = SingleSampleMediaSource.Factory(DefaultHttpDataSource.Factory().setUserAgent(Net.UA))
            i.subtitles.filter { it.format == MediaFormat.VTT && it.isUrl }.sortedBy { it.isAutoGenerated }
                .distinctBy { it.languageTag }.forEach { sub ->
                    val cfg = MediaItem.SubtitleConfiguration.Builder(Uri.parse(sub.content))
                        .setMimeType(MimeTypes.TEXT_VTT).setLanguage(sub.languageTag)
                        .setLabel(sub.displayLanguageName).setId(sub.languageTag).build()
                    parts += subFactory.createMediaSource(cfg, C.TIME_UNSET)
                }
            return MergingMediaSource(true, *parts.toTypedArray())
        }
        val muxed = i.videoStreams.filter { it.isUrl }.maxByOrNull { it.height }
            ?: throw IOException("No playable stream found")
        return ProgressiveMediaSource.Factory(ds).createMediaSource(base.setUri(muxed.content).build())
    }

    private fun pickVideo(list: List<VideoStream>, q: Int): VideoStream? {
        val ok = list.filter { it.itagItem != null && it.height > 0 && it.isUrl }
        val fits = ok.filter { it.height <= q }
        // Prefer H.264 (hardware-decoded everywhere = smooth), then anything.
        return fits.filter { it.codec?.startsWith("avc") == true }.maxByOrNull { it.height }
            ?: fits.maxByOrNull { it.height }
            ?: ok.minByOrNull { it.height }
    }

    private fun pickAudio(list: List<AudioStream>): AudioStream? {
        val ok = list.filter { it.itagItem != null && it.isUrl }
        val orig = ok.filter { it.audioTrackType == null || it.audioTrackType?.name == "ORIGINAL" }.ifEmpty { ok }
        return orig.filter { it.format == MediaFormat.M4A }.maxByOrNull { it.averageBitrate }
            ?: orig.maxByOrNull { it.averageBitrate }
    }

    private fun stream(s: Stream, i: StreamInfo, mi: MediaItem, ds: DataSource.Factory): MediaSource {
        if (s.deliveryMethod == DeliveryMethod.HLS)
            return HlsMediaSource.Factory(ds).createMediaSource(mi.buildUpon().setUri(s.content).build())
        val itag = s.itagItem!!
        val xml = if (s.deliveryMethod == DeliveryMethod.DASH)
            YoutubeOtfDashManifestCreator.fromOtfStreamingUrl(s.content, itag, i.duration)
        else YoutubeProgressiveDashManifestCreator.fromProgressiveStreamingUrl(s.content, itag, i.duration)
        val manifest = DashManifestParser().parse(Uri.parse(s.content), ByteArrayInputStream(xml.toByteArray()))
        return DashMediaSource.Factory(ds).createMediaSource(manifest, mi.buildUpon().setUri(s.content).build())
    }
}

/** googlevideo requests the way YouTube's own players make them: POST + range parameter, in 2 MB pieces. */
class YtDataSource(private val up: HttpDataSource) : DataSource {
    class Factory : DataSource.Factory {
        private val up = DefaultHttpDataSource.Factory().setUserAgent(Net.UA)
            .setAllowCrossProtocolRedirects(true).setKeepPostFor302Redirects(true)
            .setConnectTimeoutMs(15_000).setReadTimeoutMs(15_000)
        override fun createDataSource(): DataSource = YtDataSource(up.createDataSource())
    }

    companion object { private val rn = AtomicInteger(0); private const val CHUNK = 2L * 1024 * 1024 }

    private var gv = false
    private var base: DataSpec? = null
    private var pos = 0L
    private var end = -1L          // last byte wanted, -1 = until the end of the file
    private var left = 0L          // bytes left in the current piece
    private var opened = false

    override fun addTransferListener(transferListener: TransferListener) = up.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        gv = dataSpec.uri.toString().contains("googlevideo.com")
        if (!gv) return up.open(dataSpec)
        base = dataSpec; pos = dataSpec.position
        end = if (dataSpec.length != C.LENGTH_UNSET.toLong()) pos + dataSpec.length - 1 else -1
        openPiece()
        return if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else C.LENGTH_UNSET.toLong()
    }

    private fun openPiece() {
        val spec = base!!
        val url = spec.uri.toString()
        val pieceEnd = if (end >= 0) minOf(pos + CHUNK - 1, end) else pos + CHUNK - 1
        val u = "$url&range=$pos-$pieceEnd&rn=${rn.incrementAndGet()}"
        val headers = HashMap(spec.httpRequestHeaders)
        if (YoutubeParsingHelper.isWebStreamingUrl(url)) {
            headers["Origin"] = "https://www.youtube.com"; headers["Referer"] = "https://www.youtube.com/"
        }
        up.open(spec.buildUpon().setUri(Uri.parse(u)).setPosition(0).setLength(C.LENGTH_UNSET.toLong())
            .setHttpMethod(DataSpec.HTTP_METHOD_POST).setHttpBody(byteArrayOf(0x78, 0))
            .setHttpRequestHeaders(headers).build())
        opened = true
        left = pieceEnd - pos + 1
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int): Int {
        if (!gv) return up.read(buffer, offset, length)
        if (end >= 0 && pos > end) return C.RESULT_END_OF_INPUT
        if (left <= 0) { up.close(); opened = false; openPiece() }
        val n = up.read(buffer, offset, minOf(length.toLong(), left).toInt())
        if (n == C.RESULT_END_OF_INPUT) return C.RESULT_END_OF_INPUT // file ended
        pos += n; left -= n
        return n
    }

    override fun getUri(): Uri? = if (gv) base?.uri else up.uri
    override fun getResponseHeaders(): Map<String, List<String>> = up.responseHeaders
    override fun close() { if (!gv || opened) up.close(); opened = false }
}

/** Background play + lock-screen / notification controls. */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .setAction(MainActivity.ACTION_OPEN_PLAYER)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, Player.exo).setSessionActivity(open).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    // Swiped away from recents: stop everything.
    override fun onTaskRemoved(rootIntent: Intent?) {
        Player.close()
        stopSelf()
    }

    override fun onDestroy() {
        session?.release(); session = null
        super.onDestroy()
    }
}
