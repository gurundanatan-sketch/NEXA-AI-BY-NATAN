package com.natan.nexa.cloud

import android.text.Html
import com.natan.nexa.voice.Http
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * Pencarian langsung di myinstants.com (cadangan bila katalog Firebase belum berisi sound yang dicari).
 * Hanya nama & alamat MP3 yang diambil; suara diputar langsung dari myinstants.
 */
object MyInstants {
    private const val BASE = "https://www.myinstants.com"
    private val MP3 = Regex("play\\('([^']+?\\.mp3)'")
    private val LINK = Regex("class=\"instant-link[^\"]*\"[^>]*>([^<]+)</a>")
    private val TITLE = Regex("title=\"Play (.+?) sound\"")

    fun parse(html: String): JSONArray {
        val out = JSONArray()
        val seen = HashSet<String>()
        for (block in html.split("class=\"instant\"").drop(1)) {
            val mp3 = MP3.find(block)?.groupValues?.get(1) ?: continue
            val raw = LINK.find(block)?.groupValues?.get(1) ?: TITLE.find(block)?.groupValues?.get(1) ?: continue
            val name = Html.fromHtml(raw, Html.FROM_HTML_MODE_LEGACY).toString().trim()
            val url = if (mp3.startsWith("http")) mp3 else BASE + mp3
            if (name.isNotBlank() && seen.add(url)) out.put(JSONObject().put("n", name).put("u", url))
        }
        return out
    }

    fun search(query: String): JSONArray {
        val url = "$BASE/en/search/?name=" + URLEncoder.encode(query.trim(), "UTF-8")
        val html = String(Http.get(url, mapOf("User-Agent" to "Mozilla/5.0 (Linux; Android 14) NEXA-AI"), 25_000))
        return parse(html)
    }
}
