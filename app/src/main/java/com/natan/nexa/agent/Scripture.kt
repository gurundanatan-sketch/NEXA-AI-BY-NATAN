package com.natan.nexa.agent

import android.text.Html
import com.natan.nexa.voice.Http
import org.json.JSONArray
import org.json.JSONObject
import java.net.URLEncoder

/**
 * "Konektor" kitab suci: ayat diambil dari sumber aslinya, bukan dikarang AI.
 *  - Alkitab: Indonesian Modern Bible / IMB (myimb.id, bawaan), Terjemahan Baru / TB (data SABDA),
 *             versi lain lewat pencarian web (cadangan).
 *  - Al-Qur'an: terjemahan Kementerian Agama RI (api.alquran.cloud, edisi id.indonesian) + tafsir ringkas (equran.id).
 *  - Hadits: 9 kitab imam dengan terjemahan Indonesia (api.hadith.gading.dev).
 * Semua gratis tanpa kunci. Gagal → pesan jelas, Nona diminta jujur & tidak mengarang.
 */
object Scripture {

    /** Panduan menjelaskan nama-nama ilahi untuk pengguna IMB (ikut di hasil kamus_alkitab). */
    const val IMB_NAMES_GUIDE = """PANDUAN (pengguna Alkitab IMB): jelaskan nama ilahi (Elohim, YAHWEH/YHWH, El, Eloah, Adonai, El Shaddai)
SECARA MENDALAM dari bahasa aslinya: tulisan Ibrani (mis. אֱלֹהִים, יהוה), cara baca, akar kata, bentuk tunggal/jamak,
nomor Strong (Elohim H430, YHWH H3068, El H410, Eloah H433, Adonai H136), contoh pemakaian di ayat (ambil dengan alat alkitab),
makna menurut leksikon di atas, dan penjelasan IMB (rujukan_agama, myimb.id diutamakan).
JANGAN menerjemahkan atau menyamakan Elohim maupun YAHWEH dengan kata "Allah"; pakai istilah aslinya atau padanan IMB.
Sampaikan lebih dulu pandangan IMB dan teolog yang sejalan: Elohim dan Allah dua kata berbeda, YAHWEH nama pribadi yang tidak
sama dengan kata Allah. Sebut sumber tiap penjelasan. Bila ditanya perbedaan pendapat, sampaikan netral sebagai pandangan ahli lain."""

    private val UA = mapOf("User-Agent" to "NONA-AI/8 (Android; asisten tunanetra)")
    private fun enc(s: String) = URLEncoder.encode(s.trim(), "UTF-8").replace("+", "%20")
    private fun get(url: String) = String(Http.get(url, UA, 25_000))
    private fun norm(s: String) = s.lowercase().replace(Regex("[^a-z0-9]"), "")

    // ================================================================ ALKITAB
    val VERSIONS = linkedMapOf(
        "imb" to "Indonesian Modern Bible (YAKIN)", "tb" to "Terjemahan Baru (LAI)", "ayt" to "Alkitab Yang Terbuka",
        "bis" to "Bahasa Indonesia Sehari-hari", "tsi" to "Terjemahan Sederhana Indonesia", "vmd" to "Versi Mudah Dibaca",
        "fayh" to "Firman Allah Yang Hidup", "tl" to "Terjemahan Lama", "kskk" to "Kitab Suci Komunitas Kristiani",
    )

    /** 66 kitab: nama Indonesia → singkatan SABDA (dipakai juga untuk mengenali nama panggilan). */
    private val BOOKS = linkedMapOf(
        "Kejadian" to "Kej", "Keluaran" to "Kel", "Imamat" to "Im", "Bilangan" to "Bil", "Ulangan" to "Ul",
        "Yosua" to "Yos", "Hakim-hakim" to "Hak", "Rut" to "Rut", "1 Samuel" to "1Sam", "2 Samuel" to "2Sam",
        "1 Raja-raja" to "1Raj", "2 Raja-raja" to "2Raj", "1 Tawarikh" to "1Taw", "2 Tawarikh" to "2Taw",
        "Ezra" to "Ezr", "Nehemia" to "Neh", "Ester" to "Est", "Ayub" to "Ayb", "Mazmur" to "Mzm", "Amsal" to "Ams",
        "Pengkhotbah" to "Pkh", "Kidung Agung" to "Kid", "Yesaya" to "Yes", "Yeremia" to "Yer", "Ratapan" to "Rat",
        "Yehezkiel" to "Yeh", "Daniel" to "Dan", "Hosea" to "Hos", "Yoel" to "Yl", "Amos" to "Am", "Obaja" to "Ob",
        "Yunus" to "Yun", "Mikha" to "Mi", "Nahum" to "Nah", "Habakuk" to "Hab", "Zefanya" to "Zef", "Hagai" to "Hag",
        "Zakharia" to "Za", "Maleakhi" to "Mal", "Matius" to "Mat", "Markus" to "Mrk", "Lukas" to "Luk",
        "Yohanes" to "Yoh", "Kisah Para Rasul" to "Kis", "Roma" to "Rm", "1 Korintus" to "1Kor", "2 Korintus" to "2Kor",
        "Galatia" to "Gal", "Efesus" to "Ef", "Filipi" to "Flp", "Kolose" to "Kol", "1 Tesalonika" to "1Tes",
        "2 Tesalonika" to "2Tes", "1 Timotius" to "1Tim", "2 Timotius" to "2Tim", "Titus" to "Tit", "Filemon" to "Flm",
        "Ibrani" to "Ibr", "Yakobus" to "Yak", "1 Petrus" to "1Ptr", "2 Petrus" to "2Ptr", "1 Yohanes" to "1Yoh",
        "2 Yohanes" to "2Yoh", "3 Yohanes" to "3Yoh", "Yudas" to "Yud", "Wahyu" to "Why",
    )
    private val ALIAS = mapOf("mazmurdaud" to "Mazmur", "kisahrasul" to "Kisah Para Rasul", "kis" to "Kisah Para Rasul",
        "kidung" to "Kidung Agung", "kidungagung" to "Kidung Agung", "wahyukepadayohanes" to "Wahyu",
        "hakim" to "Hakim-hakim", "hakimhakim" to "Hakim-hakim", "pengkhotbah" to "Pengkhotbah", "yohanes1" to "1 Yohanes")

    private fun book(name: String): String? {
        val n = norm(name.replace("I ", "1 ").replace("II ", "2 ").replace("III ", "3 "))
        BOOKS.keys.firstOrNull { norm(it) == n }?.let { return it }
        BOOKS.entries.firstOrNull { norm(it.value) == n }?.let { return it.key }
        ALIAS[n]?.let { return it }
        return BOOKS.keys.firstOrNull { norm(it).startsWith(n) && n.length >= 3 }
    }

    /** Urutan kitab 0 (Kejadian) – 65 (Wahyu) + nama bakunya; null bila tidak dikenal. */
    fun bookIndex(name: String): Pair<Int, String>? = book(name)?.let { b -> BOOKS.keys.indexOf(b) to b }

    /** verses: "16", "16-18", "" (seluruh pasal, dibatasi). */
    fun bible(bookName: String, chapter: Int, verses: String, version: String): String {
        val b = book(bookName) ?: return "GAGAL: kitab \"$bookName\" tidak dikenal. Sebutkan nama kitab Alkitab bahasa Indonesia."
        val (from, to) = range(verses)
        val ref = "$b $chapter" + (if (from > 0) ":$from" + (if (to > from) "-$to" else "") else "")
        val v = version.lowercase().ifBlank { "tb" }
        val result = try {
            when (v) {
                "imb" -> imb(b, chapter, verses)
                "tb" -> tb(b, chapter, from, to)
                else -> ""
            }
        } catch (e: Exception) { "" }
        if (result.isNotBlank()) return "$ref (${VERSIONS[v] ?: v.uppercase()}):\n$result"
        // cadangan: IMB/TB gagal → TB; versi lain → beri tahu agar dicari lewat google_search
        if (v != "tb") try {
            val t = tb(b, chapter, from, to)
            if (t.isNotBlank()) return "$ref (Terjemahan Baru — ${VERSIONS[v] ?: v.uppercase()} sedang tidak bisa diambil" +
                (if (v == "imb" && imbError.isNotBlank()) "; alasan teknis: $imbError" else "") +
                "). Katakan ke pengguna bahwa IMB sedang gagal diambil, lalu bacakan versi TB ini:\n$t"
        } catch (_: Exception) {}
        return "GAGAL: teks $ref tidak bisa diambil sekarang. Untuk versi ${v.uppercase()}, coba google_search " +
            "\"$ref ${VERSIONS[v] ?: v}\". Jangan mengutip dari ingatan — sampaikan jujur bila belum dapat."
    }

    private fun range(verses: String): Pair<Int, Int> {
        val m = Regex("(\\d+)\\s*(?:[-–]\\s*(\\d+))?").find(verses) ?: return 0 to 0
        val a = m.groupValues[1].toInt()
        val b = m.groupValues[2].toIntOrNull() ?: a
        return a to minOf(maxOf(a, b), a + 30)
    }

    /** Header seperti browser HP biasa — situs myimb.id (di balik Cloudflare) menolak pengenal aplikasi. */
    private val BROWSER = mapOf(
        "User-Agent" to "Mozilla/5.0 (Linux; Android 14; Pixel 8) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/131.0.0.0 Mobile Safari/537.36",
        "Accept" to "text/html,application/xhtml+xml,application/xml;q=0.9,*/*;q=0.8",
        "Accept-Language" to "id-ID,id;q=0.9,en;q=0.8")

    /** Alasan teknis terakhir IMB gagal (untuk dibacakan/diperbaiki). */
    @Volatile var imbError = ""

    /** Nama kitab yang mungkin dipakai myimb.id: "1 Korintus", "1Korintus", "I Korintus". */
    private fun imbNames(b: String): List<String> {
        val m = Regex("^([123]) (.+)$").find(b) ?: return listOf(b)
        val (n, rest) = m.destructured
        val roman = mapOf("1" to "I", "2" to "II", "3" to "III")[n]
        return listOf(b, "$n$rest", "$roman $rest")
    }

    private fun htmlText(h: String) = Html.fromHtml(h, Html.FROM_HTML_MODE_LEGACY).toString()
        .replace('\u00A0', ' ').replace(Regex("[ \\t]+"), " ").trim()

    /** Indonesian Modern Bible dari myimb.id (halaman web → teks ayat). */
    private fun imb(b: String, chapter: Int, verses: String): String {
        val v = verses.replace(" ", "").replace("–", "-")
        var lastErr = ""
        for (name in imbNames(b)) {
            val url = "https://myimb.id/bible/?book=${enc(name)}&chapter=$chapter" + (if (v.isNotBlank()) "&verse=${enc(v)}" else "")
            val raw = try { String(Http.get(url, BROWSER, 25_000)) } catch (e: Exception) {
                lastErr = e.message?.take(80) ?: "tidak tersambung"; continue
            }
            if (raw.contains("cf-challenge", true) || raw.contains("Just a moment", true)) { lastErr = "diblokir pemeriksaan Cloudflare"; continue }
            val body = imbBody(raw, name, chapter)
            if (body.isNotBlank()) { imbError = ""; return body }
            // Cadangan: teks ayat juga ada di meta description (untuk ayat tertentu)
            if (v.isNotBlank()) imbMeta(raw)?.let { imbError = ""; return it }
            lastErr = "teks ayat tidak ditemukan di halaman (kitab \"$name\")"
        }
        imbError = lastErr
        return ""
    }

    private fun imbMeta(raw: String): String? {
        val pats = listOf(
            Regex("(?is)<meta[^>]+(?:property|name)=[\"'](?:og:description|description|twitter:description)[\"'][^>]*content=\"([^\"]{25,})\""),
            Regex("(?is)<meta[^>]+content=\"([^\"]{25,})\"[^>]*(?:property|name)=[\"'](?:og:description|description|twitter:description)[\"']"))
        for (p in pats) p.find(raw)?.groupValues?.get(1)?.let { c ->
            val t = htmlText(c)
            if (t.count { it == ' ' } > 4 && !t.contains("Dapatkan, Pelajari", true)) return t
        }
        return null
    }

    private fun imbBody(raw: String, name: String, chapter: Int): String {
        val html = raw
            .replace(Regex("(?is)<(script|style|noscript|svg|select|nav|footer)[^>]*>.*?</\\1>"), " ")
            .replace(Regex("(?i)<br\\s*/?>|</(p|div|li|h\\d|tr|section|article|span|a|label)>"), "\n")
        val lines = htmlText(html).lines().map { it.trim() }.filter { it.isNotBlank() }
        // Awal: setelah kontrol pemilih terakhir ("Cari Kata", "Pilih", "Ketik", "Pasal", "Klik untuk mengganti ayat")
        val isCtrl = { l: String -> l.contains("Cari Kata", true) || l.equals("Ketik", true) || l.equals("Pilih", true) ||
            l.equals("Pasal", true) || l.contains("Klik untuk mengganti", true) }
        val stop = lines.indexOfFirst { it.contains("Baca Seluruh Pasal", true) || it.equals("Bagikan", true) }
            .let { if (it < 0) lines.size else it }
        var start = (0 until stop).lastOrNull { isCtrl(lines[it]) } ?: -1
        if (start < 0) start = lines.indexOfFirst { it.startsWith("$name $chapter", true) }
        if (start < 0) return ""
        // Akhir: baris sitasi "Kitab 3:16 (IMB)", "Baca Seluruh Pasal", atau "Bagikan"
        val end = (start + 1 until lines.size).firstOrNull { i ->
            val l = lines[i]
            (l.contains("(IMB)") && l.contains("$chapter")) || l.contains("Baca Seluruh Pasal", true) || l.equals("Bagikan", true)
        } ?: return ""
        val body = lines.subList(start + 1, end)
            .filterNot { it.matches(Regex("[\\d\\s*]+")) && it.length > 3 }   // deretan nomor pasal
            .joinToString(" ").replace(Regex("\\s+"), " ").trim()
        return if (body.length > 25 && body.count { it == ' ' } > 4) body.take(3500) else ""
    }

    /** Terjemahan Baru dari data SABDA (beeble.vercel.app). */
    private fun tb(b: String, chapter: Int, from: Int, to: Int): String {
        val j = JSONObject(get("https://beeble.vercel.app/api/v1/passage/${enc(BOOKS[b] ?: b)}/$chapter"))
        val arr = j.optJSONObject("data")?.optJSONArray("verses") ?: return ""
        val out = StringBuilder()
        for (i in 0 until arr.length()) {
            val o = arr.getJSONObject(i)
            if (o.optString("type") != "content") continue
            val n = o.optInt("verse")
            if (from > 0 && (n < from || n > to)) continue
            out.append(n).append(". ").append(o.optString("content").trim()).append(' ')
            if (from == 0 && n >= 40) { out.append("…(pasal berlanjut)"); break }
        }
        return out.toString().trim()
    }

    // ================================================================ AL-QUR'AN
    /** Ayat Al-Qur'an (Arab + terjemahan Kemenag). surah 1–114; ayat "183" atau "1-7". */
    fun quran(surah: Int, verses: String, tafsir: Boolean): String {
        if (surah !in 1..114) return "GAGAL: nomor surah harus 1–114."
        val (from0, to0) = range(verses)
        val from = if (from0 == 0) 1 else from0
        val to = minOf(if (from0 == 0) from + 6 else to0, from + 14)
        val out = StringBuilder()
        var name = ""
        for (a in from..to) {
            val j = try { JSONObject(get("https://api.alquran.cloud/v1/ayah/$surah:$a/editions/quran-uthmani,id.indonesian")) }
                catch (e: Exception) { if (a == from) return "GAGAL: ayat QS $surah:$a tidak bisa diambil sekarang (${e.message?.take(60)}). Jangan mengutip dari ingatan." else break }
            val d = j.optJSONArray("data") ?: break
            var arab = ""; var id = ""
            for (i in 0 until d.length()) {
                val e = d.getJSONObject(i)
                val ed = e.optJSONObject("edition")?.optString("identifier").orEmpty()
                if (name.isBlank()) name = e.optJSONObject("surah")?.optString("englishName").orEmpty()
                if (ed == "quran-uthmani") arab = e.optString("text") else id = e.optString("text")
            }
            out.append("Ayat $a: ").append(id.trim())
            if (to - from < 3 && arab.isNotBlank()) out.append(" [Arab: ").append(arab.trim()).append("]")
            out.append('\n')
        }
        if (out.isEmpty()) return "GAGAL: ayat tidak ditemukan."
        if (tafsir) try {
            val t = JSONObject(get("https://equran.id/api/v2/tafsir/$surah")).optJSONObject("data")?.optJSONArray("tafsir")
            val parts = (0 until (t?.length() ?: 0)).map { t!!.getJSONObject(it) }
                .filter { it.optInt("ayat") in from..minOf(to, from + 2) }
                .joinToString("\n") { "Tafsir ayat ${it.optInt("ayat")}: " + it.optString("teks").replace(Regex("\\s+"), " ").take(700) }
            if (parts.isNotBlank()) out.append(parts).append("\n(Tafsir: Kemenag RI via equran.id)\n")
        } catch (_: Exception) {}
        return "QS $name ($surah):$from" + (if (to > from) "-$to" else "") + " — terjemahan Kementerian Agama RI\n" + out.toString().trim()
    }

    /** Cari ayat Al-Qur'an berdasarkan kata dalam terjemahan Kemenag. */
    fun quranSearch(keyword: String): String {
        val j = JSONObject(get("https://api.alquran.cloud/v1/search/${enc(keyword)}/all/id.indonesian"))
        val m = j.optJSONObject("data")?.optJSONArray("matches") ?: return "Tidak ada ayat yang cocok untuk \"$keyword\"."
        val list = (0 until minOf(m.length(), 6)).joinToString("\n") {
            val o = m.getJSONObject(it)
            val s = o.optJSONObject("surah")
            "QS ${s?.optString("englishName")} (${s?.optInt("number")}):${o.optInt("numberInSurah")} — ${o.optString("text").take(240)}"
        }
        return "Ayat yang memuat \"$keyword\" (terjemahan Kemenag, ${m.length()} hasil):\n$list"
    }

    // ================================================================ HADITS
    private val HADITH_BOOKS = linkedMapOf(
        "bukhari" to "Shahih Bukhari", "muslim" to "Shahih Muslim", "abu-daud" to "Sunan Abu Daud",
        "tirmidzi" to "Sunan Tirmidzi", "nasai" to "Sunan An-Nasa'i", "ibnu-majah" to "Sunan Ibnu Majah",
        "ahmad" to "Musnad Ahmad", "malik" to "Muwaththa' Malik", "darimi" to "Sunan Ad-Darimi",
    )

    fun hadith(kitab: String, nomor: Int): String {
        val k = norm(kitab).let { n -> HADITH_BOOKS.keys.firstOrNull { norm(it) == n || n.contains(norm(it)) || norm(HADITH_BOOKS[it]!!).contains(n) } }
            ?: return "GAGAL: kitab hadits tidak dikenal. Pilihan: ${HADITH_BOOKS.values.joinToString(", ")}."
        val j = JSONObject(get("https://api.hadith.gading.dev/books/$k/$nomor"))
        val c = j.optJSONObject("data")?.optJSONObject("contents") ?: return "GAGAL: hadits ${HADITH_BOOKS[k]} no. $nomor tidak ditemukan."
        return "HR. ${HADITH_BOOKS[k]} no. ${c.optInt("number", nomor)} (terjemahan Indonesia):\n" +
            c.optString("id").trim().take(2500) + "\n[Arab: " + c.optString("arab").trim().take(600) + "]"
    }

    // ================================================================ KAMUS & RUJUKAN
    /** Halaman SABDA → teks definisi (baris panjang saja; menu/navigasi dibuang). */
    private fun sabdaText(url: String, max: Int = 2600): String {
        val html = get(url)
            .replace(Regex("(?is)<(script|style|noscript|svg|select|nav|header|footer)[^>]*>.*?</\\1>"), " ")
            .replace(Regex("(?i)<br\\s*/?>|</(p|div|li|h\\d|tr|td|dd|dt|section|article)>"), "\n")
        val text = Html.fromHtml(html, Html.FROM_HTML_MODE_LEGACY).toString()
        val junk = listOf("TIP #", "dipersembahkan", "created in", "Pencarian", "Tampilkan Alkitab", "Antarmuka", "Preferensi")
        return text.lines().map { it.replace(' ', ' ').trim() }
            .filter { l -> l.length >= 45 && junk.none { l.contains(it, true) } }
            .distinct().joinToString("\n").take(max)
    }

    /**
     * Kamus Alkitab (SABDA): Studi Kamus (ensiklopedia & kamus Alkitab: Ensiklopedi Alkitab Masa Kini, Easton, Hitchcock,
     * Nave's, Smith's, ISBE, leksikon Strong Ibrani/Yunani) + Studi Kata (KBBI dll.).
     */
    fun bibleDictionary(word: String): String {
        val w = word.trim()
        val dict = try { sabdaText("https://alkitab.sabda.org/dictionary.php?word=${enc(w.uppercase())}") } catch (_: Exception) { "" }
        val lex = try { sabdaText("https://alkitab.sabda.org/lexicon.php?word=${enc(w.lowercase())}", 900) } catch (_: Exception) { "" }
        if (dict.isBlank() && lex.isBlank())
            return "Kata \"$w\" tidak ditemukan di kamus Alkitab SABDA. Coba ejaan lain (mis. Yahwe/YHWH) atau pakai rujukan_agama."
        return buildString {
            if (dict.isNotBlank()) append("KAMUS/ENSIKLOPEDIA ALKITAB (SABDA – Studi Kamus) untuk \"$w\":\n").append(dict).append("\n\n")
            if (lex.isNotBlank()) append("ARTI KATA (SABDA – Studi Kata, termasuk KBBI):\n").append(lex)
        }.trim()
    }

    /** Catatan kaki & penjelasan kata satu ayat dari terjemahan resmi Indonesia di QuranEnc (Kemenag & Kompleks Raja Fahd). */
    fun quranNotes(surah: Int, ayah: Int): String {
        val list = JSONObject(get("https://quranenc.com/api/v1/translations/list/indonesian"))
        val keys = (list.optJSONArray("translations") ?: JSONArray()).let { a -> (0 until a.length()).map { a.getJSONObject(it) } }
            .map { it.optString("key") to it.optString("title") }.filter { it.first.isNotBlank() }.take(3)
        val out = StringBuilder()
        for ((key, title) in keys) {
            val r = try { JSONObject(get("https://quranenc.com/api/v1/translation/aya/$key/$surah/$ayah")).optJSONObject("result") } catch (_: Exception) { null } ?: continue
            out.append("[$title]\n").append(r.optString("translation").trim())
            r.optString("footnotes").trim().takeIf { it.isNotBlank() }?.let { out.append("\nCatatan kaki: ").append(it.take(1200)) }
            out.append("\n\n")
        }
        return if (out.isBlank()) "GAGAL: penjelasan QS $surah:$ayah belum bisa diambil."
        else "Penjelasan kata/istilah QS $surah:$ayah dari terjemahan resmi (QuranEnc):\n" + out.toString().trim()
    }

    /** Sumber resmi/terpercaya per agama untuk rujukan teologi & arti istilah. */
    val TRUSTED = mapOf(
        "imb" to listOf("myimb.id"),
        "kristen" to listOf("sabda.org", "alkitab.sabda.org", "ylsa.org", "alkitab.or.id", "gotquestions.org", "reformed.sabda.org", "pgi.or.id"),
        "katolik" to listOf("katolisitas.org", "imankatolik.or.id", "kawali.org", "vatican.va", "dokpenkwi.org"),
        "islam" to listOf("quran.kemenag.go.id", "kemenag.go.id", "mui.or.id", "nu.or.id", "muhammadiyah.or.id", "tafsiralquran.id", "rumaysho.com", "muslim.or.id", "almanhaj.or.id"),
        "hindu" to listOf("phdi.or.id", "kemenag.go.id"),
        "buddha" to listOf("walubi.or.id", "dhammacitta.org", "kemenag.go.id"),
        "konghucu" to listOf("matakin.or.id", "kemenag.go.id"),
        "umum" to listOf("kbbi.kemdikbud.go.id", "id.wikipedia.org", "britannica.com"),
    )

    fun trustedSites(religion: String, imbFirst: Boolean): List<String> {
        val r = religion.lowercase()
        val key = TRUSTED.keys.firstOrNull { r.contains(it) } ?: "umum"
        return (if (imbFirst && key in listOf("kristen", "katolik")) TRUSTED["imb"]!! else emptyList()) +
            TRUSTED[key]!! + TRUSTED["umum"]!!
    }
}
