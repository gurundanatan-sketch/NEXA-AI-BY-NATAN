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

    /** Aplikasi Alkitab yang terpasang: (label, package). */
    private fun bibleApps(): List<Pair<String, String>> {
        val main = Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
        return pm.queryIntentActivities(main, 0).map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
            .filter { (l, p) ->
                val s = (l + " " + p).lowercase()
                listOf("alkitab", "bible", "imb", "youversion", "sabda").any { it in s } && p != context.packageName
            }.distinctBy { it.second }
    }

    /**
     * Buka [kitab] [pasal]:[ayat] langsung di aplikasi Alkitab. [aplikasi] opsional (nama aplikasi yang diminta).
     * Mengembalikan "OK: …" bila terbuka tepat di ayatnya, atau langkah lanjutan untuk agen bila perlu lewat layar.
     */
    fun openVerse(kitab: String, pasal: Int, ayat: String, aplikasi: String): String {
        val (idx, name) = Scripture.bookIndex(kitab) ?: return "GAGAL: kitab \"$kitab\" tidak dikenal."
        val v1 = ayat.substringBefore('-').trim().toIntOrNull() ?: 0
        val v2 = ayat.substringAfter('-', "").trim().toIntOrNull() ?: v1
        val ref = "$name $pasal" + (if (v1 > 0) ":$v1" + (if (v2 > v1) "-$v2" else "") else "")
        val apps = bibleApps()
        if (apps.isEmpty()) return "GAGAL: tidak ada aplikasi Alkitab terpasang. Tawarkan membacakan $ref dengan alat alkitab."
        val want = aplikasi.trim().lowercase()
        val ordered = if (want.isBlank()) apps.sortedBy { (_, p) -> if (p.startsWith("yuku.alkitab")) 0 else if ("sirma" in p) 1 else 2 }
            else apps.sortedBy { (l, p) -> if (want in l.lowercase() || want in p.lowercase()) 0 else 1 }
        val (label, pkg) = ordered.first()

        // Alkitab / Quick Bible (yuku): ari = kitab<<16 | pasal<<8 | ayat
        if (pkg.startsWith("yuku.alkitab")) {
            val ari = (idx shl 16) or (pasal shl 8) or v1.coerceAtLeast(1)
            val i = Intent("yuku.alkitab.action.VIEW").setPackage(pkg).putExtra("ari", ari)
                .putExtra("selectVerse", v1 > 0).putExtra("selectVerseCount", (v2 - v1 + 1).coerceAtLeast(1))
            if (start(i)) return "OK: $label terbuka tepat di $ref."
        }
        // YouVersion
        if ("sirma.mobile.bible" in pkg) {
            val r = USFM[idx] + ".$pasal" + (if (v1 > 0) ".$v1" + (if (v2 > v1) "-$v2" else "") else "")
            if (start(Intent(Intent.ACTION_VIEW, Uri.parse("youversion://bible?reference=$r")).setPackage(pkg)))
                return "OK: $label terbuka tepat di $ref."
        }
        // Aplikasi lain: buka, lalu agen mencari lewat layar
        val launch = pm.getLaunchIntentForPackage(pkg) ?: return "GAGAL: $label tidak bisa dibuka."
        if (!start(launch)) return "GAGAL: $label tidak bisa dibuka."
        return "LANJUT: $label sudah dibuka. Sekarang read_screen, cari kolom/ikon pencarian atau pilih kitab $name → pasal $pasal" +
            (if (v1 > 0) " → ayat $v1" else "") + ", lalu read_screen lagi untuk MEMASTIKAN $ref yang tampil sebelum bilang selesai."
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
            "${MediaStore.MediaColumns.RELATIVE_PATH} LIKE ?" to arrayOf("$f/%")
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
        if (!svc.scrollFindClick(title.substringBeforeLast('.').lowercase().take(40))) return null
        return "ok"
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
