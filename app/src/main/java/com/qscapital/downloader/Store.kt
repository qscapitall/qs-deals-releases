package com.qscapital.downloader

import android.content.Context
import kotlinx.coroutines.flow.MutableStateFlow
import org.json.JSONArray
import org.json.JSONObject

/** Live status shared between the service and the screen. */
data class Status(val text: String = "", val progress: Int = -1, val busy: Boolean = false)

object Bus {
    val status = MutableStateFlow(Status())
    val historyVersion = MutableStateFlow(0)
}

data class HistoryItem(val title: String, val url: String, val mode: String, val time: Long, val ok: Boolean)

object Store {
    private fun p(c: Context) = c.getSharedPreferences("qs", Context.MODE_PRIVATE)

    fun mode(c: Context) = p(c).getString("mode", "best")!!
    fun setMode(c: Context, v: String) = p(c).edit().putString("mode", v).apply()
    fun playlist(c: Context) = p(c).getBoolean("playlist", false)
    fun setPlaylist(c: Context, v: Boolean) = p(c).edit().putBoolean("playlist", v).apply()
    fun auto(c: Context) = p(c).getBoolean("auto", false)
    fun setAuto(c: Context, v: Boolean) = p(c).edit().putBoolean("auto", v).apply()
    fun lastUpdate(c: Context) = p(c).getLong("lastUpdate", 0L)
    fun setLastUpdate(c: Context, v: Long) = p(c).edit().putLong("lastUpdate", v).apply()

    fun history(c: Context): List<HistoryItem> {
        val arr = JSONArray(p(c).getString("history", "[]"))
        return (0 until arr.length()).map {
            val o = arr.getJSONObject(it)
            HistoryItem(o.optString("t"), o.optString("u"), o.optString("m"), o.optLong("d"), o.optBoolean("ok"))
        }
    }

    @Synchronized
    fun addHistory(c: Context, item: HistoryItem) {
        val list = listOf(item) + history(c)
        val arr = JSONArray()
        list.take(100).forEach {
            arr.put(JSONObject().put("t", it.title).put("u", it.url).put("m", it.mode).put("d", it.time).put("ok", it.ok))
        }
        p(c).edit().putString("history", arr.toString()).apply()
        Bus.historyVersion.value++
    }

    fun clearHistory(c: Context) {
        p(c).edit().putString("history", "[]").apply()
        Bus.historyVersion.value++
    }

    private val urlRegex = Regex("""https?://[^\s"'<>]+""")
    fun extractUrls(text: String?): List<String> =
        urlRegex.findAll(text ?: "").map { it.value.trimEnd('.', ',', ')', ']') }.distinct().toList()
}
