package com.natan.nexa.agent

import android.content.Context
import android.net.Uri
import android.provider.OpenableColumns
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import com.tom_roush.pdfbox.io.MemoryUsageSetting
import com.tom_roush.pdfbox.pdmodel.PDDocument
import com.tom_roush.pdfbox.text.PDFTextStripper
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Pustaka pribadi: buku (PDF/TXT) milik pengguna sendiri yang ditambahkan dari HP-nya.
 * Teks diekstrak di HP lalu disimpan di penyimpanan internal aplikasi (tidak diunggah ke mana pun,
 * tidak ikut di APK). Nona hanya membacanya saat pengguna bertanya tentang pandangan/pendapat
 * penulis buku tersebut (alat "pustaka_cari").
 */
object Library {

    /** Panduan menjawab — dikirim bersama hasil pustaka_cari (tidak membebani prompt utama). */
    const val GUIDE = "PANDUAN: sampaikan sebagai pendapat penulis (\"Menurut [penulis] dalam buku [judul], halaman PDF ke-…\"), " +
        "bukan fakta. Jangan ikut menghina agama/kelompok mana pun, jangan menambah dari ingatan. Bila tidak ditemukan, " +
        "katakan jujur. Bila diminta, cek ayat/hadits yang dikutip penulis dengan alat quran/hadits/alkitab agar pengguna " +
        "bisa membandingkan sendiri."

    private const val PAGE_SEP = '\u000C'   // pemisah halaman di file teks

    private fun dir(ctx: Context) = File(ctx.filesDir, "pustaka").apply { mkdirs() }
    private fun indexFile(ctx: Context) = File(dir(ctx), "index.json")

    @Synchronized fun list(ctx: Context): JSONArray =
        try { JSONArray(indexFile(ctx).readText()) } catch (e: Exception) { JSONArray() }

    @Synchronized private fun saveList(ctx: Context, a: JSONArray) = indexFile(ctx).writeText(a.toString())

    private val cache = HashMap<String, List<String>>()

    private fun pages(ctx: Context, id: String): List<String> = synchronized(cache) {
        cache.getOrPut(id) { File(dir(ctx), "$id.txt").readText().split(PAGE_SEP) }
    }

    private fun displayName(ctx: Context, uri: Uri): String = try {
        ctx.contentResolver.query(uri, arrayOf(OpenableColumns.DISPLAY_NAME), null, null, null)?.use {
            if (it.moveToFirst()) it.getString(0) else null
        } ?: "buku"
    } catch (e: Exception) { "buku" }

    /** Judul rapi dari nama file: "Buku_Christian_Prince_The_Deception.pdf" → "Buku Christian Prince The Deception". */
    private fun niceTitle(name: String) = name.substringBeforeLast('.')
        .replace(Regex("^[0-9a-f]{6,10}-"), "")
        .replace(Regex("[_\\-]+"), " ").replace(Regex("\\s*\\(\\d+\\)|\\s+\\d$"), "").trim()
        .ifBlank { "Buku" }

    private fun guessAuthor(title: String, meta: String?): String {
        if (Regex("christian\\s*prince", RegexOption.IGNORE_CASE).containsMatchIn(title)) return "Christian Prince"
        val m = meta?.trim().orEmpty()
        return if (m.length in 3..60 && !m.contains("www") && !m.contains(".com") && !m.contains("forindonesia")) m else ""
    }

    /**
     * Ekstrak teks dari PDF/TXT pilihan pengguna. [progress] dipanggil (halaman, total).
     * Mengembalikan objek buku, atau melempar Exception dengan pesan yang bisa dibacakan.
     */
    fun importBook(ctx: Context, uri: Uri, progress: (Int, Int) -> Unit): JSONObject {
        val name = displayName(ctx, uri)
        val id = "b" + System.currentTimeMillis()
        val out = File(dir(ctx), "$id.txt")
        var title = niceTitle(name)
        var author = ""
        var total = 0
        var words = 0
        if (name.endsWith(".txt", true)) {
            val text = ctx.contentResolver.openInputStream(uri)!!.bufferedReader().use { it.readText() }
            // TXT: potong per ±3000 huruf sebagai "halaman"
            val chunks = text.chunked(3000)
            total = chunks.size
            out.writeText(chunks.joinToString(PAGE_SEP.toString()))
            words = text.split(Regex("\\s+")).size
            author = guessAuthor(title, null)
        } else {
            PDFBoxResourceLoader.init(ctx.applicationContext)
            val tmp = File(ctx.cacheDir, "import_$id.pdf")
            ctx.contentResolver.openInputStream(uri)!!.use { inp -> tmp.outputStream().use { inp.copyTo(it) } }
            try {
                PDDocument.load(tmp, MemoryUsageSetting.setupTempFileOnly()).use { doc ->
                    total = doc.numberOfPages
                    val info = doc.documentInformation
                    info?.title?.trim()?.takeIf { it.length in 4..120 && !it.startsWith("Microsoft") }?.let { title = it }
                    author = guessAuthor(title + " " + name, info?.author)
                    val strip = PDFTextStripper()
                    out.bufferedWriter().use { w ->
                        for (p in 1..total) {
                            strip.startPage = p; strip.endPage = p
                            val t = try { strip.getText(doc) } catch (e: Exception) { "" }
                            words += t.split(Regex("\\s+")).count { it.isNotBlank() }
                            if (p > 1) w.write(PAGE_SEP.code)
                            w.write(t.replace(PAGE_SEP, ' '))
                            if (p % 10 == 0 || p == total) progress(p, total)
                        }
                    }
                }
            } finally { tmp.delete() }
        }
        if (words < 30 * maxOf(1, total / 20)) {
            out.delete()
            throw IllegalStateException("Buku ini hasil scan (gambar), jadi teksnya tidak bisa dibaca. Pakai PDF yang teksnya bisa diblok/disalin.")
        }
        val book = JSONObject().put("id", id).put("title", title).put("author", author)
            .put("pages", total).put("words", words).put("file", name).put("added", System.currentTimeMillis())
        val a = list(ctx); a.put(book); saveList(ctx, a)
        return book
    }

    fun update(ctx: Context, id: String, title: String, author: String) {
        val a = list(ctx)
        for (i in 0 until a.length()) {
            val b = a.getJSONObject(i)
            if (b.getString("id") == id) {
                if (title.isNotBlank()) b.put("title", title.trim())
                b.put("author", author.trim())
            }
        }
        saveList(ctx, a)
    }

    fun remove(ctx: Context, id: String) {
        val a = list(ctx); val keep = JSONArray()
        for (i in 0 until a.length()) a.getJSONObject(i).let { if (it.getString("id") != id) keep.put(it) }
        saveList(ctx, keep)
        File(dir(ctx), "$id.txt").delete()
        synchronized(cache) { cache.remove(id) }
    }

    /** Ringkasan isi pustaka untuk Nona. */
    fun describe(ctx: Context): String {
        val a = list(ctx)
        if (a.length() == 0) return "Pustaka pribadi masih kosong. Pengguna bisa menambah buku di Pengaturan → Pustaka pribadi."
        return "Isi pustaka pribadi pengguna:\n" + (0 until a.length()).joinToString("\n") {
            val b = a.getJSONObject(it)
            "- \"${b.getString("title")}\" oleh ${b.optString("author").ifBlank { "(penulis belum diisi)" }}, ${b.optInt("pages")} halaman"
        }
    }

    /** Daftar buku untuk dimasukkan ke prompt sistem (pengetahuan tetap). Kosong bila pustaka kosong. */
    fun knowledge(ctx: Context): String {
        val a = list(ctx)
        if (a.length() == 0) return ""
        return (0 until a.length()).joinToString("\n") {
            val b = a.getJSONObject(it)
            "- \"${b.getString("title")}\" — ${b.optString("author").ifBlank { "penulis belum diisi" }} (${b.optInt("pages")} halaman)"
        }
    }

    private val STOP = setOf("yang", "dan", "di", "ke", "dari", "itu", "ini", "apa", "apakah", "bagaimana", "tentang",
        "menurut", "pandangan", "pendapat", "dalam", "buku", "untuk", "dengan", "adalah", "kata", "soal", "mengenai",
        "atau", "juga", "ada", "tidak", "bisa", "kenapa", "mengapa", "siapa", "dia", "nya", "the", "of", "and", "penulis")

    private fun norm(s: String) = s.lowercase().replace(Regex("[^\\p{L}\\p{N}\\s]"), " ")

    /**
     * Cari bagian buku yang paling relevan. [author] / [book] opsional untuk menyaring.
     * Mengembalikan kutipan halaman + nama buku + nomor halaman.
     */
    fun search(ctx: Context, query: String, author: String = "", book: String = "", max: Int = 4): String {
        val all = list(ctx)
        if (all.length() == 0) return "TIDAK ADA BUKU di pustaka pengguna. Cari pandangan penulis itu di internet dengan google_search " +
            "(debat, tulisan, video resminya), lalu sampaikan sebagai pendapatnya + sebut sumbernya."
        val books = (0 until all.length()).map { all.getJSONObject(it) }.filter { b ->
            (author.isBlank() || norm(b.optString("author")).contains(norm(author).trim()) ||
                norm(b.optString("title")).contains(norm(author).trim())) &&
                (book.isBlank() || norm(b.optString("title")).contains(norm(book).trim()))
        }
        if (books.isEmpty()) return "TIDAK ADA BUKU penulis/judul itu di pustaka. Cari pandangannya di internet dengan google_search, " +
            "sampaikan sebagai pendapat penulis + sebut sumbernya.\n" + describe(ctx)
        val authorWords = (norm(author) + " " + books.joinToString(" ") { norm(it.optString("author")) })
            .split(Regex("\\s+")).filter { it.isNotBlank() }.toSet()
        val terms = norm(query).split(Regex("\\s+")).filter { it.length >= 3 && it !in STOP && it !in authorWords }.distinct()
        if (terms.isEmpty()) return describe(ctx)
        val phrase = norm(query).trim().replace(Regex("\\s+"), " ")

        data class Hit(val b: JSONObject, val page: Int, val score: Double, val text: String)
        val hits = ArrayList<Hit>()
        for (b in books) {
            val pgs = try { pages(ctx, b.getString("id")) } catch (e: Exception) { continue }
            pgs.forEachIndexed { i, raw ->
                val t = norm(raw)
                if (t.length < 40) return@forEachIndexed
                var s = 0.0; var found = 0
                for (term in terms) {
                    var c = 0; var k = t.indexOf(term)
                    while (k >= 0 && c < 20) { c++; k = t.indexOf(term, k + term.length) }
                    if (c > 0) { found++; s += 1 + Math.log(c.toDouble()) }
                }
                if (found == 0) return@forEachIndexed
                s *= found.toDouble() / terms.size          // utamakan halaman yang memuat banyak kata kunci
                if (phrase.length > 8 && t.contains(phrase)) s += 3
                hits.add(Hit(b, i + 1, s, raw))
            }
        }
        if (hits.isEmpty()) return "TIDAK DITEMUKAN: kata kunci itu tidak ada di buku pustaka. Katakan jujur bahwa di buku " +
            "yang tersedia tidak ditemukan pembahasan itu (jangan mengarang). Boleh tawarkan mencari pandangan penulis itu " +
            "di internet dengan google_search.\n" + describe(ctx)
        val top = hits.sortedByDescending { it.score }.take(max)
        return buildString {
            append("KUTIPAN PUSTAKA PRIBADI (ini PENDAPAT penulis, bukan fakta yang disepakati):\n")
            for (h in top) {
                val body = h.text.replace(Regex("[ \\t]+"), " ").replace(Regex("\\n{2,}"), "\n").trim().take(1800)
                append("\n=== \"${h.b.getString("title")}\" — ${h.b.optString("author").ifBlank { "penulis tidak diketahui" }}, halaman PDF ke-${h.page} ===\n")
                append(body).append('\n')
            }
        }
    }
}
