package com.natan.nexa.media

import android.content.ContentValues
import android.content.Context
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import android.util.Base64
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/**
 * - generateImage(): langsung dari HP ke Gemini (Nano Banana 2, gemini-3.1-flash-image)
 * - webSearch(): Google Search grounding untuk info terkini
 * Hasil gambar/video disimpan ke Galeri (Pictures/Nexa, Movies/Nexa).
 */
class MediaClient(
    private val context: Context,
    private val apiKey: String,
    private val textModel: String,
    private val imageModel: String,
    private val backendUrl: String,
    private val backendToken: String,
) {
    companion object {
        private const val API = "https://generativelanguage.googleapis.com/v1beta"

        /** Simpan ke Galeri (Pictures/NEXA atau Movies/NEXA). */
        fun saveToGallery(context: Context, bytes: ByteArray, name: String, mime: String, isVideo: Boolean) {
            if (Build.VERSION.SDK_INT >= 29) {
                val values = ContentValues().apply {
                    put(MediaStore.MediaColumns.DISPLAY_NAME, name)
                    put(MediaStore.MediaColumns.MIME_TYPE, mime)
                    put(MediaStore.MediaColumns.RELATIVE_PATH,
                        (if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES) + "/NEXA")
                }
                val collection = if (isVideo) MediaStore.Video.Media.EXTERNAL_CONTENT_URI
                else MediaStore.Images.Media.EXTERNAL_CONTENT_URI
                val uri = context.contentResolver.insert(collection, values)
                    ?: throw RuntimeException("Tidak bisa menyimpan ke Galeri")
                context.contentResolver.openOutputStream(uri)?.use { it.write(bytes) }
            } else {
                // Android 8–9: simpan di folder aplikasi
                val dir = context.getExternalFilesDir(if (isVideo) Environment.DIRECTORY_MOVIES else Environment.DIRECTORY_PICTURES)
                File(dir, name).writeBytes(bytes)
            }
        }
    }

    // ------------------------------------------------------------------ SEARCH
    /**
     * Pencarian ala "konektor": Live memanggil alat google_search, aplikasi yang mencarikan.
     * Jenjang otomatis: 1) Gemini 2.5 Flash + Google Search (kunci pengguna, tier gratis)
     *                   2) Gemini 2.5 Flash-Lite + Google Search
     *                   3) DuckDuckGo + Wikipedia (gratis, tanpa kunci)
     */
    suspend fun webSearch(query: String): String = withContext(Dispatchers.IO) {
        for (model in listOf("gemini-2.5-flash", "gemini-2.5-flash-lite")) {
            try {
                val r = groundedSearch(model, query)
                if (r.isNotBlank()) return@withContext r
            } catch (_: Exception) { /* kuota habis / gagal → jenjang berikutnya */ }
        }
        val free = listOf(
            try { duckDuckGo(query) } catch (_: Exception) { "" },
            try { wikipedia(query) } catch (_: Exception) { "" },
        ).filter { it.isNotBlank() }
        if (free.isEmpty()) "GAGAL: pencarian sedang tidak tersedia. Jawab dari pengetahuanmu dan bilang mungkin belum terbaru."
        else free.joinToString("\n") + "\n(Catatan: hasil dari sumber cadangan; untuk berita sangat baru mungkin belum lengkap.)"
    }

    private fun groundedSearch(model: String, query: String): String {
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user")
                .put("parts", JSONArray().put(JSONObject().put("text",
                    "Cari dan jawab singkat, akurat, dalam bahasa Indonesia (maks. 5 kalimat): $query")))))
            .put("tools", JSONArray().put(JSONObject().put("googleSearch", JSONObject())))
        val resp = JSONObject(String(http("$API/models/$model:generateContent", body, mapOf("x-goog-api-key" to apiKey))))
        val cand = resp.optJSONArray("candidates")?.optJSONObject(0) ?: return ""
        val parts = cand.optJSONObject("content")?.optJSONArray("parts")
        val answer = (0 until (parts?.length() ?: 0)).joinToString(" ") {
            parts!!.optJSONObject(it)?.optString("text", "") ?: ""
        }.trim()
        if (answer.isBlank()) return ""
        val chunks = cand.optJSONObject("groundingMetadata")?.optJSONArray("groundingChunks")
        val sources = (0 until (chunks?.length() ?: 0)).mapNotNull {
            chunks!!.optJSONObject(it)?.optJSONObject("web")?.optString("title")?.takeIf { t -> t.isNotBlank() }
        }.distinct().take(4)
        return if (sources.isEmpty()) answer else "$answer\nSumber: ${sources.joinToString(", ")}"
    }

    /**
     * Rujukan teologi & arti istilah dari sumber resmi/terpercaya saja (teolog, lembaga agama, kamus resmi).
     * Memakai Gemini 2.5 Flash + Google Search, lalu sumber disaring ke daftar situs tepercaya.
     */
    suspend fun religiousReference(question: String, sites: List<String>): String = withContext(Dispatchers.IO) {
        val siteHint = sites.joinToString(" OR ") { "site:$it" }
        val prompt = "Jawab dalam bahasa Indonesia, ringkas tapi lengkap (maks. 8 kalimat), berdasarkan SUMBER RESMI dan " +
            "TEPERCAYA saja (lembaga agama resmi, kamus/ensiklopedia Alkitab atau Al-Qur'an, buku & tulisan teolog/ulama " +
            "yang diakui). Utamakan situs berikut sesuai urutan: ${sites.joinToString(", ")}. Sebut nama tokoh/teolog/" +
            "ulama/buku yang dikutip bila ada, dan sebutkan bila ada perbedaan pandangan. Jangan mengarang. " +
            "Pertanyaan: $question\nPetunjuk pencarian: $question ($siteHint)"
        for (model in listOf("gemini-2.5-flash", "gemini-2.5-flash-lite")) {
            try {
                val body = JSONObject()
                    .put("contents", JSONArray().put(JSONObject().put("role", "user")
                        .put("parts", JSONArray().put(JSONObject().put("text", prompt)))))
                    .put("tools", JSONArray().put(JSONObject().put("googleSearch", JSONObject())))
                val resp = JSONObject(String(http("$API/models/$model:generateContent", body, mapOf("x-goog-api-key" to apiKey))))
                val cand = resp.optJSONArray("candidates")?.optJSONObject(0) ?: continue
                val parts = cand.optJSONObject("content")?.optJSONArray("parts")
                val answer = (0 until (parts?.length() ?: 0)).joinToString(" ") { parts!!.optJSONObject(it)?.optString("text", "") ?: "" }.trim()
                if (answer.isBlank()) continue
                val chunks = cand.optJSONObject("groundingMetadata")?.optJSONArray("groundingChunks")
                val all = (0 until (chunks?.length() ?: 0)).mapNotNull { chunks!!.optJSONObject(it)?.optJSONObject("web") }
                    .map { it.optString("title") }.filter { it.isNotBlank() }.distinct()
                val trusted = all.filter { t -> sites.any { site -> t.contains(site.removePrefix("www."), true) } }
                val src = (trusted.ifEmpty { all }).take(5)
                return@withContext answer + (if (src.isNotEmpty()) "\nSumber: ${src.joinToString(", ")}" else "") +
                    (if (trusted.isEmpty() && all.isNotEmpty()) "\n(Catatan: sumber di atas bukan dari daftar situs resmi — sampaikan dengan hati-hati.)" else "")
            } catch (_: Exception) { }
        }
        "GAGAL: rujukan belum bisa diambil (kuota/jaringan). Jelaskan secara umum dan katakan jujur bahwa belum dicek ke sumber resmi."
    }

    private fun enc(q: String) = java.net.URLEncoder.encode(q.trim(), "UTF-8")
    private val UA = mapOf("User-Agent" to "NEXA-AI/8 (Android; asisten tunanetra)")

    /** DuckDuckGo Instant Answer (gratis, tanpa kunci). */
    private fun duckDuckGo(q: String): String {
        val j = JSONObject(String(httpGet("https://api.duckduckgo.com/?q=${enc(q)}&format=json&no_html=1&skip_disambig=1&kl=id-id", UA)))
        val text = j.optString("AbstractText").ifBlank { j.optString("Answer") }.ifBlank {
            j.optJSONArray("RelatedTopics")?.optJSONObject(0)?.optString("Text").orEmpty()
        }.trim()
        if (text.isBlank()) return ""
        val src = j.optString("AbstractSource").ifBlank { "DuckDuckGo" }
        return "${text.take(700)}\nSumber: $src"
    }

    /** Wikipedia bahasa Indonesia (cadangan bahasa Inggris), gratis tanpa kunci. */
    private fun wikipedia(q: String): String {
        for (lang in listOf("id", "en")) {
            val s = JSONObject(String(httpGet("https://$lang.wikipedia.org/w/api.php?action=query&list=search&srlimit=1&format=json&srsearch=${enc(q)}", UA)))
            val title = s.optJSONObject("query")?.optJSONArray("search")?.optJSONObject(0)?.optString("title").orEmpty()
            if (title.isBlank()) continue
            val sum = JSONObject(String(httpGet("https://$lang.wikipedia.org/api/rest_v1/page/summary/${enc(title).replace("+", "%20")}", UA)))
            val text = sum.optString("extract").trim()
            if (text.isNotBlank()) return "${text.take(900)}\nSumber: Wikipedia ($title)"
        }
        return ""
    }

    // ------------------------------------------------------------------ IMAGE
    suspend fun generateImage(prompt: String, enhance: Boolean = true): String = withContext(Dispatchers.IO) {
        val finalPrompt = if (enhance) enhancePrompt(prompt) else prompt
        val body = JSONObject().put("model", imageModel).put("input", "$finalPrompt. No text, no watermark.")
        val resp = JSONObject(String(http("$API/interactions", body, mapOf("x-goog-api-key" to apiKey))))
        val (mime, b64) = lastOutput(resp, "image")
            ?: return@withContext "GAGAL: model tidak mengembalikan gambar"
        val ext = if (mime.contains("jpeg")) "jpg" else "png"
        val name = "nexa_${System.currentTimeMillis()}.$ext"
        val bytes = Base64.decode(b64, Base64.DEFAULT)
        saveToGallery(bytes, name, mime, isVideo = false)
        "OK: gambar disimpan di Galeri (Pictures/NEXA/$name)"
    }

    /** Perkaya prompt singkat menjadi prompt fotografi detail. */
    private fun enhancePrompt(p: String): String = try {
        val body = JSONObject().put("contents", JSONArray().put(JSONObject().put("role", "user")
            .put("parts", JSONArray().put(JSONObject().put("text",
                "Ubah permintaan gambar ini menjadi prompt fotografi bahasa Inggris yang detail (subjek, suasana, " +
                    "pencahayaan, lensa, komposisi, photorealistic, sangat detail). Balas HANYA prompt-nya.\n\n$p")))))
        val resp = JSONObject(String(http("$API/models/$textModel:generateContent", body, mapOf("x-goog-api-key" to apiKey))))
        val parts = resp.getJSONArray("candidates").getJSONObject(0).getJSONObject("content").getJSONArray("parts")
        (0 until parts.length()).joinToString(" ") { parts.getJSONObject(it).optString("text") }.trim().ifBlank { p }
    } catch (e: Exception) { p }

    // ------------------------------------------------------------------ HELPERS
    /** Cari konten terakhir bertipe [type] di steps[].content[] (format Interactions API). */
    private fun lastOutput(resp: JSONObject, type: String): Pair<String, String>? {
        resp.optJSONObject("output_$type")?.let { o ->
            val d = o.optString("data"); if (d.isNotEmpty()) return o.optString("mime_type", "image/png") to d
        }
        var found: Pair<String, String>? = null
        val steps = resp.optJSONArray("steps") ?: return null
        for (i in 0 until steps.length()) {
            val content = steps.optJSONObject(i)?.optJSONArray("content") ?: continue
            for (j in 0 until content.length()) {
                val c = content.optJSONObject(j) ?: continue
                if (c.optString("type") == type && c.optString("data").isNotEmpty())
                    found = c.optString("mime_type", "image/png") to c.optString("data")
            }
        }
        return found
    }

    private fun saveToGallery(bytes: ByteArray, name: String, mime: String, isVideo: Boolean) =
        saveToGallery(context, bytes, name, mime, isVideo)

    private fun http(url: String, body: JSONObject, headers: Map<String, String>): ByteArray {
        val c = com.natan.nexa.Route.open(url, headers).apply {
            requestMethod = "POST"; doOutput = true
            connectTimeout = 20_000; readTimeout = 180_000
            setRequestProperty("Content-Type", "application/json")
        }
        c.outputStream.use { it.write(body.toString().toByteArray()) }
        return read(c)
    }

    private fun httpGet(url: String, headers: Map<String, String>): ByteArray {
        val c = com.natan.nexa.Route.open(url, headers).apply {
            connectTimeout = 20_000; readTimeout = 180_000
        }
        return read(c)
    }

    private fun read(c: HttpURLConnection): ByteArray {
        val code = c.responseCode
        if (code !in 200..299) {
            val e = c.errorStream?.bufferedReader()?.use { it.readText() } ?: ""
            throw RuntimeException("HTTP $code ${e.take(200)}")
        }
        return c.inputStream.use { it.readBytes() }
    }
}
