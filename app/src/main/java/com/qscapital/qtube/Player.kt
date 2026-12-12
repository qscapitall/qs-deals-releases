package com.qscapital.qtube

import org.mozilla.geckoview.MediaSession

/** Tracks what's playing so the background notification can control it. */
object Player {
    var media: MediaSession? = null
    var playing = false
    var title: String = "QTube"
    var onChange: (() -> Unit)? = null

    fun changed() = onChange?.invoke()
    fun toggle() { media?.let { if (playing) it.pause() else it.play() } }
    fun pause() { media?.pause() }
}
