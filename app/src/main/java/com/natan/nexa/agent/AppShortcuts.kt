package com.natan.nexa.agent

import android.Manifest
import android.content.ContentUris
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.provider.MediaStore
import com.natan.nexa.accessibility.NexaAccessibilityService
import kotlinx.coroutines.delay

/**
 * Jalan pintas ke dalam aplikasi — langsung membuka tepat yang diminta, tanpa menebak-nebak di layar.
 *  - Ayat di aplikasi Alkitab (Alkitab/Quick Bible "yuku", YouVersion; aplikasi lain lewat layar)
 *  - Musik acak dari folder Download di aplikasi Files, lalu tombol Acak dinyalakan
 */
class AppShortcuts(private val context: Context) {

    private val pm: PackageManager get() = context.packageManager
    private fun installed(pkg: String) = try { pm.getPackageInfo(pkg, 0); true } catch (_: Exception) { false }
    private fun start(i: Intent): Boolean = try {
        context.startActivity(i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)); true
    } catch (_: Exception) { false }

    // ------------------------------------------------------------------ ALKITAB
    private val USFM = listOf("GEN", "EXO", "LEV", "NUM", "DEU", "JOS", "JDG", "RUT", "1SA", "2SA", "1KI", "2KI", "1CH", "2CH",
        "EZR", "NEH", "EST", "JOB", "PSA", "PRO", "ECC", "SNG", "ISA", "JER", "LAM", "EZK", "DAN", "HOS", "JOL", "AMO", "OBA",
        "JON", "MIC", "NAM", "HAB", "ZEP", "HAG", "ZEC", "MAL", "MAT", "MRK", "LUK", "JHN", "ACT", "ROM", "1CO", "2CO", "GAL",
        "EPH", "PHP", "COL", "1TH", "2TH", "1TI", "2TI", "TIT", "PHM", "HEB", "JAS", "1PE", "2PE", "1JN", "2JN", "3JN", "JUD", "REV")

    private fun launcherApps(): List<Pair<String, String>> {
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(main, 0).map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
            .filter { it.second != context.packageName }.distinctBy { it.second }.sortedBy { it.first.lowercase() }
    }

    /**
     * Aplikasi kitab yang dipakai:
     *  1. pilihan pengguna sendiri di Pengaturan ([prefKey], bila masih terpasang)
     *  2. KHUSUS pemilik aplikasi (Baginda Natan): aplikasi berlabel persis [ownerLabels] (Alkitab / Qur'an Kemenag / Ensi Hadits)
     *  3. pengguna lain: aplikasi terpasang yang namanya cocok dengan [keywords]
     */
    private fun findApp(prefKey: String, ownerLabels: List<String>, keywords: List<String>): Pair<String, String>? {
        val apps = launcherApps()
        val prefs = com.natan.nexa.Prefs(context)
        prefs.str(prefKey).takeIf { it.isNotBlank() && it != "auto" }?.let { pkg -> apps.firstOrNull { it.second == pkg }?.let { return it } }
        if (com.natan.nexa.Premium.isOwner(prefs))
            apps.firstOrNull { (l, _) -> ownerLabels.any { it.equals(l.trim(), true) } }?.let { return it }
        return apps.firstOrNull { (l, p) -> keywords.any { k -> k in l.lowercase() || k in p.lowercase() } }
    }

    /** Daftar aplikasi kitab yang terpasang (untuk pilihan di Pengaturan). */
    fun candidates(keywords: List<String>): List<Pair<String, String>> =
        launcherApps().filter { (l, p) -> keywords.any { k -> k in l.lowercase() || k in p.lowercase() } }

    companion object {
        @Volatile private var last: Last? = null
        val BIBLE_KEYS = listOf("alkitab", "bible", "youversion", "sabda", "imb")
        val QURAN_KEYS = listOf("quran", "qur'an", "qur’an", "kemenag", "mushaf")
        val HADITH_KEYS = listOf("hadits", "hadith", "hadis")
    }

    private fun launch(pkg: String): Boolean {
        val i = pm.getLaunchIntentForPackage(pkg) ?: return false
        return start(i)
    }

    /**
     * Cari teks ayat/hadits di LAYAR: baris yang diawali nomornya ("16 Karena…" / "16Karena…"), atau nomor
     * yang berdiri sendiri lalu teks sesudahnya. Hanya dianggap benar bila [mustHave] juga tampil di layar.
     */
    private suspend fun readFromScreen(number: Int, mustHave: List<String>, waitMs: Long = 6000): String? {
        val svc = NexaAccessibilityService.instance ?: return null
        val end = System.currentTimeMillis() + waitMs
        while (System.currentTimeMillis() < end) {
            val texts = svc.screenTexts()
            val all = texts.joinToString(" \n ").lowercase()
            if (mustHave.all { it.lowercase() in all }) {
                val re = Regex("^\\s*$number(?![0-9:])[\\s.:)]*(.{8,})", RegexOption.DOT_MATCHES_ALL)
                for ((k, t) in texts.withIndex()) {
                    re.find(t)?.let { return it.groupValues[1].trim() }
                    if (t.trim() == "$number" && k + 1 < texts.size && texts[k + 1].length > 8) return texts[k + 1].trim()
                }
            }
            delay(500)
        }
        return null
    }

    /** Bacaan terakhir yang dibuka di aplikasi (untuk lanjut ke ayat lain tanpa mengulang dari awal). */
    private data class Last(val kind: String, val pkg: String, val group: String)

    private fun stillOpen(kind: String, pkg: String): Boolean =
        last?.let { it.kind == kind && it.pkg == pkg } == true && NexaAccessibilityService.frontPackage == pkg

    /** Judul pasal yang BENAR tampil di layar, mis. "Yohanes 10" / "Yoh 10" (bukan sekadar angka 10 di mana saja). */
    private fun chapterVisible(name: String, pasal: Int): Boolean {
        val svc = NexaAccessibilityService.instance ?: return false
        val num = Regex("^(\\d)\\s*(.+)$").find(name)
        val stem = if (num != null) num.groupValues[1] + "\\s*" + Regex.escape(num.groupValues[2].take(3)) else Regex.escape(name.take(3))
        val re = Regex("(?i)(^|[^\\p{L}0-9])$stem\\p{L}*\\.?\\s*$pasal(?![0-9])")
        return svc.screenTexts().any { re.containsMatchIn(it) }
    }

    private suspend fun waitChapter(name: String, pasal: Int, ms: Long): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (chapterVisible(name, pasal)) return true; delay(400) }
        return false
    }

    private suspend fun scrollAndRead(n: Int): String? {
        val svc = NexaAccessibilityService.instance ?: return null
        if (!svc.scrollToNumber(n)) return null
        delay(300)
        return readFromScreen(n, emptyList(), 2000)
    }

    private fun screenNow(): String = NexaAccessibilityService.instance?.screenTexts()?.take(40)?.joinToString(" | ").orEmpty()

    /**
     * Buka [kitab] [pasal]:[ayat] di aplikasi "Alkitab", PASTIKAN ayatnya tampil di layar, lalu kembalikan teks ayat
     * PERSIS dari layar untuk dibacakan.
     */
    suspend fun openVerse(kitab: String, pasal: Int, ayat: String, aplikasi: String): String {
        val (idx, name) = Scripture.bookIndex(kitab) ?: return "GAGAL: kitab \"$kitab\" tidak dikenal."
        val v1 = ayat.substringBefore('-').trim().toIntOrNull() ?: 0
        val v2 = ayat.substringAfter('-', "").trim().toIntOrNull() ?: v1
        val ref = "$name $pasal" + (if (v1 > 0) ":$v1" + (if (v2 > v1) "-$v2" else "") else "")
        val want = aplikasi.trim()
        val (label, pkg) = (if (want.isNotBlank()) launcherApps().firstOrNull { want.lowercase() in it.first.lowercase() } else null)
            ?: findApp("app_alkitab", listOf("Alkitab"), BIBLE_KEYS)
            ?: return "GAGAL: aplikasi Alkitab tidak ditemukan di HP. Tawarkan membacakan ayatnya dengan alat alkitab."

        val group = "$idx:$pasal"
        if (v1 > 0 && stillOpen("alkitab", pkg)) {
            if (last?.group == group && chapterVisible(name, pasal)) {
                // Masih di kitab & pasal yang sama (judul pasal terlihat) → cukup gulir ke ayatnya
                scrollAndRead(v1)?.let { text ->
                    return "OK: $label — digulir ke $ref (pasal yang sama). TEKS DI LAYAR (bacakan PERSIS ini): \"$text\""
                }
            }
        }
        var opened = false
        if (pkg.startsWith("yuku.alkitab")) {      // Alkitab (yuku): langsung ke ayatnya. ari = kitab<<16 | pasal<<8 | ayat
            val ari = (idx shl 16) or (pasal shl 8) or v1.coerceAtLeast(1)
            opened = start(Intent("yuku.alkitab.action.VIEW").setPackage(pkg).putExtra("ari", ari)
                .putExtra("selectVerse", v1 > 0).putExtra("selectVerseCount", (v2 - v1 + 1).coerceAtLeast(1)))
        }
        if (!opened && "sirma.mobile.bible" in pkg) {
            val r = USFM[idx] + ".$pasal" + (if (v1 > 0) ".$v1" + (if (v2 > v1) "-$v2" else "") else "")
            opened = start(Intent(Intent.ACTION_VIEW, Uri.parse("youversion://bible?reference=$r")).setPackage(pkg))
        }
        if (!opened && !launch(pkg)) return "GAGAL: $label tidak bisa dibuka."
        last = Last("alkitab", pkg, group)
        com.natan.nexa.agent.AgentRunner.log("📖 $label ($pkg): ${if (opened) "langsung ke $ref lewat tautan aplikasi" else "dibuka biasa — pasal dicari di layar"}")
        // Pastikan pasal yang BENAR tampil (bukan pasal lama yang kebetulan masih terbuka)
        if (v1 > 0 && waitChapter(name, pasal, if (opened) 4000 else 2500)) {
            (readFromScreen(v1, emptyList(), 1500) ?: scrollAndRead(v1))?.let { text ->
                return "OK: $label menampilkan $ref di layar (versi yang sedang dipakai aplikasi — JANGAN diganti). TEKS DI LAYAR (bacakan PERSIS ini, jangan dari ingatan, jangan pakai alat alkitab): \"$text\""
            }
        }
        return "LANJUT: $label terbuka tapi $ref BELUM tampil (layar masih menunjukkan pasal/ayat lain). JANGAN mengganti versi/terjemahan " +
            "Alkitab di aplikasi (biarkan versi yang sedang tampil, mis. IMB). JANGAN membacakan apa pun " +
            "dulu dan JANGAN membaca dari ingatan. Langkah: read_screen → ketuk judul kitab/pasal di bagian atas (atau tombol " +
            "cari/\"ke ayat\") → pilih kitab $name → pasal $pasal → ayat $v1 → read_screen lagi sampai judul \"$name $pasal\" " +
            "dan ayat $v1 terlihat → baru bacakan teks ayat PERSIS dari layar. Layar sekarang: ${screenNow()}"
    }

    /** Buka aplikasi Al-Qur'an Kemenag → menu "Quran per ayat"; agen mencari surah & ayat lalu membaca dari layar. */
    suspend fun openQuran(surah: String, ayat: Int): String {
        val (label, pkg) = findApp("app_quran", listOf("Qur'an Kemenag", "Quran Kemenag", "Al-Qur'an Kemenag"), QURAN_KEYS)
            ?: return "GAGAL: aplikasi Al-Qur'an tidak ditemukan di HP. Tawarkan membacakan ayatnya dengan alat quran."
        val sKey = surah.trim().lowercase()
        if (stillOpen("quran", pkg)) {
            if (last?.group == sKey) {
                // Masih di surah yang sama → cukup gulir ke ayatnya
                scrollAndRead(ayat)?.let { text ->
                    return "OK: $label — digulir ke QS $surah ayat $ayat (surah yang sama). TEKS DI LAYAR (bacakan PERSIS ini): \"$text\""
                }
            } else {
                last = Last("quran", pkg, sKey)
                return "LANJUT: $label sudah terbuka (JANGAN buka ulang dari awal / jangan ke menu utama). Langsung pindah ke " +
                    "surah $surah (lewat nama surah di atas, daftar surah, atau kolom cari) → gulir ke ayat $ayat → read_screen untuk " +
                    "memastikan tampil → bacakan PERSIS dari layar. Layar sekarang: ${screenNow()}"
            }
        }
        if (!launch(pkg)) return "GAGAL: $label tidak bisa dibuka."
        last = Last("quran", pkg, sKey)
        delay(1800)
        val svc = NexaAccessibilityService.instance
        val menu = svc?.clickLabel(listOf("quran per ayat", "qur'an per ayat", "quran perayat", "per ayat"), exact = false, timeoutMs = 3000) == true
        delay(1000)
        if (menu) readFromScreen(ayat, listOf(surah.take(5)), 1500)?.let { text ->
            return "OK: $label menampilkan QS $surah ayat $ayat. TEKS DI LAYAR (bacakan PERSIS ini): \"$text\""
        }
        return "LANJUT: $label dibuka" + (if (menu) " dan menu Quran Per Ayat sudah diketuk" else " (menu \"Quran Per Ayat\" belum ketemu — cari & ketuk dulu)") +
            ". Langkah: read_screen → pilih surah $surah (pakai kolom cari bila ada) → pilih ayat $ayat → read_screen lagi untuk " +
            "MEMASTIKAN QS $surah:$ayat tampil → bacakan teks Arab/terjemahan PERSIS dari layar. Layar sekarang: ${screenNow()}"
    }

    /** Buka aplikasi Ensiklopedia Hadits; agen mencari kitab & nomor hadits lalu membaca dari layar. */
    suspend fun openHadith(kitab: String, nomor: Int): String {
        val (label, pkg) = findApp("app_hadits", listOf("Ensi Hadits", "Ensiklopedia Hadits", "Ensiklopedi Hadits"), HADITH_KEYS)
            ?: return "GAGAL: aplikasi hadits tidak ditemukan di HP. Tawarkan membacakan haditsnya dengan alat hadits."
        if (stillOpen("hadits", pkg)) {
            last = Last("hadits", pkg, kitab.lowercase())
            return "LANJUT: $label sudah terbuka (JANGAN buka ulang dari awal). Dari layar sekarang langsung cari kitab $kitab " +
                "nomor $nomor (kolom cari / daftar) → read_screen untuk memastikan tampil → bacakan PERSIS dari layar, sebut " +
                "\"HR. $kitab no. $nomor\". Layar sekarang: ${screenNow()}"
        }
        if (!launch(pkg)) return "GAGAL: $label tidak bisa dibuka."
        last = Last("hadits", pkg, kitab.lowercase())
        delay(1800)
        return "LANJUT: $label dibuka. Langkah: read_screen → pilih kitab $kitab (atau kolom cari) → nomor hadits $nomor → " +
            "read_screen lagi untuk MEMASTIKAN hadits itu tampil → bacakan PERSIS dari layar, sebut \"HR. $kitab no. $nomor\". " +
            "Layar sekarang: ${screenNow()}"
    }

    // ------------------------------------------------------------------ MUSIK ACAK
    private val FILES_APPS = listOf("com.google.android.apps.nbu.files", "com.android.documentsui", "com.mi.android.globalFileexplorer",
        "com.coloros.filemanager", "com.sec.android.app.myfiles", "com.oplus.filemanager", "com.transsion.filemanagerx")

    fun hasAudioPermission(): Boolean {
        val p = if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
        return context.checkSelfPermission(p) == PackageManager.PERMISSION_GRANTED
    }

    /** Lagu di folder Download: (judul, uri). */
    private fun downloadSongs(folder: String): List<Pair<String, Uri>> {
        val out = mutableListOf<Pair<String, Uri>>()
        val col = MediaStore.Audio.Media.EXTERNAL_CONTENT_URI
        val f = folder.trim('/').ifBlank { "Download" }
        val (sel, args) = if (Build.VERSION.SDK_INT >= 29)
            "${MediaStore.MediaColumns.RELATIVE_PATH} = ?" to arrayOf("$f/")
        else @Suppress("DEPRECATION") "${MediaStore.MediaColumns.DATA} LIKE ?" to arrayOf("%/$f/%")
        context.contentResolver.query(col, arrayOf(MediaStore.MediaColumns._ID, MediaStore.MediaColumns.DISPLAY_NAME), sel, args, null)?.use { c ->
            while (c.moveToNext()) out += c.getString(1) to ContentUris.withAppendedId(col, c.getLong(0))
        }
        return out
    }

    /**
     * Langkah di aplikasi Files (by Google): buka → Telusuri → Audio → tab [folder] → lagu [title].
     * Mengembalikan null bila salah satu langkah gagal (dipakai cara cadangan).
     */
    private suspend fun viaFilesUi(svc: NexaAccessibilityService, pkg: String, folder: String, title: String): String? {
        val launch = pm.getLaunchIntentForPackage(pkg) ?: return null
        launch.addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP)
        if (!start(launch)) return null
        delay(1500)
        val f = folder.lowercase()
        // Masih di layar lain (mis. pemutar / folder)? Mundur sampai halaman utama ("Kategori") terlihat
        repeat(5) {
            if (svc.hasLabel("kategori", true) || svc.hasLabel("categories", true)) return@repeat
            svc.performGlobalAction(android.accessibilityservice.AccessibilityService.GLOBAL_ACTION_BACK); delay(700)
        }
        if (!(svc.hasLabel("kategori", true) || svc.hasLabel("categories", true))) return null
        // Halaman utama → Kategori "Audio" (BUKAN kategori "Download")
        if (!svc.clickLabel(listOf("audio"), exact = true, timeoutMs = 3000)) return null
        delay(1300)
        // Pastikan sudah di halaman Audio (kategori di halaman utama sudah tidak terlihat)
        if (svc.hasLabel("kategori", true)) return null
        if (!svc.clickLabel(listOf(f), exact = true, timeoutMs = 3000)) return null       // tab "download"
        delay(1000)
        // Tunggu daftar lagu muncul, cari lagu acaknya; kalau tidak ketemu, ketuk lagu mana saja di daftar (Acak tetap dinyalakan)
        val audio = Regex("\\.(mp3|m4a|aac|ogg|opus|wav|flac|amr)\\b")
        repeat(8) { if (svc.screenTexts().any { audio.containsMatchIn(it.lowercase()) }) return@repeat; delay(400) }
        if (svc.scrollFindClick(title.substringBeforeLast('.').lowercase().take(40), 25)) return "ok"
        return svc.clickMatching(audio)?.let { "ok" }
    }

    /** Putar lagu acak dari folder Download di aplikasi Files, lalu nyalakan tombol Acak. */
    suspend fun playRandom(folder: String): String {
        if (!hasAudioPermission()) return "IZIN: butuh izin membaca file audio. Minta pengguna mengizinkan (dialog izin sudah dibuka)."
        val songs = downloadSongs(folder)
        if (songs.isEmpty()) return "GAGAL: tidak ada lagu di folder ${folder.ifBlank { "Download" }}."
        val (title, uri) = songs.random()
        val name = title.substringBeforeLast('.').replace('_', ' ')
        val svc = NexaAccessibilityService.instance
        // 1) Lewat menu aplikasi Files sendiri: Audio → tab folder → lagu → tombol Acak (daftar folder ikut diputar)
        val files = "com.google.android.apps.nbu.files"
        if (svc != null && installed(files)) {
            val r = viaFilesUi(svc, files, folder.trim('/').ifBlank { "Download" }, title)
            if (r != null) {
                delay(1500)
                return "OK: memutar \"$name\" dari folder ${folder.ifBlank { "Download" }} di aplikasi Files; ${svc.ensureOn(listOf("acak", "shuffle"))}."
            }
        }
        // 2) Cadangan: buka lagunya langsung
        val i = Intent(Intent.ACTION_VIEW).setDataAndType(uri, "audio/*").addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION)
        val pkg = FILES_APPS.firstOrNull { installed(it) && it != "com.android.documentsui" }
        val opened = (pkg != null && start(Intent(i).setPackage(pkg))) || start(i)
        if (!opened) return "GAGAL: tidak ada pemutar untuk membuka lagu."
        // Tunggu pemutar tampil, lalu pastikan tombol Acak menyala
        svc ?: return "OK: memutar \"$name\" (${songs.size} lagu di folder). Acak belum bisa dinyalakan karena Aksesibilitas Nona mati."
        delay(1800)
        val shuffle = svc.ensureOn(listOf("acak", "shuffle"))
        return "OK: memutar \"$name\" dari ${songs.size} lagu di folder Download; $shuffle."
    }
}
