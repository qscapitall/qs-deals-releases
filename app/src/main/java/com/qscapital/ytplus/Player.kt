package com.qscapital.ytplus

import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.net.Uri
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.media3.common.AudioAttributes
import androidx.media3.common.C
import androidx.media3.common.MediaItem
import androidx.media3.common.MediaMetadata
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
    var playing by mutableStateOf(false)
    private var job: Job? = null

    fun init(ctx: Context) {
        quality = Prefs.quality
        exo = newExo(ctx)
        exo.addListener(object : MPlayer.Listener {
            override fun onIsPlayingChanged(isPlaying: Boolean) { playing = isPlaying }
        })
    }

    fun newExo(ctx: Context): ExoPlayer = ExoPlayer.Builder(ctx)
        .setAudioAttributes(AudioAttributes.Builder().setUsage(C.USAGE_MEDIA)
            .setContentType(C.AUDIO_CONTENT_TYPE_MOVIE).build(), true)
        .setHandleAudioBecomingNoisy(true)
        .setWakeMode(C.WAKE_MODE_NETWORK)
        .setSeekBackIncrementMs(10_000).setSeekForwardIncrementMs(10_000)
        .build()

    fun open(item: Item) {
        if (current?.id == item.id && error == null) { expanded = true; return }
        current = item; info = null; error = null; expanded = true; loading = true
        exo.stop(); exo.clearMediaItems()
        job?.cancel()
        job = AppScope.launch {
            try {
                val i = withContext(Dispatchers.IO) { fetch(item.id) }
                info = i
                val src = withContext(Dispatchers.IO) { source(i, item, quality) }
                exo.setMediaSource(src); exo.prepare(); exo.play()
            } catch (e: CancellationException) { throw e
            } catch (e: Exception) { error = e.message ?: "Can't play this video"
            } finally { loading = false }
        }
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

    fun close() {
        job?.cancel(); exo.stop(); exo.clearMediaItems()
        current = null; info = null; error = null; expanded = false; fullscreen = false
    }

    fun qualities(): List<Int> = info?.videoOnlyStreams?.map { it.height }?.filter { it in 144..2160 }
        ?.distinct()?.sortedDescending() ?: emptyList()

    fun fetch(id: String): StreamInfo = StreamInfo.getInfo(ServiceList.YouTube, "https://www.youtube.com/watch?v=$id")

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
            return MergingMediaSource(true,
                stream(video, i, base.build(), ds),
                stream(audio, i, MediaItem.Builder().setMediaId(item.id + "#a").build(), ds))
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

/** googlevideo requests the way YouTube's own players make them (POST + range parameter). */
class YtDataSource(private val up: HttpDataSource) : DataSource {
    class Factory : DataSource.Factory {
        private val up = DefaultHttpDataSource.Factory().setUserAgent(Net.UA)
            .setAllowCrossProtocolRedirects(true).setKeepPostFor302Redirects(true)
            .setConnectTimeoutMs(20_000).setReadTimeoutMs(20_000)
        override fun createDataSource(): DataSource = YtDataSource(up.createDataSource())
    }

    companion object { private val rn = AtomicInteger(0) }

    override fun addTransferListener(transferListener: TransferListener) = up.addTransferListener(transferListener)

    override fun open(dataSpec: DataSpec): Long {
        val url = dataSpec.uri.toString()
        if (!url.contains("googlevideo.com")) return up.open(dataSpec)
        val sb = StringBuilder(url)
        if (dataSpec.position != 0L || dataSpec.length != C.LENGTH_UNSET.toLong()) {
            sb.append("&range=").append(dataSpec.position).append('-')
            if (dataSpec.length != C.LENGTH_UNSET.toLong()) sb.append(dataSpec.position + dataSpec.length - 1)
        }
        sb.append("&rn=").append(rn.incrementAndGet())
        val headers = HashMap(dataSpec.httpRequestHeaders)
        if (YoutubeParsingHelper.isWebStreamingUrl(url)) {
            headers["Origin"] = "https://www.youtube.com"; headers["Referer"] = "https://www.youtube.com/"
        }
        val spec = dataSpec.buildUpon().setUri(Uri.parse(sb.toString()))
            .setPosition(0).setLength(C.LENGTH_UNSET.toLong())
            .setHttpMethod(DataSpec.HTTP_METHOD_POST).setHttpBody(byteArrayOf(0x78, 0))
            .setHttpRequestHeaders(headers).build()
        val n = up.open(spec)
        return if (dataSpec.length != C.LENGTH_UNSET.toLong()) dataSpec.length else n
    }

    override fun read(buffer: ByteArray, offset: Int, length: Int) = up.read(buffer, offset, length)
    override fun getUri(): Uri? = up.uri
    override fun getResponseHeaders(): Map<String, List<String>> = up.responseHeaders
    override fun close() = up.close()
}

/** Background play + lock-screen / notification controls. */
class PlaybackService : MediaSessionService() {
    private var session: MediaSession? = null

    override fun onCreate() {
        super.onCreate()
        val open = PendingIntent.getActivity(this, 0, Intent(this, MainActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP), PendingIntent.FLAG_IMMUTABLE)
        session = MediaSession.Builder(this, Player.exo).setSessionActivity(open).build()
    }

    override fun onGetSession(controllerInfo: MediaSession.ControllerInfo): MediaSession? = session

    override fun onTaskRemoved(rootIntent: Intent?) {
        val p = session?.player
        if (p == null || !p.playWhenReady || p.mediaItemCount == 0) stopSelf()
    }

    override fun onDestroy() {
        session?.release(); session = null
        super.onDestroy()
    }
}
