package com.natan.nexa.live

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioAttributes
import android.media.AudioDeviceCallback
import android.media.AudioDeviceInfo
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.media.audiofx.AcousticEchoCanceler
import android.media.audiofx.NoiseSuppressor
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.util.Base64
import kotlin.math.abs
import com.natan.nexa.Prefs
import com.natan.nexa.agent.Prompts
import com.natan.nexa.agent.ToolExecutor
import com.natan.nexa.agent.Tools
import com.natan.nexa.voice.Http
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.Response
import okhttp3.WebSocket
import okhttp3.WebSocketListener
import okio.ByteString
import org.json.JSONArray
import com.natan.nexa.agent.Library
import org.json.JSONObject
import java.net.URLEncoder
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale
import java.util.TimeZone
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Obrolan suara REAL-TIME dua arah (full-duplex) dengan Gemini Live API lewat WebSocket.
 *
 *  Mikrofon (PCM 16 kHz) ──► WebSocket ──► Gemini Live ──► audio (PCM 24 kHz) ──► speaker
 *                                              │
 *                                              └─► toolCall ──► ToolExecutor (kontrol HP) ──► toolResponse
 *
 * - Deteksi suara (VAD) & penyelaan (barge-in) dilakukan otomatis oleh server Live API:
 *   saat pengguna bicara di tengah jawaban, server mengirim `interrupted` → antrean audio dibuang.
 * - AcousticEchoCanceler + mode komunikasi mencegah Nona "mendengar" suaranya sendiri.
 *   Kalau HP Anda echo-nya parah, matikan "barge-in" di pengaturan (mic dibisukan saat Nona bicara).
 */
class LiveSession(
    private val context: Context,
    private val log: (String) -> Unit,
) {
    companion object {
        private const val IN_RATE = 16_000
        private const val OUT_RATE = 24_000
        private const val CHUNK_MS = 60   // potongan suara kecil = respons lebih cepat
        private const val WS_URL =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent"
        private const val WS_TOKEN_URL =
            "wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1alpha.GenerativeService.BidiGenerateContentConstrained"
        /** Cara masuk yang terakhir berhasil (0 header, 1 ?key=, 2 token sementara). */
        @Volatile private var goodMode = 0
    }

    /** Cara mengirim kunci: kunci baru AI Studio (AQ.…) & kunci lama (AIza…) didukung otomatis. */
    private var authMode = 0

    private fun enc(v: String) = URLEncoder.encode(v, "UTF-8")

    private fun iso(ms: Long): String =
        SimpleDateFormat("yyyy-MM-dd'T'HH:mm:ss'Z'", Locale.US).apply { timeZone = TimeZone.getTimeZone("UTC") }.format(Date(ms))

    /** Token sementara untuk Live (cara resmi untuk aplikasi di HP). */
    private fun ephemeralToken(): String {
        val now = System.currentTimeMillis()
        val body = JSONObject()
            .put("uses", 1)
            .put("expireTime", iso(now + 30 * 60_000L))
            .put("newSessionExpireTime", iso(now + 2 * 60_000L))
        val resp = JSONObject(String(Http.post(
            "https://generativelanguage.googleapis.com/v1alpha/auth_tokens",
            body, mapOf("x-goog-api-key" to prefs.geminiApiKey), 20_000)))
        return resp.optString("name").ifBlank { throw RuntimeException("token kosong") }
    }

    private fun connect() {
        scope.launch {
            val key = prefs.geminiApiKey
            if (key == com.natan.nexa.Route.SERVER) {
                // Lewat server NONA: kunci Gemini ada di server, bukan di HP.
                prefs.syncRoute()
                val b = Request.Builder().url("${com.natan.nexa.Route.wsBase()}/gemini-ws")
                com.natan.nexa.Route.authHeaders().forEach { (k, v) -> b.header(k, v) }
                ws = client.newWebSocket(b.build(), Listener())
                return@launch
            }
            val req = try {
                when (authMode) {
                    0 -> Request.Builder().url(WS_URL).header("x-goog-api-key", key).build()
                    1 -> Request.Builder().url("$WS_URL?key=${enc(key)}").build()
                    else -> Request.Builder().url("$WS_TOKEN_URL?access_token=${enc(ephemeralToken())}").build()
                }
            } catch (e: Exception) {
                log("Live: gagal menyiapkan koneksi (${e.message?.take(120)})")
                null
            }
            if (req == null) { if (running.get()) stopFromCallback(); return@launch }
            ws = client.newWebSocket(req, Listener())
        }
    }

    private val prefs = Prefs(context)
    private val tools = ToolExecutor(context, log)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private val client = OkHttpClient.Builder().readTimeout(0, TimeUnit.MILLISECONDS).build()

    private var ws: WebSocket? = null
    private val running = AtomicBoolean(false)
    private val ready = AtomicBoolean(false)

    private var recorder: AudioRecord? = null
    private var aec: AcousticEchoCanceler? = null
    private var ns: NoiseSuppressor? = null
    private var track: AudioTrack? = null
    private val playQueue = LinkedBlockingQueue<ByteArray>()
    @Volatile private var lastPlayMs = 0L

    /** Suara Live: "gemini:Kore" (suara asli Gemini) atau "fish:<id>" (suara pilihan/kloning). */
    private val liveSpec: String get() = prefs.str("live_voice_spec")
    /** true = suara Live memakai Fish Audio (bukan suara bawaan Gemini). */
    private var oa = false
    private val inRate: Int get() = IN_RATE

    // Sesi tanpa batas: sambung ulang otomatis memakai handle resumption Gemini.
    @Volatile private var resumeHandle: String? = null
    @Volatile private var resumed = false

    /** Sesi terakhir (≤ 60 menit, model sama) → dilanjutkan supaya obrolan tetap diingat. */
    private fun savedHandle(): String? {
        val p = prefs.str("live_resume").split('|')
        if (p.size < 3 || p[0].isBlank()) return null
        val fresh = System.currentTimeMillis() - (p[1].toLongOrNull() ?: 0) < 60 * 60_000L
        return if (fresh && p[2] == liveModels.firstOrNull()) p[0] else null
    }
    @Volatile private var everReady = false
    @Volatile private var reconnectTries = 0
    // Mode diam: Nona tidak bersuara sampai dipanggil lagi.
    @Volatile private var quiet = false
    @Volatile private var pendingQuiet = false
    private val recentHeard = StringBuilder()

    private val userText = StringBuilder()
    private val modelText = StringBuilder()

    val isConnected: Boolean get() = running.get() && ready.get()

    // ------------------------------------------------------------------ START / STOP

    /** greet = true bila dipicu wake word: NONA langsung menyahut. */
    private var greet = false
    private var firstCommand = ""
    @Volatile private var lastActivity = System.currentTimeMillis()

    fun start(greet: Boolean = false, command: String = "") {
        this.greet = greet
        this.firstCommand = command
        if (running.getAndSet(true)) return
        if (prefs.geminiApiKey.isEmpty()) { log("Isi Gemini API key kamu dulu: Pengaturan → 🔑 Kunci API Gemini (panduan ada di Tentang & Tutorial)."); running.set(false); return }
        resumeHandle = savedHandle(); resumed = resumeHandle != null; everReady = false; reconnectTries = 0; quiet = false; pendingQuiet = false; modelIdx = 0; quotaTries = 0
        oa = false   // suara Live selalu suara asli Gemini (Fish Audio sudah dihapus)
        if (oa) startVoiceWorker()
        // Live TikTok + soundcard USB: Nona pakai mic HP & suara biasa (tanpa mode panggilan), soundcard untuk TikTok
        tiktokShare = com.natan.nexa.wake.MicPolicy.shareWithTikTok(context)
        if (tiktokShare) log("🎙️ Live TikTok — Nona mendengar lewat mic HP, soundcard tetap untuk siaran TikTok.")
        else {
            talkbackRoute = (context.getSystemService(Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager)
                .isTouchExplorationEnabled
            if (talkbackRoute) log("♿ TalkBack aktif — Nona memakai jalur suara biasa. Headset terdeteksi: " +
                if (com.natan.nexa.wake.MicPolicy.headsetConnected(context)) "ya" else "tidak (lewat speaker, pakai headset agar lebih jelas)")
            else setupAudioRoute(true)
        }
        startPlayer()
        authMode = goodMode
        connect()
        log("Menyambung ke Gemini Live (${prefs.liveModel})" + (if (oa) " · suara ${liveSpec.substringBefore(':')}…" else "…"))
    }

    fun stop() {
        if (!running.getAndSet(false)) return
        ready.set(false)
        ws?.close(1000, "bye")
        ws = null
        recorder?.run { try { stop() } catch (_: Exception) {}; release() }
        recorder = null
        aec?.release(); ns?.release(); aec = null; ns = null
        playQueue.clear()
        track?.run { try { stop() } catch (_: Exception) {}; release() }
        track = null
        if (!tiktokShare && !talkbackRoute) setupAudioRoute(false)
        scope.cancel()
        val why = LiveVoiceService.stopReason.ifBlank { "dihentikan Android / alasan tidak tercatat" }
        LiveVoiceService.stopReason = ""
        log("Mode Live berhenti — $why.")
    }

    /** Kirim teks ketikan pengguna ke percakapan Live. */
    fun sendUserText(text: String): Boolean {
        if (!isConnected) return false
        if (oa) {
            send(JSONObject().put("type", "conversation.item.create").put("item", JSONObject()
                .put("type", "message").put("role", "user")
                .put("content", JSONArray().put(JSONObject().put("type", "input_text").put("text", text)))))
            return send(JSONObject().put("type", "response.create"))
        }
        return send(JSONObject().put("realtimeInput", JSONObject().put("text", text)))
    }

    /** Info sistem (telepon masuk, video selesai) yang harus disampaikan Nona. */
    fun sendSystemNote(note: String): Boolean =
        sendUserText("[INFO SISTEM, sampaikan ke pengguna dengan natural] $note")

    // ------------------------------------------------------------------ WEBSOCKET

    private inner class Listener : WebSocketListener() {
        override fun onOpen(webSocket: WebSocket, response: Response) {
            webSocket.send(setupMessage().toString())
        }

        override fun onMessage(webSocket: WebSocket, text: String) = handle(text)
        override fun onMessage(webSocket: WebSocket, bytes: ByteString) = handle(bytes.utf8())

        override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
            webSocket.close(1000, null)
            if (webSocket !== ws) return
            if (!everReady && resumed && running.get() && "quota" !in reason.lowercase()) {
                resumed = false; resumeHandle = null; prefs.put("live_resume", "")
                ws = null; connect(); return   // sesi lama kedaluwarsa → mulai obrolan baru
            }
            if (retryModel(code, reason)) return
            if (retryAuth(code, reason)) return
            if (running.get() && everReady && code != 1007 && reconnectTries < 6) return  // onClosed akan menyambung ulang
            log("Live ditutup server ($code) $reason")
            if ("quota" in reason.lowercase())
                log("Kuota Gemini kamu habis untuk semua model Live. Tunggu reset harian (±15.00–16.00 WITA) atau aktifkan billing di AI Studio.")
            if (code == 1007 || "API key" in reason)
                log("Tips: buka Pengaturan → 🔑 Kunci API Gemini → Cek kunci. Bila ❌, buat kunci baru di aistudio.google.com/apikey (panduan lengkap ada di Pengaturan → Tentang & Tutorial).")
        }

        override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
            if (webSocket !== ws) return
            if (running.get() && everReady && code != 1007 && reconnectTries < 6) { reconnect(); return }
            if (running.get()) stopFromCallback()
        }

        override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
            if (webSocket !== ws) return
            if (retryAuth(response?.code ?: 0, t.message.orEmpty() + " " + response?.message.orEmpty())) return
            if (running.get() && everReady && reconnectTries < 6) { reconnect(); return }
            // Internet sesaat putus sebelum tersambung (mis. pindah Wi-Fi/data) → coba lagi 3×
            if (running.get() && !everReady && response == null && netTries < 3 &&
                (t is java.net.UnknownHostException || t is java.net.ConnectException || t is java.net.SocketTimeoutException ||
                    t is javax.net.ssl.SSLException)) {
                netTries++
                log("🩺 Internet putus (${t.javaClass.simpleName}), mencoba lagi ($netTries/3)…")
                ws = null
                Handler(Looper.getMainLooper()).postDelayed({ if (running.get() && ws == null) connect() }, 2500L * netTries)
                return
            }
            val why = when (response?.code) {
                401 -> "Silakan login dulu di menu Akun."
                402 -> "Live khusus Premium. Aktifkan di Akun → Langganan Premium."
                else -> t.message ?: response?.message
            }
            log("Live error: $why")
            if (running.get()) stopFromCallback()
        }
    }

    /** Kunci ditolak sebelum tersambung → coba cara masuk berikutnya (header → ?key= → token sementara). */
    /** Model Live cadangan bila model pilihan tidak tersedia untuk kunci ini. */
    /** Model yang kuotanya habis dalam 1 jam terakhir: "model@waktu;model@waktu". */
    private fun skipped(): Map<String, Long> = prefs.str("live_skip").split(';').mapNotNull {
        val m = it.substringBefore('@'); val t = it.substringAfter('@', "").toLongOrNull()
        if (m.isBlank() || t == null || System.currentTimeMillis() - t > 3_600_000L) null else m to t
    }.toMap()

    private val liveModels: List<String> get() {
        // Hanya model cepat. Model 2.5 (lambat) tidak lagi dipakai sebagai cadangan.
        val all = listOf(prefs.liveModel, "gemini-3.8-live", "gemini-3.1-flash-live-preview")
            .filter { it.isNotBlank() && !it.startsWith("gemini-2.5") }.distinct()
        // Model yang kuotanya habis dilewati 1 jam → Live langsung tersambung tanpa mencoba ulang
        val ok = all.filter { it !in skipped() }
        return ok.ifEmpty { all }
    }
    private var quotaTries = 0
    private var modelIdx = 0
    private val currentModel: String get() = liveModels.getOrElse(modelIdx) { prefs.liveModel }

    /** Model ditolak ("not found / not supported") atau kuotanya habis → coba model berikutnya. */
    private fun retryModel(code: Int, reason: String): Boolean {
        val r = reason.lowercase()
        val modelErr = code == 1008 && ("not found" in r || "not supported" in r || "model" in r) && "api key" !in r && !everReady
        val quotaErr = "quota" in r || "resource_exhausted" in r || "rate limit" in r
        if (!(modelErr || quotaErr) || !running.get()) return false
        if (quotaErr) {
            if (++quotaTries > 3 || liveModels.size <= 1) return false   // semua model habis kuota
            val now = System.currentTimeMillis()
            prefs.put("live_skip", (skipped() + (currentModel to now)).entries.joinToString(";") { "${it.key}@${it.value}" })
            if (liveModels.all { it in skipped() }) return false
            modelIdx = 0   // daftar sudah tanpa model yang kuotanya habis
        } else {
            if (modelIdx >= liveModels.size - 1) return false
            modelIdx++
        }
        resumeHandle = null; resumed = false   // sesi lama milik model sebelumnya
        log(if (quotaErr) "Kuota model habis, pindah ke ${currentModel}…" else "Model Live tidak tersedia, mencoba ${currentModel}…")
        ready.set(false)
        ws = null
        connect()
        return true
    }

    private fun retryAuth(code: Int, reason: String): Boolean {
        val r = reason.lowercase()
        val authErr = code == 1007 || code == 1008 || code == 401 || code == 403 ||
            "api key" in r || "credential" in r || "unauthenticated" in r || "permission" in r
        if (!authErr || ready.get() || !running.get() || authMode >= 2) return false
        if (prefs.geminiApiKey == com.natan.nexa.Route.SERVER) return false
        authMode++
        log("Kunci ditolak, mencoba cara masuk lain (${authMode + 1}/3)…")
        ws = null
        connect()
        return true
    }

    private fun onReady() {
        ready.set(true)
        reconnectTries = 0
        lastActivity = System.currentTimeMillis()
        if (everReady) { if (recorder == null) startMic(); return }  // sambung ulang diam-diam
        everReady = true
        val main = listOf(prefs.liveModel, "gemini-3.8-live").first { it.isNotBlank() }
        val label = currentModel.removePrefix("gemini-").replace("-preview", "").replace('-', ' ')
        log(if (resumed) "✅ Lanjut ngobrol (obrolan sebelumnya masih diingat) · model $label" else "✅ Live tersambung · model $label. Silakan bicara (bisa menyela kapan saja).")
        if (currentModel != main) log("⚠️ Model utama ($main) sedang kena batas kuota, sementara memakai cadangan $label. Dicoba lagi otomatis setelah 1 jam.")
        if (!idleStarted) { idleStarted = true; startIdleWatch() }
        startMic()
        replyGot = false; askedAt = 0L
        if (resumed && (firstCommand.isNotBlank() || greet)) watchResumed()
        when {
            firstCommand.isNotBlank() -> sendUserText(firstCommand)
            greet -> sendUserText("[Pengguna baru saja memanggil namamu. Jawab sangat singkat, mis. 'Ya, ada apa?']")
        }
    }

    // ------------------------------------------------------------------ penjaga sesi lanjutan
    // Sesi lanjutan ("obrolan masih diingat") kadang tersambung tapi tidak pernah menjawab, terutama setelah
    // mode diam. Bila 8 detik setelah dipanggil / pengguna bicara tidak ada jawaban → mulai sesi baru.
    @Volatile private var netTries = 0
    @Volatile private var tiktokShare = false
    // TalkBack menyala → JANGAN pakai mode "panggilan telepon" (mode itu meredam/menghambat suara TalkBack)
    @Volatile private var talkbackRoute = false
    @Volatile private var replyGot = false
    @Volatile private var askedAt = 0L
    @Volatile private var idleStarted = false

    private fun watchResumed() {
        askedAt = System.currentTimeMillis()
        Handler(Looper.getMainLooper()).postDelayed({ checkResumed() }, 8000)
    }

    private fun checkResumed() {
        if (!running.get() || !resumed || replyGot || askedAt == 0L) return
        if (System.currentTimeMillis() - askedAt < 7500) return
        log("🩺 Sesi lama tidak menjawab — memulai sesi baru (obrolan sebelumnya tidak diingat).")
        prefs.put("live_resume", "")
        resumeHandle = null; resumed = false; everReady = false
        ready.set(false)
        recorder?.run { try { stop() } catch (_: Exception) {}; release() }
        recorder = null
        val old = ws; ws = null
        try { old?.close(1000, "fresh") } catch (_: Exception) {}
        if (firstCommand.isBlank()) greet = true
        connect()
    }

    // Penjaga bahasa: kalau Nona tiba-tiba bicara Spanyol/Italia/Portugis/Prancis/Jerman/dll., langsung disuruh kembali ke Bahasa Indonesia.
    @Volatile private var lastLangFix = 0L
    private val FOREIGN = setOf(
        "el", "los", "las", "del", "que", "por", "pero", "muy", "está", "están", "gracias", "bueno", "también", "porque", "usted", "hola", "claro", "ahora", "entonces", "puedo", "quieres", "aquí",
        "il", "della", "delle", "sono", "molto", "grazie", "perché", "anche", "questo", "questa", "sei", "ciao", "allora", "posso", "vuoi", "qui", "essere", "è",
        "não", "você", "obrigado", "obrigada", "muito", "isso", "então", "olá", "está", "tudo",
        "les", "des", "est", "avec", "très", "merci", "vous", "nous", "c'est", "je", "oui", "bonjour", "aussi", "mais",
        "der", "und", "ist", "nicht", "das", "ich", "danke", "auch", "sehr", "nein", "ja", "wie", "het", "een", "niet", "dank")
    private fun checkLanguage(text: String) {
        if (text.length < 12 || System.currentTimeMillis() - lastLangFix < 15000) return
        val words = text.lowercase().split(Regex("[^\\p{L}']+")).filter { it.isNotBlank() }
        if (words.size < 4) return
        val hits = words.filter { it in FOREIGN }
        // Huruf Jepang/Mandarin/Korea/Rusia/Thai/Hindi (Arab, Ibrani & Yunani dibiarkan — bisa kutipan kitab suci)
        val script = text.count { c -> Character.UnicodeScript.of(c.code) in setOf(Character.UnicodeScript.HAN, Character.UnicodeScript.HIRAGANA,
            Character.UnicodeScript.KATAKANA, Character.UnicodeScript.HANGUL, Character.UnicodeScript.CYRILLIC, Character.UnicodeScript.THAI,
            Character.UnicodeScript.DEVANAGARI) }
        val foreign = (hits.toSet().size >= 3 && hits.size >= words.size * 0.15) || script >= 4
        if (!foreign || prefs.str("assistant_lang").let { it.isNotBlank() && !it.startsWith("Indonesia") }) return
        lastLangFix = System.currentTimeMillis()
        log("🌐 Nona sempat memakai bahasa asing — dikembalikan ke Bahasa Indonesia.")
        sendUserText("[PENGINGAT SISTEM, bukan ucapan pengguna] Jawabanmu barusan memakai bahasa asing yang tidak dimengerti pengguna. " +
            "Ulangi isi jawaban tadi secara singkat dalam Bahasa Indonesia sekarang, dan seterusnya SELALU Bahasa Indonesia " +
            "(boleh campur sedikit bahasa Inggris). Jangan minta maaf panjang, langsung ulangi saja.")
    }

    private fun onTurnComplete() {
        if (oa && !quiet) voiceFeed("", flush = true)
        if (quiet) modelText.clear()
        if (!quiet && modelText.isNotBlank()) checkLanguage(modelText.toString())
        flushTranscripts("")
        if (pendingQuiet) {
            pendingQuiet = false
            sleep("🤫 Nona diam (tanpa kuota). Panggil \"${prefs.assistantName}\" untuk ngobrol lagi — obrolan tetap diingat.")
        }
    }

    private suspend fun runTool(name: String, args: JSONObject): String = if (name == "quiet_mode") {
        if (args.optBoolean("on", true)) { pendingQuiet = true; "OK: mode diam aktif setelah kamu selesai bicara" }
        else { quiet = false; pendingQuiet = false; "OK: kembali ngobrol" }
    } else try { tools.execute(name, args) } catch (e: Exception) { "GAGAL: ${e.message}" }

    // ------------------------------------------------------------------ SUARA KLONING DI LIVE
    // Live tetap memakai otak Gemini (dengar, paham, kontrol HP), tapi suaranya diganti suara pilihan
    // (Fish Audio / kloning sendiri): teks jawaban Gemini diucapkan per kalimat.

    /** Teks jawaban → audio PCM 24 kHz untuk pemutar Live. */
    private val voiceJobs = kotlinx.coroutines.channels.Channel<Pair<Int, String>>(kotlinx.coroutines.channels.Channel.UNLIMITED)
    @Volatile private var voiceGen = 0
    private val sentence = StringBuilder()
    private var voiceWorker: kotlinx.coroutines.Job? = null

    private fun startVoiceWorker() {
        if (voiceWorker != null) return
        voiceWorker = scope.launch {
            for ((gen, text) in voiceJobs) {
                if (gen != voiceGen || quiet) continue
                try {
                    val pcm = com.natan.nexa.voice.Tts.pcm24k(prefs, liveSpec, text)
                    if (gen != voiceGen || quiet) continue
                    var o = 0
                    while (o < pcm.size) {
                        val n = minOf(9600, pcm.size - o)
                        playQueue.offer(pcm.copyOfRange(o, o + n)); o += n
                    }
                    lastActivity = System.currentTimeMillis()
                } catch (e: Exception) {
                    log("Suara ${liveSpec.substringBefore(':')}: ${e.message?.take(140)}")
                }
            }
        }
    }

    /** Potongan teks jawaban → ucapkan setiap kalimat selesai. */
    private fun voiceFeed(piece: String, flush: Boolean = false) {
        sentence.append(piece)
        while (true) {
            val t = sentence.toString()
            val idx = t.indexOfFirst { it == '.' || it == '!' || it == '?' || it == '\n' || it == '…' }
            val cut = when {
                idx >= 0 && (idx >= 12 || flush) -> idx + 1
                t.length > 180 -> t.lastIndexOf(' ', 180).takeIf { it > 40 } ?: 180
                else -> -1
            }
            if (cut <= 0) break
            val part = t.substring(0, cut).trim()
            sentence.delete(0, cut)
            if (part.isNotBlank()) voiceJobs.trySend(voiceGen to part)
        }
        if (flush) {
            val rest = sentence.toString().trim(); sentence.clear()
            if (rest.isNotBlank()) voiceJobs.trySend(voiceGen to rest)
        }
    }

    private fun voiceCancel() { voiceGen++; sentence.clear() }

    /** Sambung ulang Live tanpa memutus obrolan (dipakai saat goAway / koneksi putus). */
    private fun reconnect() {
        if (!running.get()) return
        reconnectTries++
        ready.set(false)
        val old = ws
        ws = null
        try { old?.close(1000, "resume") } catch (_: Exception) {}
        greet = false; firstCommand = ""
        Handler(Looper.getMainLooper()).postDelayed({ if (running.get() && ws == null) connect() },
            if (reconnectTries <= 1) 200L else 1500L * reconnectTries)
    }

    /** Saat mode diam: aktif lagi bila nama dipanggil atau pengguna bilang sudah boleh lanjut. */
    private fun checkWakeFromQuiet(piece: String) {
        recentHeard.append(piece.lowercase())
        if (recentHeard.length > 160) recentHeard.delete(0, recentHeard.length - 160)
        val heard = recentHeard.toString()
        val names = (prefs.str("wake_words").split(",") + prefs.assistantName)
            .map { it.trim().lowercase() }.filter { it.length >= 3 }
        val phrases = listOf("lanjut", "udah bisa", "sudah bisa", "ngobrol lagi", "bicara lagi", "boleh ngomong",
            "udah selesai", "sudah selesai", "balik lagi", "ayo ngobrol")
        if (names.any { it in heard } || phrases.any { it in heard }) {
            quiet = false; pendingQuiet = false; recentHeard.clear()
            log("🔊 Nona aktif lagi.")
            sendUserText("[INFO SISTEM] Pengguna memanggilmu lagi / sudah selesai bicara dengan orang lain. " +
                "Sapa super singkat dengan gaya santai lalu lanjutkan obrolan.")
        }
    }

    private fun stopFromCallback() {
        LiveVoiceService.stop(context, "koneksi Live terputus / error (lihat pesan di atas)")
    }

    /** Tutup sambungan Gemini (kuota berhenti) & serahkan mikrofon ke pendengar panggilan di HP. */
    private fun sleep(message: String) {
        if (!running.get()) return
        log(if (prefs.bool("wake_enabled")) message
            else message.replace(Regex("[Pp]anggil \"[^\"]*\""), "Buka aplikasi & ketuk orb"))
        prefs.put("sleep_wake", true)   // LiveVoiceService menyalakan pendengar "Nona" setelah Live berhenti
        LiveVoiceService.stopReason = "mode diam / tidur"
        stopFromCallback()
    }

    private fun setupMessage(): JSONObject {
        Prompts.userName = prefs.str("user_name"); Prompts.language = prefs.str("assistant_lang"); Prompts.bibleVersion = prefs.str("bible_version"); Prompts.library = Library.knowledge(context)
        val system = Prompts.live(prefs.assistantName) + "\n\nAPLIKASI TERPASANG: " + tools.installedApps
        val setup = JSONObject()
            .put("model", "models/$currentModel")
            .put("generationConfig", JSONObject()
                .put("responseModalities", JSONArray().put("AUDIO"))
                // Hemat kuota: model 2.5 native audio tanpa "berpikir" panjang (lebih cepat & lebih sedikit token)
                .apply { if (currentModel.startsWith("gemini-2.5")) put("thinkingConfig", JSONObject().put("thinkingBudget", 0)) }
                .put("speechConfig", JSONObject().put("voiceConfig", JSONObject()
                    .put("prebuiltVoiceConfig", JSONObject().put("voiceName", prefs.liveVoice)))))
            .put("systemInstruction", JSONObject().put("parts", JSONArray().put(JSONObject().put("text", system))))
            // Pencarian TIDAK memakai Google Search bawaan Live (tier gratis Gemini 3 tidak punya kuotanya).
            // Live memanggil alat google_search → aplikasi yang mencarikan (2.5 Flash → Wikipedia/DuckDuckGo).
            .put("tools", JSONArray()
                .put(JSONObject().put("functionDeclarations", Tools.declarations(forLive = true))))
            // Respons cepat: Nona langsung menjawab begitu kamu berhenti bicara (jeda bisa diatur, bawaan 0,3 detik)
            .put("realtimeInputConfig", JSONObject().put("automaticActivityDetection", JSONObject()
                .put("startOfSpeechSensitivity", "START_SENSITIVITY_HIGH")
                .put("endOfSpeechSensitivity", "END_SENSITIVITY_HIGH")
                .put("prefixPaddingMs", 20)
                .put("silenceDurationMs", prefs.int("live_silence_ms").coerceIn(150, 2000))))
            .put("inputAudioTranscription", JSONObject())
            .put("outputAudioTranscription", JSONObject())
            // Sesi lebih panjang: konteks lama dipadatkan otomatis
            // Hemat kuota: riwayat dipadatkan saat > 16 rb token (tiap jawaban tidak membaca ulang obrolan yang panjang)
            .put("contextWindowCompression", JSONObject().put("triggerTokens", "16000")
                .put("slidingWindow", JSONObject().put("targetTokens", "8000")))
            // Sambung ulang tanpa kehilangan obrolan (Live aktif tanpa batas waktu)
            .put("sessionResumption", JSONObject().apply { resumeHandle?.let { put("handle", it) } })
        return JSONObject().put("setup", setup)
    }

    private fun handle(raw: String) {
        val msg = try { JSONObject(raw) } catch (e: Exception) { return }


        if (msg.has("setupComplete")) {
            goodMode = authMode
            onReady()
            return
        }

        msg.optJSONObject("serverContent")?.let { sc ->
            sc.optJSONObject("inputTranscription")?.optString("text")?.let {
                userText.append(it); lastActivity = System.currentTimeMillis()
                if (it.isNotBlank()) heardAny = true
                if (resumed && !replyGot && askedAt == 0L && it.isNotBlank()) watchResumed()
                if (quiet) checkWakeFromQuiet(it)
            }
            if (sc.has("modelTurn") || sc.has("outputTranscription")) replyGot = true
            if (!quiet) sc.optJSONObject("outputTranscription")?.optString("text")?.let {
                modelText.append(it); lastActivity = System.currentTimeMillis()
                if (oa) voiceFeed(it)
            }

            if (sc.optBoolean("interrupted", false)) {
                // BARGE-IN: pengguna menyela → buang sisa audio Nona
                if (oa) voiceCancel()
                playQueue.clear()
                track?.run { pause(); flush(); play() }
                flushTranscripts(" (disela)")
            }
            sc.optJSONObject("modelTurn")?.optJSONArray("parts")?.let { parts ->
                for (i in 0 until parts.length()) {
                    val data = parts.optJSONObject(i)?.optJSONObject("inlineData")?.optString("data")
                    if (!data.isNullOrEmpty() && !quiet && !oa) playQueue.offer(Base64.decode(data, Base64.DEFAULT))
                }
            }
            if (sc.optBoolean("turnComplete", false)) onTurnComplete()
        }

        if (msg.has("toolCall")) replyGot = true
        msg.optJSONObject("toolCall")?.optJSONArray("functionCalls")?.let { calls ->
            for (i in 0 until calls.length()) {
                val fc = calls.getJSONObject(i)
                val id = fc.optString("id")
                val name = fc.getString("name")
                val args = fc.optJSONObject("args") ?: JSONObject()
                log("🔧 $name $args")
                lastActivity = System.currentTimeMillis()
                scope.launch {
                    val result = runTool(name, args)
                    send(JSONObject().put("toolResponse", JSONObject().put("functionResponses",
                        JSONArray().put(JSONObject()
                            .put("id", id)
                            .put("name", name)
                            .put("response", JSONObject().put("result", result))))))
                }
            }
        }

        msg.optJSONObject("sessionResumptionUpdate")?.let { u ->
            if (u.optBoolean("resumable", true)) u.optString("newHandle").takeIf { it.isNotBlank() }?.let {
                resumeHandle = it
                prefs.put("live_resume", "$it|${System.currentTimeMillis()}|$currentModel")
            }
        }
        // Server akan memutus sesi sebentar lagi → sambung ulang duluan, obrolan tetap nyambung.
        if (msg.has("goAway")) reconnect()
    }

    /** Masuk mode diam sekarang (mis. ada tamu naik di live TikTok). */
    fun quietNow(message: String) = sleep(message)

    /**
     * Tutup sesi otomatis bila tidak ada percakapan selama live_idle_sec (hemat kuota).
     * Saat ada tamu di live TikTok: diam lagi lebih cepat (tt_guest_requiet_sec) setelah selesai dipakai.
     */
    private fun startIdleWatch() {
        Thread {
            while (running.get()) {
                Thread.sleep(2000)
                val guest = com.natan.nexa.tiktok.LiveCompanion.guestPresent && prefs.bool("tt_guest_quiet")
                val idleMs = if (guest) prefs.int("tt_guest_requiet_sec").coerceAtLeast(5) * 1000L
                    else prefs.int("live_idle_sec") * 1000L
                if (idleMs <= 0) continue
                val idle = System.currentTimeMillis() - lastActivity > idleMs &&
                    System.currentTimeMillis() - lastPlayMs > idleMs && playQueue.isEmpty()
                if (idle && running.get()) {
                    if (prefs.bool("diag_log")) log("🩺 Suara terkirim ${sentBytes / (inRate * 2)} detik, yang keras ${voicedBytes / (inRate * 2)} detik. " +
                        "Ucapanmu dikenali server: ${if (heardAny) "ya" else "TIDAK"}.")
                    sleep(if (guest) "🤫 Masih ada tamu di live — Nona diam lagi. Panggil \"${prefs.assistantName}\" kalau butuh."
                        else "💤 Nona tidur (tidak ada obrolan ${if (idleMs < 60000) "${idleMs / 1000} detik" else "${idleMs / 60000} menit"}). " +
                            "Panggil \"${prefs.assistantName}\" untuk lanjut — obrolan tetap diingat.")
                    break
                }
            }
        }.apply { name = "nexa-idle"; isDaemon = true; start() }
    }

    private fun flushTranscripts(suffix: String) {
        if (userText.isNotBlank()) log("Kamu: ${userText.toString().trim()}")
        if (modelText.isNotBlank()) log("Nona: ${modelText.toString().trim()}$suffix")
        userText.clear(); modelText.clear()
    }

    private fun send(obj: JSONObject): Boolean = ws?.send(obj.toString()) ?: false

    // ------------------------------------------------------------------ AUDIO

    @SuppressLint("MissingPermission") // izin RECORD_AUDIO diminta di MainActivity
    private fun startMic() {
        val rate = inRate
        val minBuf = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val chunkBytes = rate * 2 * CHUNK_MS / 1000
        val rec = AudioRecord(
            // VOICE_COMMUNICATION = jalur suara telepon: jernih untuk ucapan & tidak membungkam TalkBack
            if (tiktokShare && !com.natan.nexa.wake.MicPolicy.talkbackOn(context)) MediaRecorder.AudioSource.VOICE_RECOGNITION
            else MediaRecorder.AudioSource.VOICE_COMMUNICATION, rate,
            AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT,
            maxOf(minBuf, chunkBytes * 4)
        )
        if (rec.state != AudioRecord.STATE_INITIALIZED) {
            log("GAGAL: mikrofon tidak bisa dibuka (izin mikrofon?)")
            return
        }
        if (tiktokShare) com.natan.nexa.wake.MicPolicy.builtinMic(context)?.let { rec.setPreferredDevice(it) }
        // Simpan referensinya; kalau tidak, efek bisa dilepas oleh garbage collector.
        if (AcousticEchoCanceler.isAvailable())
            aec = AcousticEchoCanceler.create(rec.audioSessionId)?.also { it.setEnabled(true) }
        if (NoiseSuppressor.isAvailable())
            ns = NoiseSuppressor.create(rec.audioSessionId)?.also { it.setEnabled(true) }
        recorder = rec
        rec.startRecording()
        diagMic(rec)

        Thread {
            val buf = ByteArray(chunkBytes)
            val gate = com.natan.nexa.wake.MicPolicy.TalkbackGate()
            val preroll = ArrayDeque<ByteArray>()
            var headset = false
            var headsetAt = 0L
            sentBytes = 0L; voicedBytes = 0L; heardAny = false
            fun sendAudio(b: ByteArray, len: Int) {
                var i = 0; var peak = 0
                while (i + 1 < len) { val v = abs(((b[i].toInt() and 0xff) or (b[i + 1].toInt() shl 8)).toShort().toInt()); if (v > peak) peak = v; i += 2 }
                sentBytes += len; if (peak > 3000) voicedBytes += len
                send(JSONObject().put("realtimeInput", JSONObject().put("audio",
                    JSONObject().put("data", Base64.encodeToString(b, 0, len, Base64.NO_WRAP)).put("mimeType", "audio/pcm;rate=$rate"))))
            }
            var checkedAt = 0L
            var yielded = false
            while (running.get() && recorder === rec) {
                // Dikte suara / aplikasi lain merekam → lepaskan mic sebentar, sambungan Nona tetap hidup
                if (talkbackRoute && System.currentTimeMillis() - checkedAt > 400) {
                    checkedAt = System.currentTimeMillis()
                    val busy = com.natan.nexa.wake.MicPolicy.otherRecording(context, rec.audioSessionId)
                    if (busy != yielded) {
                        yielded = busy
                        try { if (busy) rec.stop() else rec.startRecording() } catch (_: Exception) {}
                        log(if (busy) "🎤 Aplikasi lain memakai mic (dikte) — Nona berhenti mendengar sebentar." else "🎤 Nona mendengar lagi.")
                    }
                }
                if (yielded) { try { Thread.sleep(200) } catch (_: InterruptedException) {}; continue }
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) continue
                if (diagUntil > 0) diagLevel(buf, n)
                // Mode tanpa barge-in: bisukan mic selama Nona bicara
                val speaking = System.currentTimeMillis() - lastPlayMs < 400
                // Jalur biasa + speaker HP: tanpa peredam gema, mic dijeda selama Nona bicara supaya tidak mendengar dirinya
                if (speaking && (!prefs.liveBargeIn || (talkbackRoute && !headset))) continue
                // Pakai headset: TalkBack tidak masuk mic → suaramu selalu diteruskan, walau TalkBack sedang bicara.
                // Speaker HP: selama TalkBack bicara, hanya suaramu yang jelas lebih keras yang diteruskan.
                val now = System.currentTimeMillis()
                if (now - headsetAt > 1000) { headsetAt = now; headset = com.natan.nexa.wake.MicPolicy.headsetConnected(context) }
                if (!headset && com.natan.nexa.wake.MicPolicy.a11ySpeaking(context, 500)) {
                    var sum = 0.0; var i = 0
                    while (i + 1 < n) { val v = ((buf[i].toInt() and 0xff) or (buf[i + 1].toInt() shl 8)).toShort().toDouble(); sum += v * v; i += 2 }
                    if (!gate.pass(kotlin.math.sqrt(sum / maxOf(1, n / 2)), now)) {
                        preroll.addLast(buf.copyOf(n)); if (preroll.size > 2) preroll.removeFirst()
                        java.util.Arrays.fill(buf, 0.toByte())
                    } else while (preroll.isNotEmpty()) preroll.removeFirst().let { sendAudio(it, it.size) }
                } else { gate.reset(); preroll.clear() }
                sendAudio(buf, n)
            }
        }.apply { name = "nexa-mic"; start() }
    }

    // ------------------------------------------------------------------ DIAGNOSA MIC
    @Volatile private var sentBytes = 0L
    @Volatile private var voicedBytes = 0L
    @Volatile private var heardAny = false
    @Volatile private var diagUntil = 0L
    @Volatile private var diagPeak = 0
    @Volatile private var diagLoud = 0L

    /** Catat mic yang dipakai + apakah ada suara masuk (Pengaturan → Umum → Catatan diagnosa). */
    private fun diagMic(rec: AudioRecord) {
        if (!prefs.bool("diag_log")) return
        diagPeak = 0; diagLoud = 0; diagUntil = System.currentTimeMillis() + 10_000
        Handler(Looper.getMainLooper()).postDelayed({
            val d = rec.routedDevice
            val name = d?.let { "${it.productName} (${devType(it.type)})" } ?: "tidak diketahui"
            log("🩺 Mic Live: $name")
        }, 1200)
    }

    private fun diagLevel(buf: ByteArray, n: Int) {
        var peak = 0
        var i = 0
        while (i + 1 < n) { val v = abs((buf[i].toInt() and 0xff) or (buf[i + 1].toInt() shl 8)); if (v > peak) peak = v; i += 2 }
        if (peak > diagPeak) diagPeak = peak
        if (peak > 1500) diagLoud = System.currentTimeMillis()
        if (System.currentTimeMillis() > diagUntil) {
            diagUntil = 0
            log(if (diagPeak < 300) "🩺 ⚠️ Mic Live SUNYI 10 detik pertama (puncak $diagPeak). Suara tidak masuk — cek mic soundcard/headset atau aplikasi lain yang memakai mic."
                else "🩺 Mic Live menerima suara (puncak $diagPeak dari 32767).")
        }
    }

    private fun devType(t: Int) = when (t) {
        AudioDeviceInfo.TYPE_BUILTIN_MIC -> "mic HP"
        AudioDeviceInfo.TYPE_USB_DEVICE, AudioDeviceInfo.TYPE_USB_HEADSET, AudioDeviceInfo.TYPE_USB_ACCESSORY -> "USB"
        AudioDeviceInfo.TYPE_WIRED_HEADSET -> "headset kabel"
        AudioDeviceInfo.TYPE_BLUETOOTH_SCO -> "Bluetooth"
        else -> if (Build.VERSION.SDK_INT >= 31 && t == AudioDeviceInfo.TYPE_BLE_HEADSET) "Bluetooth LE" else "tipe $t"
    }

    private fun startPlayer() {
        val minBuf = AudioTrack.getMinBufferSize(OUT_RATE, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val t = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(if (tiktokShare || talkbackRoute) AudioAttributes.USAGE_ASSISTANT else AudioAttributes.USAGE_VOICE_COMMUNICATION)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build())
            .setAudioFormat(AudioFormat.Builder()
                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setSampleRate(OUT_RATE)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO)
                .build())
            .setBufferSizeInBytes(minBuf * 2)
            .setPerformanceMode(AudioTrack.PERFORMANCE_MODE_LOW_LATENCY)
            .setTransferMode(AudioTrack.MODE_STREAM)
            .build()
        track = t
        t.play()
        Thread {
            while (running.get() && track === t) {
                val chunk = playQueue.poll(200, TimeUnit.MILLISECONDS) ?: continue
                lastPlayMs = System.currentTimeMillis()
                t.write(chunk, 0, chunk.size)
                lastPlayMs = System.currentTimeMillis()
            }
        }.apply { name = "nexa-speaker"; start() }
    }

    // Urutan prioritas: headset Bluetooth (LE / SCO) → headset kabel / USB → speaker HP.
    private val headsetTypes: List<Int> = buildList {
        if (Build.VERSION.SDK_INT >= 31) add(AudioDeviceInfo.TYPE_BLE_HEADSET)
        add(AudioDeviceInfo.TYPE_BLUETOOTH_SCO)
        add(AudioDeviceInfo.TYPE_WIRED_HEADSET)
        add(AudioDeviceInfo.TYPE_WIRED_HEADPHONES)
        if (Build.VERSION.SDK_INT >= 26) add(AudioDeviceInfo.TYPE_USB_HEADSET)
    }
    private var deviceCallback: AudioDeviceCallback? = null
    @Volatile private var scoStarted = false

    /**
     * Mode komunikasi (echo canceller aktif). Suara Nona otomatis masuk ke headset/earphone
     * (kabel, USB, Bluetooth) bila terpasang, dan pindah otomatis saat headset dicolok/dicabut.
     * Tanpa headset → speaker HP yang keras.
     */
    @Suppress("DEPRECATION")
    private fun setupAudioRoute(on: Boolean) {
        val am = context.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        if (on) {
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            applyRoute(am)
            if (deviceCallback == null) {
                val cb = object : AudioDeviceCallback() {
                    override fun onAudioDevicesAdded(added: Array<out AudioDeviceInfo>) { if (running.get()) applyRoute(am) }
                    override fun onAudioDevicesRemoved(removed: Array<out AudioDeviceInfo>) { if (running.get()) applyRoute(am) }
                }
                deviceCallback = cb
                am.registerAudioDeviceCallback(cb, Handler(Looper.getMainLooper()))
            }
        } else {
            deviceCallback?.let { cb -> am.unregisterAudioDeviceCallback(cb) }
            deviceCallback = null
            if (Build.VERSION.SDK_INT >= 31) am.clearCommunicationDevice()
            else {
                if (scoStarted) { try { am.stopBluetoothSco() } catch (_: Exception) {}; am.isBluetoothScoOn = false; scoStarted = false }
                am.isSpeakerphoneOn = false
            }
            am.mode = AudioManager.MODE_NORMAL
        }
    }

    @Suppress("DEPRECATION")
    private fun applyRoute(am: AudioManager) {
        try {
            if (Build.VERSION.SDK_INT >= 31) {
                val devs = am.availableCommunicationDevices
                val headset = headsetTypes.firstNotNullOfOrNull { t -> devs.firstOrNull { it.type == t } }
                val target = headset ?: devs.firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_SPEAKER }
                if (target != null) am.setCommunicationDevice(target)
                log(if (headset != null) "🎧 Suara Nona lewat headset (${headset.productName})" else "🔊 Suara Nona lewat speaker")
            } else {
                val outs = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
                val bt = outs.any { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP }
                val wired = outs.any { it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET || it.type == AudioDeviceInfo.TYPE_WIRED_HEADPHONES ||
                    (Build.VERSION.SDK_INT >= 26 && it.type == AudioDeviceInfo.TYPE_USB_HEADSET) }
                when {
                    wired -> { am.isSpeakerphoneOn = false; log("🎧 Suara Nona lewat headset kabel") }
                    bt && am.isBluetoothScoAvailableOffCall -> {
                        am.isSpeakerphoneOn = false
                        if (!scoStarted) { am.startBluetoothSco(); am.isBluetoothScoOn = true; scoStarted = true }
                        log("🎧 Suara Nona lewat headset Bluetooth")
                    }
                    else -> {
                        if (scoStarted) { try { am.stopBluetoothSco() } catch (_: Exception) {}; am.isBluetoothScoOn = false; scoStarted = false }
                        am.isSpeakerphoneOn = true
                    }
                }
            }
        } catch (e: Exception) {
            log("Rute audio: ${e.message}")
        }
    }
}
