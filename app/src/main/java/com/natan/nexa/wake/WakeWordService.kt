package com.natan.nexa.wake

import android.app.Service
import android.annotation.SuppressLint
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.media.AudioManager
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import com.natan.nexa.Prefs
import com.natan.nexa.agent.AgentRunner
import com.natan.nexa.live.LiveVoiceService

/**
 * Pendengar WAKE WORD di latar belakang: ucapkan "Nona" (atau nama asisten Anda)
 * dan NONA langsung menyahut lewat mode Live — tanpa membuka aplikasi.
 *
 * Memakai pengenal suara bawaan Android (on-device bila tersedia) secara berulang.
 * Bisa juga langsung memberi perintah: "Nona, buka YouTube".
 *
 * Catatan: ini bukan detektor hotword khusus berdaya-rendah seperti "Ok Google";
 * pemakaian baterai lebih tinggi. Untuk deteksi hotword sangat hemat, ganti dengan
 * Picovoice Porcupine (butuh AccessKey) di fungsi startListening().
 */
class WakeWordService : Service() {

    companion object {
        @Volatile var isRunning = false
            private set

        fun start(context: Context) {
            if (LiveVoiceService.isActive) return
            try {
                ContextCompat.startForegroundService(context, Intent(context, WakeWordService::class.java))
            } catch (e: Exception) {
                // Android 12+ melarang memulai layanan mikrofon dari latar belakang tertentu
                AgentRunner.log("🩺 ⚠️ Pendengar \"Nona\" GAGAL menyala dari latar belakang (batasan Android: ${e.javaClass.simpleName}). " +
                    "Ketuk notifikasi Nona atau buka aplikasi sekali.")
                Notifications.info(context, "NONA siap dipanggil", "Ketuk untuk mengaktifkan pendengar \"Nona\"")
            }
        }

        fun pause(context: Context) {
            context.stopService(Intent(context, WakeWordService::class.java))
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private var recognizer: SpeechRecognizer? = null
    private var stopped = false
    private var errorStreak = 0
    private lateinit var prefs: Prefs
    private var mutedSystem = false

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        prefs = Prefs(this)
        val type = if (Build.VERSION.SDK_INT >= 30) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else 0
        ServiceCompat.startForeground(this, Notifications.WAKE_ID,
            Notifications.ongoing(this, "Ucapkan \"${prefs.assistantName}\" untuk memanggil",
                "NONA AI siaga di latar belakang", null), type)
        isRunning = true
        stopped = false
        com.natan.nexa.system.Updater.schedule(this)
        if (recognizer == null) main.post { startListening() }
        return START_STICKY
    }

    override fun onDestroy() {
        engineOn = false
        stopped = true
        isRunning = false
        main.removeCallbacksAndMessages(null)
        recognizer?.destroy()
        recognizer = null
        stopOwnMic()
        setBeepMuted(false)
        super.onDestroy()
    }

    // ------------------------------------------------------------------ mendengar
    private fun wakeWords(): List<String> =
        (prefs.str("wake_words") + "," + prefs.assistantName)
            .split(',').map { it.trim().lowercase() }.filter { it.length >= 3 }.distinct()

    private fun startListening() {
        if (stopped) return
        if (engineOn) return
        // Pendengar mandiri di HP (model "Halo Nona" / rekaman pribadi): tanpa bip, tanpa internet
        if (startEngine()) return
        // Saat TalkBack menyala, JANGAN jatuh ke pengenal Google (bunyi bip & mengganggu pembacaan layar)
        val talkback = (getSystemService(android.content.Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager)
            .isTouchExplorationEnabled
        if (talkback && prefs.str("wake_mode") != "google") {
            if (System.currentTimeMillis() - lastErrLog > 60_000) {
                lastErrLog = System.currentTimeMillis()
                AgentRunner.log("🩺 ⚠️ Pendengar mandiri belum bisa dimulai (mic dipakai aplikasi lain / model belum ada) — dicoba lagi.")
            }
            restart(10_000); return
        }
        if (prefs.bool("diag_log") && diagStart == 0L) {
            AgentRunner.log("🩺 Pendengar \"${prefs.assistantName}\" menyala (pengenal suara " +
                (if (Build.VERSION.SDK_INT >= 33 && SpeechRecognizer.isOnDeviceRecognitionAvailable(this)) "Google di HP" else "Google") + ", ada bip).")
            diagStart = System.currentTimeMillis(); diagMaxRms = -100f; diagWarned = false
        }
        if (!SpeechRecognizer.isRecognitionAvailable(this)) {
            AgentRunner.log("Wake word: pengenal suara tidak tersedia di HP ini (pasang/aktifkan Google app).")
            stopSelf(); return
        }
        recognizer?.destroy()
        val r = if (Build.VERSION.SDK_INT >= 33 && SpeechRecognizer.isOnDeviceRecognitionAvailable(this))
            SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
        else SpeechRecognizer.createSpeechRecognizer(this)
        recognizer = r
        r.setRecognitionListener(listener)
        setBeepMuted(prefs.bool("wake_mute_beep"))
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID")
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
            putExtra(RecognizerIntent.EXTRA_MAX_RESULTS, 3)
        }
        // Saat live TikTok (jendela kecil Nona tampil): Nona merekam mikrofon sendiri lalu mengalirkannya
        // ke pengenal suara, supaya Android membagi mikrofon (TikTok tetap dapat suara, Nona juga).
        stopOwnMic()
        if (Build.VERSION.SDK_INT >= 33 && com.natan.nexa.accessibility.NexaAccessibilityService.instance?.micOverlayShown == true)
            ownMicSource()?.let { fd ->
                i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, fd)
                i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
                i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, android.media.AudioFormat.ENCODING_PCM_16BIT)
                i.putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000)
            }
        try { r.startListening(i) } catch (e: Exception) { restart(1500) }
    }

    // ------------------------------------------------------------------ mikrofon milik Nona (live TikTok)
    @Volatile private var ownRec: android.media.AudioRecord? = null
    private var ownPipe: Array<android.os.ParcelFileDescriptor>? = null

    @android.annotation.SuppressLint("MissingPermission")
    private fun ownMicSource(): android.os.ParcelFileDescriptor? = try {
        val rate = 16000
        val min = android.media.AudioRecord.getMinBufferSize(rate, android.media.AudioFormat.CHANNEL_IN_MONO,
            android.media.AudioFormat.ENCODING_PCM_16BIT)
        val rec = android.media.AudioRecord(android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION, rate,
            android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 6400))
        if (rec.state != android.media.AudioRecord.STATE_INITIALIZED) { rec.release(); null } else {
            val pipe = android.os.ParcelFileDescriptor.createPipe()
            ownPipe = pipe; ownRec = rec
            rec.startRecording()
            Thread {
                val buf = ByteArray(3200)
                try {
                    android.os.ParcelFileDescriptor.AutoCloseOutputStream(pipe[1]).use { out ->
                        while (ownRec === rec) {
                            val n = rec.read(buf, 0, buf.size)
                            if (n > 0) out.write(buf, 0, n) else if (n < 0) break
                        }
                    }
                } catch (_: Exception) { }
            }.apply { name = "nexa-wake-mic"; isDaemon = true; start() }
            pipe[0]
        }
    } catch (e: Exception) { null }

    private fun stopOwnMic() {
        val rec = ownRec ?: return
        ownRec = null
        try { rec.stop() } catch (_: Exception) {}
        rec.release()
        try { ownPipe?.get(0)?.close() } catch (_: Exception) {}
        ownPipe = null
    }

    private fun restart(delayMs: Long) {
        if (stopped) return
        main.removeCallbacksAndMessages(null)
        main.postDelayed({ startListening() }, delayMs)
    }

    /** Cek apakah teks mengandung wake word; kembalikan sisa kalimat (perintah) atau null. */
    private fun match(texts: List<String>): String? {
        val words = wakeWords()
        for (raw in texts) {
            val t = raw.lowercase()
            for (w in words) {
                val idx = t.indexOf(w)
                if (idx >= 0) return t.substring(idx + w.length).trim(' ', ',', '.', '!', '?')
            }
        }
        return null
    }

    private fun onWake(command: String) {
        engineOn = false
        stopped = true
        recognizer?.destroy(); recognizer = null
        stopOwnMic()
        setBeepMuted(false)
        val suffix = if (command.isNotBlank()) ": \"$command\"" else ""
        AgentRunner.log("👋 Dipanggil$suffix")
        // Tanda langsung (tanpa menunggu internet): bunyi "ting" singkat begitu panggilan terdengar
        try {
            android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, 70).apply {
                startTone(android.media.ToneGenerator.TONE_PROP_ACK, 140)
                main.postDelayed({ release() }, 400)
            }
        } catch (_: Exception) {}
        // Dari luar aplikasi: Android membatasi mikrofon untuk layanan yang dimulai di latar belakang.
        // Dengan izin "Tampil di atas aplikasi lain", Nona membuka dirinya sebentar lalu kembali ke latar.
        val overlayOk = android.os.Build.VERSION.SDK_INT < 23 || android.provider.Settings.canDrawOverlays(this)
        val liveTikTok = com.natan.nexa.accessibility.NexaAccessibilityService.instance?.micOverlayShown == true ||
            MicPolicy.tiktokLive()   // jangan menutupi layar live TikTok (siaran bisa terjeda)
        if (!com.natan.nexa.MainActivity.visible && overlayOk && !liveTikTok) {
            try {
                startActivity(android.content.Intent(this, com.natan.nexa.MainActivity::class.java)
                    .addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK or android.content.Intent.FLAG_ACTIVITY_SINGLE_TOP)
                    .putExtra("live_wake", true).putExtra("live_command", command).putExtra("back_after", true))
            } catch (e: Exception) {
                LiveVoiceService.start(this, greet = true, command = command)
            }
        } else {
            if (!overlayOk) AgentRunner.log("Tips: izinkan \"Tampil di atas aplikasi lain\" agar Nona selalu bisa dipanggil dari mana saja.")
            LiveVoiceService.start(this, greet = true, command = command)
        }
        stopSelf()
    }

    private val listener = object : RecognitionListener {
        override fun onReadyForSpeech(params: Bundle?) {}
        override fun onBeginningOfSpeech() {}
        override fun onRmsChanged(rmsdB: Float) {
            if (rmsdB > diagMaxRms) diagMaxRms = rmsdB
            if (!diagWarned && diagStart > 0 && System.currentTimeMillis() - diagStart > 30_000) {
                diagWarned = true
                if (diagMaxRms < 1f) AgentRunner.log("🩺 ⚠️ Pendengar \"Nona\" tidak menangkap suara apa pun selama 30 detik. " +
                    "Mic yang dipakai pengenal suara Google mungkin mic HP, bukan mic headset/soundcard, atau mic sedang dipakai aplikasi lain.")
                else AgentRunner.log("🩺 Pendengar \"Nona\" menangkap suara (level ${"%.1f".format(diagMaxRms)} dB).")
            }
        }
        override fun onBufferReceived(buffer: ByteArray?) {}
        override fun onEndOfSpeech() {}
        override fun onEvent(eventType: Int, params: Bundle?) {}

        // Hasil sementara diabaikan: tunggu hasil akhir supaya perintah setelah nama ikut tertangkap
        override fun onPartialResults(partialResults: Bundle?) {}

        override fun onResults(results: Bundle?) {
            errorStreak = 0
            val list = results?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION) ?: emptyList()
            // Suara TalkBack yang tertangkap pengenal Google → abaikan
            val cmd = if (!MicPolicy.headsetConnected(this@WakeWordService) && MicPolicy.a11ySpeaking(this@WakeWordService, 2500)) null
                else match(list)
            if (cmd == null && prefs.bool("diag_log") && list.isNotEmpty()) {
                val heard = list.first().take(60)
                if (heard != lastHeard) { lastHeard = heard; AgentRunner.log("🩺 👂 Terdengar: \"$heard\" (bukan panggilan)") }
            }
            if (cmd != null) onWake(cmd) else restart(250)
        }

        override fun onError(error: Int) {
            when (error) {
                SpeechRecognizer.ERROR_INSUFFICIENT_PERMISSIONS -> {
                    AgentRunner.log("Wake word: izin mikrofon belum diberikan."); stopSelf()
                }
                SpeechRecognizer.ERROR_NO_MATCH, SpeechRecognizer.ERROR_SPEECH_TIMEOUT -> restart(200)
                else -> {
                    if (prefs.bool("diag_log") && System.currentTimeMillis() - lastErrLog > 60_000) {
                        lastErrLog = System.currentTimeMillis()
                        AgentRunner.log("🩺 Pendengar \"Nona\" error: ${errName(error)}")
                    }
                    errorStreak++
                    restart((1000L * errorStreak).coerceAtMost(15_000))
                }
            }
        }
    }

    // ------------------------------------------------------------------ pendengar mandiri (WakeEngine)
    @Volatile private var engineOn = false
    @Volatile private var policyDirty = false

    @SuppressLint("MissingPermission")
    private fun startEngine(): Boolean {
        val pick = try { WakeChoice.pick(this) } catch (e: Exception) { null } ?: return false
        val (model, matcher) = pick
        val engine = try { WakeEngine(this) } catch (e: Exception) {
            AgentRunner.log("🩺 Pendengar mandiri gagal dimuat (${e.message?.take(300)}), pakai pengenal Google."); return false
        }
        val min = AudioRecord.getMinBufferSize(16000, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val source = if (MicPolicy.talkbackOn(this)) MicPolicy.quietSource() else MediaRecorder.AudioSource.VOICE_RECOGNITION
        val rec = AudioRecord(source, 16000, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(min, WakeEngine.CHUNK * 2 * 4))
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); engine.close(); return false }
        val sens = prefs.int("wake_sens").coerceIn(1, 5)
        val modelThr = model?.let { WakeChoice.modelThr(it, sens) }
        val distThr = matcher?.let { WakeChoice.distThr(it, sens) }
        val label = model?.phrase ?: matcher?.phrase ?: "?"
        if (prefs.bool("diag_log")) AgentRunner.log("🩺 Pendengar mandiri: \"$label\" (" +
            (if (model != null) "model terlatih" else "rekaman pribadi") + ", tanpa bip, ${engine.backend}) · kepekaan $sens")
        engineOn = true
        MicPolicy.watchSpeech(this)
        // Hanya suaramu: kalau ada rekaman pribadi "Halo Nona", panggilan juga harus mirip rekaman suaramu
        // Rekaman lama yang belum pernah diolah → olah otomatis sekali (tidak perlu rekam ulang)
        if (model != null && prefs.bool("wake_voice_only") && PersonalWake.matcher(this) == null && PersonalWake.samples(this).size >= 4) {
            val phrase = PersonalWake.info(this).optString("phrase").ifBlank { "halo ${prefs.assistantName.lowercase()}" }
            val r = try { PersonalWake.build(this, phrase) } catch (e: Exception) { "gagal: ${e.message?.take(60)}" }
            AgentRunner.log("🎤 Rekaman suaramu dipakai untuk \"Hanya suaraku\": $r")
        }
        val voiceGate = if (model != null && prefs.bool("wake_voice_only")) PersonalWake.matcher(this) else null
        if (prefs.bool("wake_voice_only") && model != null) AgentRunner.log(if (voiceGate != null)
            "🎤 \"Hanya suaraku\" aktif — memakai rekaman suaramu." else "🎤 \"Hanya suaraku\" belum aktif: belum ada rekaman suaramu di HP ini (rekam minimal 4×).")
        val voiceThr = voiceGate?.let { WakeChoice.distThr(it, sens) * 1.2f }
        MicPolicy.watchCamera(this)
        MicPolicy.onChange = { policyDirty = true }      // kamera dibuka/ditutup → mic langsung pindah
        Thread {
            val buf = ShortArray(WakeEngine.CHUNK)
            var best = if (model != null) 0f else Float.MAX_VALUE
            var bestAt = System.currentTimeMillis()
            var woke = false
            var recording = false
            var usingBuiltin = false
            var lastPolicy = 0L
            var headset = false
            // Acuan suaramu: rekaman pribadi (dipakai untuk menolak suara TalkBack / orang lain)
            val hasVoiceRef = voiceGate != null || model == null
            try {
                while (engineOn && !stopped) {
                    // Berbagi mic dengan TikTok (soundcard USB hanya bisa satu aplikasi)
                    val now = System.currentTimeMillis()
                    if (now - lastPolicy > 1000 || policyDirty) {
                        policyDirty = false
                        lastPolicy = now
                        headset = MicPolicy.headsetConnected(this)
                        val busy = MicPolicy.micWantedByOthers(this, if (recording) rec else null)
                        val release = busy || MicPolicy.releaseForTikTok(this)
                        if (release && recording) {
                            rec.stop(); recording = false
                            if (prefs.bool("diag_log")) AgentRunner.log(if (busy) "🩺 Keyboard/dikte memakai mic — pendengar Nona istirahat sebentar."
                                else "🩺 Live TikTok — Nona melepas mic (pengaturan: lepas mic).")
                        }
                        if (release) { Thread.sleep(1000); continue }
                        val share = MicPolicy.shareWithTikTok(this)
                        if (share != usingBuiltin) {
                            rec.setPreferredDevice(if (share) MicPolicy.builtinMic(this) else null)
                            usingBuiltin = share
                            if (prefs.bool("diag_log")) AgentRunner.log(if (share)
                                "🩺 Layar live TikTok — Nona mendengar lewat mic HP, soundcard untuk TikTok."
                                else "🩺 Nona kembali memakai mic utama.")
                            if (recording) { rec.stop(); recording = false }   // buka ulang supaya rute mic pindah
                        }
                        if (!recording) { rec.startRecording(); recording = true; engine.reset() }
                    }
                    var got = 0
                    while (got < buf.size && engineOn) { val r = rec.read(buf, got, buf.size - got); if (r <= 0) break; got += r }
                    if (got < buf.size) continue
                    // Tetap mendengar walau TalkBack bicara: headset → TalkBack tak masuk mic; speaker → dicocokkan dengan suaramu
                    val tbNoisy = !headset && MicPolicy.a11ySpeaking(this)
                    if (tbNoisy && !hasVoiceRef) { engine.reset(); continue }
                    engine.feed(buf) ?: continue
                    val hit0 = if (model != null) {
                        val w = engine.window() ?: continue
                        val s = model.score(w); if (s > best) best = s
                        // Di tengah suara TalkBack skor turun → dilonggarkan (tetap dicek kemiripan dengan suaramu)
                        s >= (if (tbNoisy) modelThr!! * 0.8f else modelThr!!)
                    } else {
                        val d = matcher!!.distance(engine.embeddings); if (d < best) best = d
                        d <= distThr!!
                    }
                    var hit = hit0
                    // Pakai headset: mic dekat mulutmu & TalkBack tak masuk → tidak perlu saringan rekaman (mic-nya bisa beda)
                    if (hit && voiceGate != null && !headset) {
                        val d = voiceGate.distance(engine.embeddings)
                        if (d > voiceThr!!) {
                            hit = false; engine.reset()
                            if (prefs.bool("diag_log")) AgentRunner.log("🩺 👂 Terdengar mirip \"$label\" tapi bukan suaramu (jarak ${"%.2f".format(d)} > ${"%.2f".format(voiceThr)}) — diabaikan.")
                        }
                    }
                    if (hit) { woke = true; break }
                    // diagnosa: tiap 60 detik catat "hampir terpanggil" bila ada
                    if (System.currentTimeMillis() - bestAt > 60_000) {
                        if (prefs.bool("diag_log")) {
                            val near = if (model != null) best >= modelThr!! * 0.5f else best <= distThr!! * 1.5f
                            if (near) AgentRunner.log("🩺 👂 Hampir terpanggil: skor ${"%.2f".format(best)} (perlu " +
                                (if (model != null) "≥ ${"%.2f".format(modelThr)}" else "≤ ${"%.2f".format(distThr)}") + ")")
                        }
                        best = if (model != null) 0f else Float.MAX_VALUE; bestAt = System.currentTimeMillis()
                    }
                }
            } catch (e: Exception) {
                AgentRunner.log("🩺 Pendengar mandiri berhenti: ${e.message?.take(80)}")
            } finally {
                try { rec.stop() } catch (_: Exception) {}
                rec.release(); engine.close()
                engineOn = false
            }
            if (woke) main.post { onWake("") }
        }.apply { name = "nona-wake-engine"; isDaemon = true; start() }
        return true
    }

    // ------------------------------------------------------------------ diagnosa
    @Volatile private var diagStart = 0L
    @Volatile private var diagMaxRms = -100f
    @Volatile private var diagWarned = false
    private var lastHeard = ""
    private var lastErrLog = 0L

    private fun errName(e: Int) = when (e) {
        SpeechRecognizer.ERROR_AUDIO -> "mic tidak bisa dipakai (ERROR_AUDIO) — mungkin dipakai aplikasi lain"
        SpeechRecognizer.ERROR_NETWORK, SpeechRecognizer.ERROR_NETWORK_TIMEOUT -> "jaringan"
        SpeechRecognizer.ERROR_RECOGNIZER_BUSY -> "pengenal suara sedang sibuk dipakai aplikasi lain"
        SpeechRecognizer.ERROR_CLIENT -> "client"
        SpeechRecognizer.ERROR_SERVER -> "server Google"
        12 -> "bahasa Indonesia tidak didukung pengenal di HP"
        13 -> "paket bahasa Indonesia offline belum diunduh"
        else -> "kode $e"
    }

    /** Bisukan bunyi "bip" pengenal suara (stream sistem) selama mendengarkan. */
    @Suppress("DEPRECATION")
    private fun setBeepMuted(mute: Boolean) {
        if (mute == mutedSystem) return
        val am = getSystemService(Context.AUDIO_SERVICE) as AudioManager
        try {
            am.adjustStreamVolume(AudioManager.STREAM_SYSTEM,
                if (mute) AudioManager.ADJUST_MUTE else AudioManager.ADJUST_UNMUTE, 0)
            mutedSystem = mute
        } catch (_: Exception) { /* mode Jangan Ganggu dapat menolak */ }
    }
}
