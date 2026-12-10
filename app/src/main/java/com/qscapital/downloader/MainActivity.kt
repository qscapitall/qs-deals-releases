package com.qscapital.downloader

import android.Manifest
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.os.Bundle
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.ProgressBar
import android.widget.TextView
import android.widget.Toast
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.lifecycleScope
import com.google.android.material.chip.ChipGroup
import com.google.android.material.materialswitch.MaterialSwitch
import kotlinx.coroutines.launch
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

class MainActivity : AppCompatActivity() {

    private lateinit var links: EditText
    private lateinit var modes: ChipGroup
    private lateinit var playlist: MaterialSwitch
    private lateinit var auto: MaterialSwitch
    private lateinit var status: TextView
    private lateinit var progress: ProgressBar
    private lateinit var history: LinearLayout

    private val modeIds by lazy {
        mapOf(R.id.mBest to "best", R.id.m1080 to "1080", R.id.m720 to "720", R.id.m480 to "480", R.id.mMp3 to "mp3")
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)

        links = findViewById(R.id.links)
        modes = findViewById(R.id.modes)
        playlist = findViewById(R.id.playlist)
        auto = findViewById(R.id.auto)
        status = findViewById(R.id.status)
        progress = findViewById(R.id.progress)
        history = findViewById(R.id.history)

        modes.check(modeIds.entries.first { it.value == Store.mode(this) }.key)
        modes.setOnCheckedStateChangeListener { _, ids ->
            ids.firstOrNull()?.let { Store.setMode(this, modeIds[it] ?: "best") }
        }
        playlist.isChecked = Store.playlist(this)
        playlist.setOnCheckedChangeListener { _, v -> Store.setPlaylist(this, v) }
        auto.isChecked = Store.auto(this)
        auto.setOnCheckedChangeListener { _, v -> Store.setAuto(this, v) }

        findViewById<View>(R.id.paste).setOnClickListener {
            val clip = getSystemService(ClipboardManager::class.java).primaryClip
            val text = clip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(this)?.toString()
            val urls = Store.extractUrls(text)
            if (urls.isEmpty()) toast("No link in clipboard") else addLinks(urls)
        }
        findViewById<View>(R.id.clearLinks).setOnClickListener { links.setText("") }
        findViewById<View>(R.id.download).setOnClickListener {
            val urls = Store.extractUrls(links.text.toString())
            if (urls.isEmpty()) toast("Paste or share a link first") else {
                startDownload(urls)
                links.setText("")
            }
        }
        findViewById<View>(R.id.updateEngine).setOnClickListener { DownloadService.updateEngine(this) }
        findViewById<View>(R.id.clearHistory).setOnClickListener { Store.clearHistory(this) }

        askPermissions()

        lifecycleScope.launch {
            Bus.status.collect { s ->
                status.text = s.text
                progress.visibility = if (s.busy) View.VISIBLE else View.GONE
                progress.isIndeterminate = s.progress < 0
                if (s.progress >= 0) progress.progress = s.progress
            }
        }
        lifecycleScope.launch { Bus.historyVersion.collect { renderHistory() } }

        handleShare(intent)
    }

    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        handleShare(intent)
    }

    private fun handleShare(i: Intent?) {
        if (i?.action != Intent.ACTION_SEND) return
        val urls = Store.extractUrls(i.getStringExtra(Intent.EXTRA_TEXT))
        i.action = null
        if (urls.isEmpty()) { toast("No link found in what you shared"); return }
        if (Store.auto(this)) {
            startDownload(urls)
            toast("Downloading…")
            moveTaskToBack(true)
        } else {
            addLinks(urls)
        }
    }

    private fun addLinks(urls: List<String>) {
        val existing = links.text.toString().trim()
        links.setText((if (existing.isEmpty()) "" else "$existing\n") + urls.joinToString("\n"))
    }

    private fun startDownload(urls: List<String>) {
        DownloadService.start(this, urls, Store.mode(this), Store.playlist(this))
    }

    private fun renderHistory() {
        history.removeAllViews()
        val items = Store.history(this)
        if (items.isEmpty()) {
            history.addView(TextView(this).apply {
                text = "No downloads yet."
                setTextColor(0xFF5A6275.toInt())
                setPadding(0, 16, 0, 16)
            })
            return
        }
        val fmt = SimpleDateFormat("d MMM, HH:mm", Locale.getDefault())
        items.forEach { item ->
            history.addView(TextView(this).apply {
                val icon = if (item.ok) "✓" else "✗"
                val kind = if (item.mode == "mp3") "MP3" else if (item.mode == "best") "Video" else "${item.mode}p"
                text = "$icon  ${item.title}\n     $kind · ${fmt.format(Date(item.time))}"
                setTextColor(if (item.ok) 0xFFE6E9F0.toInt() else 0xFFFF7A7A.toInt())
                textSize = 13f
                setPadding(0, 18, 0, 18)
                setOnClickListener {
                    getSystemService(ClipboardManager::class.java).setPrimaryClip(ClipData.newPlainText("link", item.url))
                    toast("Link copied")
                }
                setOnLongClickListener { addLinks(listOf(item.url)); toast("Added to box"); true }
            })
        }
    }

    private fun askPermissions() {
        val need = mutableListOf<String>()
        if (Build.VERSION.SDK_INT >= 33) need += Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT <= 28) need += Manifest.permission.WRITE_EXTERNAL_STORAGE
        val missing = need.filter { ContextCompat.checkSelfPermission(this, it) != PackageManager.PERMISSION_GRANTED }
        if (missing.isNotEmpty()) ActivityCompat.requestPermissions(this, missing.toTypedArray(), 1)
    }

    private fun toast(s: String) = Toast.makeText(this, s, Toast.LENGTH_SHORT).show()
}
