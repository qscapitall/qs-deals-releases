package com.qscapital.downloader

import android.content.Intent
import android.net.Uri
import android.os.Bundle
import android.view.View
import android.widget.CheckBox
import android.widget.ImageView
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomsheet.BottomSheetBehavior
import com.google.android.material.bottomsheet.BottomSheetDialog
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Popup shown when a link is shared to the app: pick MP3/MP4 and quality, then download. */
class ShareActivity : AppCompatActivity() {

    private var preview: Preview? = null
    private lateinit var kind: MaterialButtonToggleGroup
    private lateinit var quality: ChipGroup
    private lateinit var qualityLabel: TextView
    private lateinit var download: MaterialButton

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val urls = Fmt.urls(intent?.getStringExtra(Intent.EXTRA_TEXT))
        if (urls.isEmpty()) { toast("No link found in what you shared"); finish(); return }

        // "Remember my choice" was ticked before: download straight away.
        Prefs.remembered(this)?.let { mode ->
            enqueue(urls, mode)
            finish()
            return
        }

        val view = layoutInflater.inflate(R.layout.sheet, null)
        val dialog = BottomSheetDialog(this)
        dialog.setContentView(view)
        dialog.behavior.state = BottomSheetBehavior.STATE_EXPANDED
        dialog.setOnDismissListener { finish() }

        kind = view.findViewById(R.id.sKind)
        quality = view.findViewById(R.id.sQuality)
        qualityLabel = view.findViewById(R.id.sQualityLabel)
        download = view.findViewById(R.id.sDownload)
        val title = view.findViewById<TextView>(R.id.sTitle)
        val sub = view.findViewById<TextView>(R.id.sSub)
        val thumb = view.findViewById<ImageView>(R.id.sThumb)
        val loading = view.findViewById<ProgressBar>(R.id.sLoading)
        val remember = view.findViewById<CheckBox>(R.id.sRemember)

        kind.check(R.id.sMp4)
        kind.addOnButtonCheckedListener { _, _, _ -> refresh() }
        quality.setOnCheckedStateChangeListener { _, _ -> refresh() }
        setQualities(emptyList())

        download.setOnClickListener {
            val mode = currentMode()
            if (remember.isChecked) Prefs.setRemembered(this, mode)
            val pv = preview
            enqueue(urls, mode, pv?.title, pv?.thumb)
            dialog.dismiss()
        }

        if (urls.size > 1) {
            loading.visibility = View.GONE
            title.text = "${urls.size} links"
            sub.text = "All will download with this format"
        } else {
            sub.text = Uri.parse(urls[0]).host ?: ""
            lifecycleScope.launch {
                val r = withContext(Dispatchers.IO) { runCatching { Engine.init(this@ShareActivity); Preview.fetch(urls[0]) } }
                loading.visibility = View.GONE
                r.onSuccess { pv ->
                    preview = pv
                    title.text = pv.title
                    sub.text = listOfNotNull(
                        pv.site,
                        Fmt.time(pv.duration).ifEmpty { null },
                        if (pv.playlistCount > 0) "Playlist · ${pv.playlistCount} items" else null,
                    ).joinToString(" · ")
                    setQualities(pv.heights)
                    pv.thumb?.let { t ->
                        val b = withContext(Dispatchers.IO) { Thumbs.load(t) }
                        if (b != null) thumb.setImageBitmap(b)
                    }
                }.onFailure {
                    title.text = urls[0]
                    sub.text = "Couldn't preview, but you can still download"
                }
            }
        }
        dialog.show()
    }

    private fun setQualities(heights: List<Int>) {
        val opts = listOf("best") + heights.ifEmpty { listOf(1080, 720, 480) }.map { it.toString() }
        quality.removeAllViews()
        opts.forEachIndexed { i, m ->
            val size = preview?.estimate(m) ?: 0
            quality.addView(Chip(this).apply {
                id = View.generateViewId()
                tag = m
                text = (if (m == "best") "Best" else "${m}p") + (if (size > 0) " · ${Fmt.size(size)}" else "")
                isCheckable = true
                isChecked = i == 0
            })
        }
        refresh()
    }

    private fun currentMode(): String {
        if (kind.checkedButtonId == R.id.sMp3) return "mp3"
        return (quality.findViewById<Chip>(quality.checkedChipId)?.tag as? String) ?: "best"
    }

    private fun refresh() {
        val audio = kind.checkedButtonId == R.id.sMp3
        quality.visibility = if (audio) View.GONE else View.VISIBLE
        qualityLabel.visibility = quality.visibility
        val est = preview?.estimate(currentMode()) ?: 0
        download.text = "Download ${if (audio) "MP3" else "MP4"}" + (if (est > 0) " · ~${Fmt.size(est)}" else "")
    }

    private fun enqueue(urls: List<String>, mode: String, title: String? = null, thumb: String? = null) {
        val ids = urls.map { u -> Downloads.add(this, u, if (urls.size == 1) title else null, if (urls.size == 1) thumb else null, mode).id }
        DownloadService.start(this, ids)
        toast("Downloading ${Fmt.label(mode)}…")
    }

    private fun toast(s: String) = Toast.makeText(applicationContext, s, Toast.LENGTH_SHORT).show()
}
