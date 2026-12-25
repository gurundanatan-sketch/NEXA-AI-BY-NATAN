package com.natan.nexa.agent

import org.json.JSONArray
import org.json.JSONObject

/** Daftar fungsi yang boleh dipanggil Gemini (function declarations). */
object Tools {

    private fun fn(name: String, desc: String, props: JSONObject = JSONObject(), required: List<String> = emptyList()) =
        JSONObject()
            .put("name", name)
            .put("description", desc)
            .apply {
                // Fungsi tanpa parameter: jangan kirim "parameters" kosong.
                if (props.length() > 0) put("parameters", JSONObject()
                    .put("type", "OBJECT")
                    .put("properties", props)
                    .put("required", JSONArray(required)))
            }

    private fun str(desc: String) = JSONObject().put("type", "STRING").put("description", desc)
    private fun int(desc: String) = JSONObject().put("type", "INTEGER").put("description", desc)
    private fun bool(desc: String) = JSONObject().put("type", "BOOLEAN").put("description", desc)
    private fun choice(desc: String, vararg v: String) =
        str(desc).put("enum", JSONArray(v.toList()))

    /** forLive = true: tanpa ask_user/finish, karena di mode Live model langsung berbicara. */
    fun declarations(forLive: Boolean = false): JSONArray = JSONArray()
        .put(fn("open_app", "Buka aplikasi terpasang berdasarkan nama atau package.",
            JSONObject().put("name", str("Nama aplikasi, mis. YouTube")), listOf("name")))
        .put(fn("buka_ayat_di_aplikasi", "Buka aplikasi Alkitab (ikon salib & buku bernama \"Alkitab\"), tampilkan ayat yang diminta, lalu kembalikan teks ayat dari LAYAR untuk dibacakan. Pakai untuk 'buka/cari ayat … di aplikasi Alkitab'.",
            JSONObject().put("kitab", str("Nama kitab, mis. Yohanes")).put("pasal", int("Pasal"))
                .put("ayat", str("Ayat, mis. 16 atau 16-18; kosong = seluruh pasal"))
                .put("aplikasi", str("Nama aplikasi Alkitab bila disebut pengguna, mis. Alkitab SABDA / YouVersion")),
            listOf("kitab", "pasal")))
        .put(fn("buka_quran_di_aplikasi", "Buka ayat Al-Qur'an di aplikasi Qur'an Kemenag (menu Quran Per Ayat), tampilkan, lalu bacakan dari layar.",
            JSONObject().put("surah", str("Nama atau nomor surah, mis. Al-Baqarah")).put("ayat", int("Nomor ayat")), listOf("surah", "ayat")))
        .put(fn("buka_hadits_di_aplikasi", "Buka hadits di aplikasi Ensiklopedia Hadits (Ensi Hadits), tampilkan, lalu bacakan dari layar.",
            JSONObject().put("kitab", str("Kitab/perawi, mis. Bukhari")).put("nomor", int("Nomor hadits")), listOf("kitab", "nomor")))
        .put(fn("putar_musik_acak", "Putar musik/lagu: buka lagu ACAK dari folder Download (bagian Audio) di aplikasi Files lalu nyalakan tombol Acak. Pakai untuk 'putar musik', 'putar lagu', 'setel lagu'.",
            JSONObject().put("folder", str("Folder, bawaan Download")), listOf()))
        .put(fn("click", "Klik elemen layar bernomor.",
            JSONObject().put("index", int("Nomor elemen [n]")), listOf("index")))
        .put(fn("type_text", "Ketik teks ke kolom input bernomor.",
            JSONObject()
                .put("index", int("Nomor elemen edit"))
                .put("text", str("Teks yang diketik"))
                .put("press_enter", bool("Tekan enter/cari setelah mengetik")),
            listOf("index", "text")))
        .put(fn("scroll", "Gulir layar.",
            JSONObject().put("direction", choice("Arah", "down", "up", "left", "right")), listOf("direction")))
        .put(fn("press_key", "Tekan tombol sistem.",
            JSONObject().put("key", choice("Tombol", "back", "home", "recents", "notifications", "quick_settings")),
            listOf("key")))
        .put(fn("open_url", "Buka alamat web atau deep link.",
            JSONObject().put("url", str("URL")), listOf("url")))
        .put(fn("dial", "Buka dialer telepon dengan nomor terisi.",
            JSONObject().put("number", str("Nomor telepon")), listOf("number")))
        .put(fn("send_whatsapp", "Buka chat WhatsApp dengan pesan terisi. Setelah itu klik tombol kirim.",
            JSONObject()
                .put("phone", str("Nomor format internasional, mis. 6281234567890"))
                .put("message", str("Isi pesan")),
            listOf("phone", "message")))
        .put(fn("flashlight", "Nyalakan atau matikan senter.",
            JSONObject().put("on", bool("true = nyala")), listOf("on")))
        .put(fn("set_volume", "Atur volume media.",
            JSONObject().put("percent", int("0 sampai 100")), listOf("percent")))
        .put(fn("open_settings", "Buka panel pengaturan (Wi-Fi tidak bisa diubah langsung; buka panelnya lalu klik toggle).",
            JSONObject().put("panel", choice("Panel", "wifi", "internet", "volume", "bluetooth", "display", "accessibility", "main")),
            listOf("panel")))
        .put(fn("wait", "Tunggu layar selesai memuat.",
            JSONObject().put("seconds", int("1 sampai 10"))))
        .put(fn("read_screen", "Baca isi layar saat ini (juga untuk menjawab pertanyaan tentang layar)."))
        // --- notifikasi & chat ---
        .put(fn("read_notifications", "Baca notifikasi/chat terbaru (WhatsApp, Telegram, SMS, dll.).",
            JSONObject()
                .put("app", str("Filter nama aplikasi, mis. WhatsApp. Kosongkan untuk semua."))
                .put("limit", int("Jumlah maksimal, default 10"))))
        .put(fn("reply_notification", "Balas langsung chat dari notifikasi (Direct Reply). WAJIB konfirmasi isi pesan ke pengguna dulu.",
            JSONObject()
                .put("index", int("Nomor [n] dari read_notifications"))
                .put("message", str("Isi balasan"))
                .put("app", str("Filter aplikasi yang sama dengan saat membaca")),
            listOf("index", "message")))
        // --- telepon ---
        .put(fn("answer_call", "Angkat telepon yang sedang berdering."))
        .put(fn("reject_call", "Tolak/akhiri telepon."))
        // --- info & media ---
        .put(fn("google_search", "Cari informasi terkini/valid di Google.",
            JSONObject().put("query", str("Kata kunci pencarian")), listOf("query")))
        // --- kitab suci (ayat diambil dari sumber asli, JANGAN dikutip dari ingatan) ---
        .put(fn("alkitab", "Ambil teks ayat Alkitab dari sumber resmi. Wajib dipakai sebelum mengutip/membacakan ayat Alkitab.",
            JSONObject().put("kitab", str("Nama kitab bahasa Indonesia, mis. Yohanes, Mazmur, 1 Korintus"))
                .put("pasal", int("Nomor pasal"))
                .put("ayat", str("Ayat, mis. 16 atau 1-5; kosong = seluruh pasal"))
                .put("versi", choice("Terjemahan; kosongkan untuk versi pilihan pengguna", "tb", "imb", "ayt", "bis", "tsi", "vmd", "fayh", "tl", "kskk")),
            listOf("kitab", "pasal")))
        .put(fn("quran", "Ambil ayat Al-Qur'an (Arab + terjemahan Kemenag RI, opsional tafsir). Wajib dipakai sebelum mengutip ayat Al-Qur'an.",
            JSONObject().put("surah", int("Nomor surah 1-114, mis. Al-Baqarah = 2"))
                .put("ayat", str("Ayat, mis. 183 atau 1-7"))
                .put("tafsir", bool("Sertakan tafsir ringkas Kemenag")),
            listOf("surah")))
        .put(fn("cari_ayat_quran", "Cari ayat Al-Qur'an berdasarkan kata/tema dalam terjemahan Kemenag (bila nomor ayat belum diketahui).",
            JSONObject().put("kata", str("Kata kunci bahasa Indonesia, mis. puasa, sabar")), listOf("kata")))
        .put(fn("kamus_alkitab", "Arti kata/istilah/nama dalam Alkitab dari kamus & ensiklopedia Alkitab resmi SABDA (termasuk leksikon Strong Ibrani/Yunani & KBBI). Pakai untuk 'apa arti YAHWEH/Elohim/kasih karunia'.",
            JSONObject().put("kata", str("Kata/istilah, mis. YAHWEH, Elohim, Mesias")), listOf("kata")))
        .put(fn("kamus_quran", "Penjelasan kata/istilah dalam satu ayat Al-Qur'an dari catatan kaki terjemahan resmi Indonesia (Kemenag & Kompleks Raja Fahd).",
            JSONObject().put("surah", int("Nomor surah 1-114")).put("ayat", int("Nomor ayat")), listOf("surah", "ayat")))
        .put(fn("rujukan_agama", "Penjelasan teologi, makna, istilah, atau syarah hadits dari SUMBER RESMI/teolog/ulama/buku tepercaya (situs lembaga agama resmi). Untuk Kristen dengan Alkitab IMB, sumber IMB (myimb.id) diutamakan.",
            JSONObject().put("pertanyaan", str("Pertanyaan lengkap"))
                .put("agama", choice("Agama terkait", "kristen", "katolik", "islam", "hindu", "buddha", "konghucu", "umum")),
            listOf("pertanyaan", "agama")))
        .put(fn("pustaka_cari", "Cari isi buku di PUSTAKA PRIBADI pengguna (buku yang ia tambahkan sendiri). HANYA dipakai bila pengguna bertanya tentang pandangan/pendapat/isi tulisan seorang penulis atau buku tertentu, mis. 'menurut Christian Prince apa …', 'apa kata buku X tentang …'. Jangan dipakai untuk pertanyaan agama biasa.",
            JSONObject().put("pertanyaan", str("Topik yang dicari, pakai kata kunci yang mungkin muncul di buku"))
                .put("penulis", str("Nama penulis bila disebut, mis. Christian Prince"))
                .put("judul", str("Sebagian judul buku bila disebut")),
            listOf("pertanyaan")))
        .put(fn("pustaka_daftar", "Daftar buku di pustaka pribadi pengguna (judul, penulis, jumlah halaman)."))
        .put(fn("hadits", "Ambil teks hadits (terjemahan Indonesia) dari 9 kitab imam berdasarkan kitab & nomor. Bila nomor belum tahu, cari dulu dengan google_search.",
            JSONObject().put("kitab", choice("Kitab hadits", "bukhari", "muslim", "abu-daud", "tirmidzi", "nasai", "ibnu-majah", "ahmad", "malik", "darimi"))
                .put("nomor", int("Nomor hadits")),
            listOf("kitab", "nomor")))
        .put(fn("generate_image", "Buat gambar dari deskripsi dan simpan ke Galeri.",
            JSONObject().put("prompt", str("Deskripsi gambar yang detail")), listOf("prompt")))
        // --- jam, catatan, perangkat ---
        .put(fn("set_alarm", "Pasang alarm.",
            JSONObject().put("hour", int("Jam 0-23")).put("minute", int("Menit")).put("label", str("Label")),
            listOf("hour", "minute")))
        .put(fn("set_timer", "Mulai timer.",
            JSONObject().put("seconds", int("Durasi detik")).put("label", str("Label")), listOf("seconds")))
        .put(fn("save_note", "Simpan catatan/pengingat teks.",
            JSONObject().put("text", str("Isi catatan")), listOf("text")))
        .put(fn("read_notes", "Baca catatan yang tersimpan."))
        .put(fn("device_info", "Info baterai, RAM, penyimpanan, dan tipe HP."))
        // --- TikTok Live ---
        .put(fn("tiktok_connect", "Sambungkan NONA ke live TikTok (akun harus sedang live).",
            JSONObject().put("username", str("Username TikTok tanpa @")), listOf("username")))
        .put(fn("tiktok_disconnect", "Putuskan dari live TikTok."))
        .put(fn("sutradara", "Sutradara AI untuk live TikTok: 'cek' = lihat layar sekarang dan laporkan posisi pengguna di kamera (pas/geser/dekat/jauh/cahaya) serta tamu (buka kamera atau tidak, merokok atau tidak); 'nyalakan'/'matikan' = pantau otomatis.",
            JSONObject().put("aksi", choice("Aksi", "cek", "nyalakan", "matikan")), listOf("aksi")))
        .put(fn("tiktok_stats", "Statistik live TikTok saat ini (penonton, follow, like, koin, top gifter)."))
        .put(fn("tiktok_reading", "Nyalakan/jeda pembacaan otomatis event TikTok.",
            JSONObject().put("on", bool("true = baca, false = jeda")), listOf("on")))
        // --- fitur pendukung ---
        .put(fn("copy_to_clipboard", "Salin teks ke papan klip.",
            JSONObject().put("text", str("Teks yang disalin")), listOf("text")))
        .put(fn("read_clipboard", "Baca isi papan klip (mis. untuk diterjemahkan/diringkas)."))
        .put(fn("media_control", "Kendalikan musik/video yang sedang diputar.",
            JSONObject().put("action", choice("Aksi", "play_pause", "next", "previous", "stop")), listOf("action")))
        .put(fn("navigate", "Buka navigasi peta ke suatu tempat.",
            JSONObject().put("place", str("Tujuan, mis. Bandara Sultan Hasanuddin"))
                .put("mode", choice("Kendaraan", "drive", "motor", "walk")), listOf("place")))
        .put(fn("share_text", "Bagikan teks ke aplikasi lain lewat menu bagikan.",
            JSONObject().put("text", str("Teks yang dibagikan")), listOf("text")))
        .put(fn("add_calendar_event", "Tambah jadwal ke Kalender.",
            JSONObject().put("title", str("Judul acara"))
                .put("start", str("Waktu mulai, format yyyy-MM-dd HH:mm"))
                .put("duration_min", int("Durasi menit")), listOf("title", "start")))
        .apply {
            if (forLive) {
                put(fn("perbarui_aplikasi", "Cek versi baru aplikasi Nona dan pasang bila ada. Panggil saat pengguna menyuruh memperbarui/update aplikasi."))
                put(fn("end_conversation", "Matikan Live HANYA bila pengguna jelas menyuruh menutup/mematikan Live (mis. 'matiin live', 'tutup live')."))
                put(fn("quiet_mode", "Nonaktifkan / mode diam: on=true saat pengguna menyuruh diam, nonaktif, matikan dirimu (\"Nona nonaktif\"), " +
                    "istirahat, tidur, atau 'sudah cukup' — mic dilepas, semua kembali normal, dan kamu bisa dipanggil lagi dengan suara; " +
                    "on=false saat pengguna bilang sudah boleh ngobrol lagi.",
                    JSONObject().put("on", bool("true = diam, false = bicara lagi")), listOf("on")))
            }
            if (!forLive) {
                put(fn("ask_user", "Tanya atau minta konfirmasi pengguna. Menghentikan tugas sampai pengguna menjawab.",
                    JSONObject().put("question", str("Pertanyaan singkat")), listOf("question")))
                put(fn("finish", "Tugas selesai. Beri jawaban singkat untuk dibacakan.",
                    JSONObject().put("reply", str("Jawaban berbahasa Indonesia")), listOf("reply")))
            }
        }
}
