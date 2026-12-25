package com.natan.nexa

import android.content.Context
import org.json.JSONObject

/**
 * Semua pengaturan NONA disimpan di HP (SharedPreferences).
 * UI (assets/web) membaca & menulis lewat toJson()/applyJson().
 * Kunci Gemini milik masing-masing pengguna disimpan di HP ini. Kunci TikTok (Euler Stream) & katalog
 * sound effect diambil dari Firebase milik pembuat aplikasi.
 */
class Prefs(context: Context) {
    private val sp = context.applicationContext.getSharedPreferences("nexa", Context.MODE_PRIVATE)

    init {
        if (Route.device.isBlank()) Route.device = try {
            android.provider.Settings.Secure.getString(context.applicationContext.contentResolver,
                android.provider.Settings.Secure.ANDROID_ID).orEmpty().uppercase()
        } catch (e: Exception) { "" }
        syncRoute()
        // v8.6: Alkitab bawaan diganti TB (sekali saja; pengguna tetap bisa memilih IMB lagi)
        // v9.0: aplikasi berganti nama menjadi NONA AI BY NATAN — nama asisten & kata panggilan lama ikut diganti
        if (!sp.getBoolean("mig_nona", false)) {
            val e = sp.edit().putBoolean("mig_nona", true)
            if (sp.getString("assistant_name", "Nexa").isNullOrBlank() || sp.getString("assistant_name", "Nexa") == "Nexa") e.putString("assistant_name", "Nona")
            val ww = sp.getString("wake_words", "").orEmpty()
            if (ww.isBlank() || ww.startsWith("nexa")) e.putString("wake_words", DEFAULTS["wake_words"] as String)
            e.apply()
        }
        // v10.1: Nona hanya aktif saat dipakai — tidur 20 detik setelah obrolan selesai (mic & suara kembali bebas untuk TalkBack/dikte)
        // v10.5: Nona hanya aktif saat dibuka dari aplikasi — pendengar panggilan di latar dimatikan (bisa dinyalakan lagi di Beranda)
        if (!sp.getBoolean("mig_wake_off", false)) sp.edit().putBoolean("wake_enabled", false).putBoolean("mig_wake_off", true).apply()
        // v10.6: panggilan suara dari luar aplikasi dinyalakan lagi (diminta pemilik)
        if (!sp.getBoolean("mig_wake_on", false)) sp.edit().putBoolean("wake_enabled", true).putBoolean("mig_wake_on", true).apply()
        if (!sp.getBoolean("mig_idle20", false)) sp.edit().putInt("live_idle_sec", 20).putBoolean("mig_idle20", true).apply()
        if (!sp.getBoolean("mig_bible_tb", false)) sp.edit().putString("bible_version", "tb").putBoolean("mig_bible_tb", true).apply()
    }

    /** Server pribadi NONA (tools/setup_server.sh) + login + kode Premium. */
    fun syncRoute() {
        Route.server = str("server_url").trimEnd('/')
        Route.token = str("app_token")
        Route.session = raw("session")
        Route.code = raw("premium_code")
    }

    companion object {
        const val LIVE_DEFAULT = "gemini-3.8-live"   // model Live stabil (GA) berlatensi paling rendah
        /** key → nilai default. Tipe default menentukan tipe penyimpanan. */
        /** Kolom kunci API: di layar ditampilkan kosong bila memakai kunci bawaan. */
        val KEY_FIELDS = setOf("gemini_key", "tt_api_key")
        val DEFAULTS: Map<String, Any> = linkedMapOf(
            // --- Asisten ---
            "assistant_name" to "Nona",
            "wake_words" to "halo nona, hallo nona, alo nona, helo nona, nona",
            "wake_enabled" to false,
            "wake_mute_beep" to true,
            "live_idle_sec" to 20,
            "wake_voice_only" to true,           // panggilan hanya dari suara pemilik (bila ada rekaman pribadi)               // tidur otomatis 20 detik setelah obrolan selesai (0 = tidak pernah)
            // --- Gemini ---
            "server_url" to "",
            "app_token" to "",
            // Akun & Premium (diisi otomatis oleh layar Akun)
            "session" to "",
            "premium_code" to "",
            "account" to "",
            "accounts" to "[]",
            // Firebase (login email / Google)
            "fb_uid" to "",
            "fb_token" to "",
            "fb_refresh" to "",
            "fb_exp" to "0",
            "fb_email" to "",
            "fb_owner" to false,
            // Layar izin pertama kali sudah dilewati?
            "onboarded" to false,
            "user_name" to "",
            "auto_greet" to true,
            "assistant_lang" to "Indonesia",
            "voice_spec" to "",
            // Suara Live: "gemini:Kore" (30 suara Google Gemini)
            "live_voice_spec" to "",
            "gemini_key" to "",
            "agent_model" to "gemini-3.8-flash",
            "live_skip" to "",
            "bible_version" to "tb",             // Alkitab bawaan: Terjemahan Baru (IMB tetap bisa dipilih)
            "live_resume" to "",                 // sesi Live terakhir: handle|waktu|model
            "sleep_wake" to false,                    // model Live yang kuotanya habis: "model@waktu" (dilewati 6 jam)
            "live_silence_ms" to 300,             // jeda diam sebelum Nona menjawab (ms)
            "live_model" to LIVE_DEFAULT,           // stabil & paling cepat; cadangan otomatis bila kuota habis
            "live_voice" to "Kore",
            // Suara Gemini otomatis: satu saklar, satu pilihan suara untuk semua (perintah, Live, video).
            "gemini_voice_auto" to true,
            "gemini_voice" to "Kore",
            "gemini_style" to "hangat, ramah, natural",
            "live_barge_in" to true,
            "image_model" to "gemini-3.1-flash-image",
            "enhance_prompt" to true,
            // --- Suara mode perintah ---
            "voice_engine" to "gemini",          // gemini | android | sovits
            "tts_model" to "gemini-3.8-flash-tts",
            "tts_voice" to "Kore",
            // --- GPT-SoVITS (opsional, PC) ---
            "sovits_url" to "",
            "sovits_ref" to "",
            "sovits_prompt" to "",
            "sovits_lang" to "en",
            // --- TikTok Live ---
            "tt_provider" to "euler",            // euler | tiktool | termux
            "tt_api_key" to "",
            "tt_bridge" to "ws://127.0.0.1:8090",
            "tt_username" to "",
            "tt_engine" to "android",            // android | gemini
            "tt_rate" to 1.05f,
            "tt_on_follow" to true,
            "tt_on_like" to true,
            "tt_on_gift" to true,
            "tt_on_share" to true,
            "tt_on_guest" to true,
            // --- Live TikTok: tetap bisa dipanggil & sutradara AI ---
            "tt_keep_mic" to true,
            "tt_mic_mode" to "hp",               // saat TikTok terbuka: hp = Nona pakai mic HP | lepas = Nona tidak mendengar | sama               // jendela kecil aksesibilitas agar mikrofon tetap terdengar saat live
            "tt_overlay_pos" to "kiri_bawah",    // kiri_bawah | kanan_bawah | kiri_atas | kanan_atas
            "tt_guest_quiet" to true,            // ada tamu naik → Nona diam otomatis, bangun hanya saat dipanggil
            "tt_guest_requiet_sec" to 20,        // setelah dipanggil saat ada tamu: diam lagi bila tidak ada obrolan
            "app_alkitab" to "auto",              // aplikasi kitab pilihan pengguna (package) atau auto
            "app_quran" to "auto",
            "app_hadits" to "auto",
            "wake_mode" to "auto",               // auto = pendengar mandiri bila ada model/rekaman, google = cara lama (ada bip)
            "wake_model" to "auto",              // auto | personal | slug model (mis. halo_nona)
            "wake_sens" to 3,                    // kepekaan panggilan 1 (ketat) – 5 (peka)
            "diag_log" to true,                  // catatan diagnosa (mic, pendengar "Nona", alasan Live berhenti)
            "director_on" to false,              // sutradara AI
            "director_framing" to true,          // panduan posisi kamera kamu
            "director_guest_cam" to true,        // beri tahu tamu buka / tidak buka kamera
            "director_cam_remind_min" to 2,      // ingatkan lagi tamu yang tidak buka kamera (menit, 0 = tidak)
            "director_smoke" to true,            // peringatan tamu merokok / vape
            "director_sweep_min" to 5,           // pemeriksaan rutin Gemini saat ada tamu (menit, 0 = hanya saat mencurigakan)
            "director_vibrate" to true,          // getar saat peringatan penting
            "tt_on_join" to false,
            "tt_on_chat" to false,
            "tt_ai_answer" to false,
            "tt_min_coins" to 1,
            "tt_like_min" to 15,
            "tt_cooldown_sec" to 30,
            "tt_queue_max" to 25,
            // Sound effect TikTok (katalog myinstants dari Firebase). Nilai: {"n":"nama","u":"url mp3"}
            "tt_sfx_on" to true,
            "tt_sfx_vol" to 80,
            "tt_sfx_max_sec" to 6,
            "tt_sfx_big_coins" to 100,
            "tt_sfx_follow" to "",
            "tt_sfx_like" to "",
            "tt_sfx_gift" to "",
            "tt_sfx_gift_big" to "",
            "tt_sfx_share" to "",
            "tt_sfx_guest" to "",
            "tt_sfx_join" to "",
            "tt_sfx_chat" to "",
            "tt_tpl_follow" to "Terima kasih {nama} sudah follow! Selamat datang di keluarga kita!\nMakasih banyak {nama} udah follow, jangan lupa nyalain notifikasinya ya!",
            "tt_tpl_like" to "Wah {nama} tap tap layar {like} kali, makasih banyak ya!\nTerima kasih {nama} untuk tap-tapnya!",
            "tt_tpl_gift" to "Terima kasih {nama} untuk {jumlah} {hadiah}, senilai {total_koin} koin! Kamu luar biasa!",
            "tt_tpl_share" to "Makasih {nama} sudah membagikan live ini!",
            "tt_tpl_guest" to "{nama} ingin naik ke live. Host, ada permintaan bergabung dari {nama}.",
            "tt_tpl_join" to "Halo {nama}, selamat datang di live!",
            "tt_tpl_chat" to "{nama} bilang: {komentar}",
            // --- Catatan ---
            "notes" to "[]",
        )
    }

    // ---------------------------------------------------------------- generic
    /** Nilai tersimpan apa adanya (tanpa kunci bawaan). */
    fun raw(k: String): String = sp.getString(k, DEFAULTS[k] as? String ?: "") ?: ""
    /** Kosong → pakai kunci bawaan dari build (GitHub Secrets), jadi tidak perlu diisi manual. */
    fun str(k: String): String =
        if (k in KEY_FIELDS && serverOn()) Route.SERVER   // server aktif → kunci selalu dari server
        else raw(k).ifBlank { builtIn(k) }
    private fun serverOn() = raw("server_url").ifBlank { BuildConfig.SERVER_URL }.isNotBlank()
    fun builtIn(k: String): String = when (k) {
        "server_url" -> BuildConfig.SERVER_URL
        "app_token" -> BuildConfig.APP_TOKEN
        // Gemini: kunci milik pengguna sendiri (tidak ada kunci bawaan).
        // TikTok: kosong = kunci Euler Stream dari Firebase pembuat aplikasi (lihat TikTokLiveManager).
        "gemini_key", "tt_api_key" -> if (serverOn()) Route.SERVER else ""
        else -> ""
    }
    fun bool(k: String): Boolean = sp.getBoolean(k, DEFAULTS[k] as? Boolean ?: false)
    fun int(k: String): Int = sp.getInt(k, DEFAULTS[k] as? Int ?: 0)
    fun float(k: String): Float = sp.getFloat(k, DEFAULTS[k] as? Float ?: 0f)
    fun put(k: String, v: Any) {
        val e = sp.edit()
        when (DEFAULTS[k]) {
            is Boolean -> e.putBoolean(k, v.toString().toBoolean() || v == true)
            is Int -> e.putInt(k, (v as? Number)?.toInt() ?: v.toString().toDoubleOrNull()?.toInt() ?: 0)
            is Float -> e.putFloat(k, (v as? Number)?.toFloat() ?: v.toString().toFloatOrNull() ?: 0f)
            else -> e.putString(k, v.toString().trim())
        }
        e.apply()
    }

    fun toJson(): JSONObject = JSONObject().apply {
        DEFAULTS.forEach { (k, d) ->
            put(k, when (d) {
                is Boolean -> bool(k); is Int -> int(k); is Float -> float(k).toDouble()
                else -> if (k in KEY_FIELDS) raw(k) else str(k)
            })
        }
        // true = kunci sudah tertanam otomatis dari build (tidak perlu diisi)
        KEY_FIELDS.forEach { k -> put("builtin_$k", builtIn(k).isNotEmpty()) }
        put("server_active", serverOn())
        put("premium_secret_set", BuildConfig.PREMIUM_SECRET.isNotEmpty())
        put("premium_enabled", Premium.ENABLED)
        put("fb_configured", com.natan.nexa.cloud.Fire.configured)
        // Token login tidak perlu dibaca UI
        remove("app_token"); remove("server_url"); remove("fb_token"); remove("fb_refresh")
    }

    fun applyJson(json: JSONObject) {
        json.keys().forEach { k -> if (DEFAULTS.containsKey(k) && !k.startsWith("fb_")) put(k, json.get(k)) }
        syncRoute()
    }

    // ---------------------------------------------------------------- named (dipakai kode lama)
    var geminiApiKey: String get() = str("gemini_key"); set(v) = put("gemini_key", v)
    var agentModel: String get() = str("agent_model"); set(v) = put("agent_model", v)
    /** Model Live; nilai lama (gemini-3.8-live / kosong) otomatis diganti model standar hemat kuota. */
    var liveModel: String
        get() = str("live_model").trim().let {
            if (it.isBlank() || it == "gemini-2.5-flash-native-audio-preview-12-2025") LIVE_DEFAULT else it
        }
        set(v) = put("live_model", v)
    /** true = semua suara memakai Gemini otomatis (tanpa isi kode/model manual). */
    val geminiAuto: Boolean get() = bool("gemini_voice_auto") && geminiApiKey.isNotEmpty()
    /** Suara Live (Gemini native audio hanya mendukung suara Gemini). */
    val autoVoice: String get() = str("gemini_voice").ifBlank { "Kore" }
    /** Suara pilihan untuk asisten: "gemini:Kore". */
    val autoSpec: String get() = str("voice_spec").ifBlank { "gemini:$autoVoice" }
    var liveVoice: String
        get() = str("live_voice_spec").takeIf { it.startsWith("gemini:") }?.substringAfter(':')
            ?: if (geminiAuto) autoVoice else str("live_voice")
        set(v) = put("live_voice", v)
    var liveBargeIn: Boolean get() = bool("live_barge_in"); set(v) = put("live_barge_in", v)
    var imageModel: String get() = str("image_model"); set(v) = put("image_model", v)
    var voiceEngine: String get() = if (geminiAuto) autoSpec.substringBefore(':') else str("voice_engine"); set(v) = put("voice_engine", v)
    var geminiTtsModel: String
        get() = str("tts_model").ifBlank { DEFAULTS["tts_model"] as String }
        set(v) = put("tts_model", v)
    var geminiVoice: String
        get() = if (geminiAuto) (if (autoSpec.startsWith("gemini:")) autoSpec.substringAfter(':') else autoVoice) else str("tts_voice")
        set(v) = put("tts_voice", v)
    var sovitsUrl: String get() = str("sovits_url").trimEnd('/'); set(v) = put("sovits_url", v)
    var sovitsRefPath: String get() = str("sovits_ref"); set(v) = put("sovits_ref", v)
    var sovitsPromptText: String get() = str("sovits_prompt"); set(v) = put("sovits_prompt", v)
    var sovitsLang: String get() = str("sovits_lang"); set(v) = put("sovits_lang", v)
    var backendUrl: String get() = str("backend_url").trimEnd('/'); set(v) = put("backend_url", v)
    var backendToken: String get() = str("backend_token"); set(v) = put("backend_token", v)
    val assistantName: String get() = str("assistant_name").ifBlank { "Nona" }
}
