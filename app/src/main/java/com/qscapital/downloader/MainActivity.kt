package com.qscapital.downloader

import android.Manifest
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.text.Editable
import android.text.TextWatcher
import android.view.Gravity
import android.view.View
import android.widget.EditText
import android.widget.ImageButton
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.bottomnavigation.BottomNavigationView
import com.google.android.material.button.MaterialButton
import com.google.android.material.button.MaterialButtonToggleGroup
import com.google.android.material.chip.Chip
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import com.yausername.youtubedl_android.YoutubeDL
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

class MainActivity : AppCompatActivity() {

    private lateinit var links: EditText
    private lateinit var previewCard: View
    private lateinit var thumb: ImageView
    private lateinit var previewLoading: ProgressBar
    private lateinit var duration: TextView
    private lateinit var title: TextView
    private lateinit var subtitle: TextView
    private lateinit var kind: MaterialButtonToggleGroup
    private lateinit var quality: ChipGroup
    private lateinit var download: MaterialButton
    private lateinit var clipBanner: View
    private lateinit var clipText: TextView
    private lateinit var list: LinearLayout
    private lateinit var nav: BottomNavigationView

    private var preview: Preview? = null
    private var previewJob: Job? = null
    private var clipUrl: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        links = findViewById(R.id.links)
        previewCard = findViewById(R.id.previewCard)
        thumb = findViewById(R.id.thumb)
        previewLoading = findViewById(R.id.previewLoading)
        duration = findViewById(R.id.duration)
        title = findViewById(R.id.title)
        subtitle = findViewById(R.id.subtitle)
        kind = findViewById(R.id.kind)
        quality = findViewById(R.id.quality)
        download = findViewById(R.id.download)
        clipBanner = findViewById(R.id.clipBanner)
        clipText = findViewById(R.id.clipText)
        list = findViewById(R.id.list)
        nav = findViewById(R.id.nav)

        // Navigation
        nav.setOnItemSelectedListener { showTab(it.itemId); true }

        // Home
        kind.check(R.id.kindVideo)
        kind.addOnButtonCheckedListener { _, _, _ -> refreshOptions() }
        quality.setOnCheckedStateChangeListener { _, _ -> refreshDownloadLabel() }
        setQualities(emptyList())

        findViewById<View>(R.id.paste).setOnClickListener {
            val urls = Fmt.urls(readClipboard())
            if (urls.isEmpty()) toast("No link in clipboard") else setLinks(urls)
        }
        findViewById<View>(R.id.clipUse).setOnClickListener {
            clipUrl?.let { setLinks(listOf(it)) }
            clipBanner.visibility = View.GONE
        }
        links.addTextChangedListener(object : TextWatcher {
            override fun beforeTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun onTextChanged(s: CharSequence?, a: Int, b: Int, c: Int) {}
            override fun afterTextChanged(s: Editable?) = onLinksChanged()
        })
        download.setOnClickListener { startFromHome() }

        // Settings
        val auto = findViewById<MaterialSwitch>(R.id.auto)
        auto.isChecked = Prefs.auto(this)
        auto.setOnCheckedChangeListener { _, v -> Prefs.setAuto(this, v) }
        val defKind = findViewById<MaterialButtonToggleGroup>(R.id.defKind)
        defKind.check(if (Prefs.defMode(this) == "mp3") R.id.defAudio else R.id.defVideo)
        defKind.addOnButtonCheckedListener { _, id, checked ->
            if (checked) Prefs.setDefMode(this, if (id == R.id.defAudio) "mp3" else "best")
        }
        findViewById<View>(R.id.updateEngine).setOnClickListener {
            DownloadService.updateEngine(this); toast("Updating engine…")
        }
        findViewById<View>(R.id.clearHistory).setOnClickListener { Downloads.clear(this) }
        findViewById<TextView>(R.id.version).text =
            "Downloader Master " + packageManager.getPackageInfo(packageName, 0).versionName

        askPermissions()

        lifecycleScope.launch {
            Bus.version.collect {
                renderList()
                delay(300) // throttle progress redraws
            }
        }

        // Warm up the engine so the first preview is fast.
        lifecycleScope.launch(Dispatchers.IO) { runCatching { Engine.init(this@MainActivity) } }

        handleIntent(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleIntent(intent)
    }

    override fun onWindowFocusChanged(hasFocus: Boolean) {
        super.onWindowFocusChanged(hasFocus)
        if (!hasFocus) return
        // Android only lets the focused app read the clipboard.
        val url = Fmt.urls(readClipboard()).firstOrNull()
        if (url != null && url != Prefs.lastClip(this) && links.text.isBlank()) {
            Prefs.setLastClip(this, url)
            clipUrl = url
            clipText.text = url
            clipBanner.visibility = View.VISIBLE
        }
    }

    private fun handleIntent(i: Intent?) {
        if (i?.getStringExtra("tab") == "downloads") nav.selectedItemId = R.id.nav_downloads
        if (i?.action != Intent.ACTION_SEND) return
        val urls = Fmt.urls(i.getStringExtra(Intent.EXTRA_TEXT))
        i.action = null
        if (urls.isEmpty()) { toast("No link found in what you shared"); return }
        if (Prefs.auto(this)) {
            val mode = Prefs.defMode(this)
            val ids = urls.map { Downloads.add(this, it, null, null, mode).id }
            DownloadService.start(this, ids)
            toast("Downloading ${Fmt.mode(mode)}…")
            moveTaskToBack(true)
        } else {
            nav.selectedItemId = R.id.nav_home
            setLinks(urls)
        }
    }

    private fun showTab(id: Int) {
        findViewById<View>(R.id.paneHome).visibility = if (id == R.id.nav_home) View.VISIBLE else View.GONE
        findViewById<View>(R.id.paneDownloads).visibility = if (id == R.id.nav_downloads) View.VISIBLE else View.GONE
        findViewById<View>(R.id.paneSettings).visibility = if (id == R.id.nav_settings) View.VISIBLE else View.GONE
    }

    // ---------- Home ----------

    private fun setLinks(urls: List<String>) {
        links.setText(urls.joinToString("\n"))
        clipBanner.visibility = View.GONE
    }

    private fun onLinksChanged() {
        previewJob?.cancel()
        preview = null
        val urls = Fmt.urls(links.text.toString())
        when {
            urls.isEmpty() -> { previewCard.visibility = View.GONE; setQualities(emptyList()) }
            urls.size > 1 -> {
                previewCard.visibility = View.VISIBLE
                previewLoading.visibility = View.GONE
                thumb.setImageDrawable(null)
                duration.visibility = View.GONE
                title.text = "${urls.size} links"
                subtitle.text = "All will download with the format below"
                setQualities(emptyList())
            }
            else -> loadPreview(urls[0])
        }
    }

    private fun loadPreview(url: String) {
        previewCard.visibility = View.VISIBLE
        previewLoading.visibility = View.VISIBLE
        thumb.setImageDrawable(null)
        duration.visibility = View.GONE
        title.text = "Loading…"
        subtitle.text = Uri.parse(url).host ?: url
        previewJob = lifecycleScope.launch {
            delay(400)
            val p = withContext(Dispatchers.IO) {
                runCatching { Engine.init(this@MainActivity); Preview.fetch(url) }
            }
            previewLoading.visibility = View.GONE
            p.onSuccess { pv ->
                preview = pv
                title.text = pv.title
                val parts = mutableListOf(pv.site)
                if (pv.playlistCount > 0) parts += "Playlist · ${pv.playlistCount} items"
                subtitle.text = parts.joinToString(" · ")
                Fmt.time(pv.duration).takeIf { it.isNotEmpty() }?.let { duration.text = it; duration.visibility = View.VISIBLE }
                setQualities(pv.heights)
                pv.thumb?.let { t ->
                    val bmp = withContext(Dispatchers.IO) { Thumbs.load(t) }
                    if (preview === pv && bmp != null) thumb.setImageBitmap(bmp)
                }
            }.onFailure {
                title.text = "Couldn't read this link"
                subtitle.text = "You can still try to download it."
                setQualities(emptyList())
            }
        }
    }

    private fun setQualities(heights: List<Int>) {
        val opts = listOf("best") + (heights.ifEmpty { listOf(1080, 720, 480) }).map { it.toString() }
        quality.removeAllViews()
        opts.forEachIndexed { i, m ->
            quality.addView(Chip(this).apply {
                id = View.generateViewId()
                text = if (m == "best") "Best" else "${m}p"
                tag = m
                isCheckable = true
                isChecked = i == 0
            })
        }
        refreshOptions()
    }

    private fun refreshOptions() {
        quality.visibility = if (kind.checkedButtonId == R.id.kindAudio) View.GONE else View.VISIBLE
        refreshDownloadLabel()
    }

    private fun currentMode(): String {
        if (kind.checkedButtonId == R.id.kindAudio) return "mp3"
        val chip = quality.findViewById<Chip>(quality.checkedChipId)
        return (chip?.tag as? String) ?: "best"
    }

    private fun refreshDownloadLabel() {
        val est = preview?.estimate(currentMode()) ?: 0
        download.text = if (est > 0) "Download · ~${Fmt.size(est)}" else "Download"
    }

    private fun startFromHome() {
        val urls = Fmt.urls(links.text.toString())
        if (urls.isEmpty()) { toast("Paste or share a link first"); return }
        val mode = currentMode()
        val pv = preview
        val ids = urls.map { u ->
            val p = pv?.takeIf { it.url == u }
            Downloads.add(this, u, p?.title, p?.thumb, mode).id
        }
        DownloadService.start(this, ids)
        links.setText("")
        nav.selectedItemId = R.id.nav_downloads
    }

    // ---------- Downloads ----------

    private fun renderList() {
        list.removeAllViews()
        val items = Downloads.all(this)
        if (items.isEmpty()) {
            list.addView(TextView(this).apply {
                text = "Your downloads will show up here.\nShare a link to Downloader Master to start."
                setTextColor(color(R.color.muted))
                setPadding(0, dp(24), 0, 0)
            })
            return
        }
        items.forEach { list.addView(row(it)) }
    }

    private fun row(item: Item): View {
        val row = LinearLayout(this).apply {
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            setPadding(dp(12), dp(10), dp(6), dp(10))
            setBackgroundResource(R.drawable.card)
            layoutParams = LinearLayout.LayoutParams(-1, -2).apply { bottomMargin = dp(10) }
        }

        val img = ImageView(this).apply {
            layoutParams = LinearLayout.LayoutParams(dp(72), dp(48))
            setBackgroundResource(R.drawable.thumb_bg)
            clipToOutline = true
            scaleType = ImageView.ScaleType.CENTER_CROP
            if (item.thumb == null) {
                setImageResource(if (item.mode == "mp3") android.R.drawable.ic_lock_silent_mode_off else android.R.drawable.ic_media_play)
                scaleType = ImageView.ScaleType.CENTER
                setColorFilter(color(R.color.muted))
            }
        }
        item.thumb?.let { t ->
            val cached = Thumbs.cached(t)
            if (cached != null) img.setImageBitmap(cached)
            else lifecycleScope.launch {
                val b = withContext(Dispatchers.IO) { Thumbs.load(t) }
                if (b != null) img.setImageBitmap(b)
            }
        }
        row.addView(img)

        val col = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(12), 0, dp(6), 0)
            layoutParams = LinearLayout.LayoutParams(0, -2, 1f)
        }
        col.addView(TextView(this).apply {
            text = item.title
            setTextColor(color(R.color.text))
            textSize = 14f
            maxLines = 2
            ellipsize = android.text.TextUtils.TruncateAt.END
        })
        if (item.state == "running" || item.state == "queued") {
            col.addView(ProgressBar(this, null, android.R.attr.progressBarStyleHorizontal).apply {
                max = 100
                isIndeterminate = item.state == "queued" || item.progress >= 100
                progress = item.progress
                layoutParams = LinearLayout.LayoutParams(-1, dp(8)).apply { topMargin = dp(4) }
            })
        }
        val (statusText, statusColor) = when (item.state) {
            "queued" -> "Waiting… · ${Fmt.mode(item.mode)}" to R.color.muted
            "running" -> (if (item.progress >= 100) "Processing…" else "${item.progress}%" +
                (if (item.eta > 0) " · ${item.eta}s left" else "")) to R.color.muted
            "done" -> "Saved · ${Fmt.mode(item.mode)}" + (Fmt.size(item.size).takeIf { it.isNotEmpty() }?.let { " · $it" } ?: "") to R.color.green
            else -> "Failed · ${item.error ?: "tap retry"}" to R.color.red
        }
        col.addView(TextView(this).apply {
            text = statusText
            setTextColor(color(statusColor))
            textSize = 12f
            maxLines = 2
        })
        row.addView(col)

        when (item.state) {
            "done" -> {
                row.addView(iconButton(android.R.drawable.ic_media_play, "Play") { open(item) })
                row.addView(iconButton(android.R.drawable.ic_menu_share, "Share") { share(item) })
            }
            "failed" -> row.addView(iconButton(android.R.drawable.ic_menu_rotate, "Retry") {
                Downloads.update(this, item.id) { it.state = "queued"; it.error = null; it.progress = 0 }
                DownloadService.start(this, listOf(item.id))
            })
            "running" -> row.addView(iconButton(android.R.drawable.ic_menu_close_clear_cancel, "Cancel") {
                runCatching { YoutubeDL.getInstance().destroyProcessById(item.id) }
            })
        }

        row.setOnClickListener { if (item.state == "done") open(item) }
        row.setOnLongClickListener {
            if (item.state != "running") { Downloads.remove(this, item.id); toast("Removed from list") }
            true
        }
        return row
    }

    private fun iconButton(res: Int, desc: String, onClick: () -> Unit) = ImageButton(this).apply {
        setImageResource(res)
        setColorFilter(color(R.color.text))
        setBackgroundColor(Color.TRANSPARENT)
        contentDescription = desc
        layoutParams = LinearLayout.LayoutParams(dp(44), dp(44))
        setOnClickListener { onClick() }
    }

    private fun open(item: Item) {
        val uri = item.uri?.let(Uri::parse) ?: return
        try {
            startActivity(Intent(Intent.ACTION_VIEW).setDataAndType(uri, item.mime ?: "*/*")
                .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION))
        } catch (_: Throwable) { toast("No app can open this file") }
    }

    private fun share(item: Item) {
        val uri = item.uri?.let(Uri::parse) ?: return
        try {
            startActivity(Intent.createChooser(
                Intent(Intent.ACTION_SEND).setType(item.mime ?: "*/*").putExtra(Intent.EXTRA_STREAM, uri)
                    .addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION), "Share"))
        } catch (_: Throwable) { toast("Couldn't share this file") }
    }

    // ---------- helpers ----------

    private fun readClipboard(): String? = try {
        val clip = getSystemService(ClipboardManager::class.java).primaryClip
        clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
    } catch (_: Throwable) { null }

    private fun askPermissions() {
        val need = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33) need += Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT <= 28) need += Manifest.permission.WRITE_EXTERNAL_STORAGE
        val missing = need.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) ActivityCompat.requestPermissions(this, missing.toTypedArray(), 1)
    }

    private fun color(res: Int) = ContextCompat.getColor(this, res)
    private fun dp(v: Int) = (v * resources.displayMetrics.density).toInt()
    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
