package com.natan.nexa.director

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Rect
import android.os.Build
import android.os.VibrationEffect
import android.os.Vibrator
import android.util.Base64
import com.google.android.gms.tasks.Tasks
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import com.natan.nexa.Prefs
import com.natan.nexa.accessibility.NexaAccessibilityService
import com.natan.nexa.agent.AgentRunner
import com.natan.nexa.tiktok.LiveCompanion
import com.natan.nexa.tiktok.TikTokLiveManager
import com.natan.nexa.voice.Http
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.util.concurrent.TimeUnit
import kotlin.math.abs

/**
 * SUTRADARA AI untuk live TikTok.
 * Melihat layar lewat tangkapan layar layanan aksesibilitas (Android 11+), lalu:
 *  - memandu posisi kamu di kamera (deteksi wajah di HP, tanpa kuota): kiri/kanan, atas/bawah, dekat/jauh,
 *    miring, menoleh, terlalu gelap/terang
 *  - tamu buka kamera atau tidak: dideteksi di HP (wajah yang bergerak = kamera menyala, foto profil diam = mati)
 *  - merokok / vape: HP mencari tanda (gerakan tangan/benda di sekitar mulut); HANYA bila mencurigakan,
 *    atau jumlah tamu berkamera berubah, atau pemeriksaan rutin (director_sweep_min), gambar dikirim ke Gemini
 *    untuk dipastikan + nama tamu → hemat kuota
 *  - mengingatkan lagi tamu yang belum membuka kamera (tanpa kuota)
 * Hanya bekerja saat aplikasi TikTok tampil di layar.
 */
object Director {

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private var job: Job? = null
    @Volatile var running = false
        private set

    private const val API = "https://generativelanguage.googleapis.com/v1beta"
    private val TIKTOK = listOf("musically", "trill", "ugc.aweme", "tiktok")

    private val faces by lazy {
        FaceDetection.getClient(FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setMinFaceSize(0.08f)
            .build())
    }

    // ------------------------------------------------------------------ status
    private var told = mutableSetOf<String>()            // pesan sekali saja (mis. "butuh Android 11")
    private var pendingKey = ""                          // saran yang baru terlihat 1x (perlu 2x berturut-turut)
    private var spokenKey = ""                           // saran terakhir yang diucapkan
    private var spokenAt = 0L
    private var lastVision = 0L
    private var visionBackoff = 1
    private var smokeSuspect = 0L
    // Analisis di HP (tanpa kuota): gerakan antar-tangkapan layar
    private var prevGray: IntArray? = null
    private var prevGW = 0; private var prevGH = 0
    private val liveHist = ArrayDeque<Int>()               // jumlah wajah tamu yang bergerak (3 putaran terakhir)
    private var confirmedLive = -1                         // jumlah tamu berkamera saat terakhir dipastikan Gemini
    private var lastSuspect = 0L
    private var suspectCount = 0; private var suspectHour = 0L
    private var localOff = 0; private var localOffAt = 0L  // cadangan tanpa Gemini: jumlah tamu tanpa kamera
    private var lastSweep = 0L

    private data class Guest(var camera: Boolean, val firstSeen: Long, var lastRemind: Long, var lastSmoke: Long = 0, var seen: Long, var label: String = "")
    private val guests = mutableMapOf<String, Guest>()

    fun start(ctx: Context) {
        if (running) return
        running = true
        val app = ctx.applicationContext
        told.clear(); guests.clear(); spokenKey = ""; pendingKey = ""
        prevGray = null; liveHist.clear(); confirmedLive = -1; localOff = 0
        AgentRunner.log("🎬 Sutradara AI aktif — memantau saat TikTok tampil di layar.")
        job = scope.launch {
            while (isActive && running) {
                try { tick(app) } catch (e: Exception) { AgentRunner.log("Sutradara: ${e.message?.take(80)}") }
                delay(3000)
            }
        }
    }

    fun stop() {
        if (!running) return
        running = false
        job?.cancel(); job = null
        guests.clear()
        AgentRunner.log("🎬 Sutradara AI berhenti.")
    }

    private fun once(key: String, ctx: Context, text: String, speak: Boolean = true) {
        if (!told.add(key)) return
        AgentRunner.log("🎬 $text")
        if (speak) say(ctx, text, 4)
    }

    private fun say(ctx: Context, text: String, priority: Int) = TikTokLiveManager.announce(ctx, text, priority)

    // ------------------------------------------------------------------ satu putaran
    private suspend fun tick(ctx: Context) {
        val p = Prefs(ctx)
        val svc = NexaAccessibilityService.instance
        if (svc == null) { once("noacc", ctx, "Sutradara AI butuh Aksesibilitas Nexa menyala."); return }
        if (Build.VERSION.SDK_INT < 30) { once("sdk", ctx, "Sutradara AI butuh Android 11 atau lebih baru."); return }
        val pkg = svc.foregroundPackage()
        if (TIKTOK.none { it in pkg }) return
        val shot = svc.screenshot()
        if (shot == null) { once("noshot", ctx, "Sutradara AI belum bisa melihat layar. Matikan lalu nyalakan lagi Aksesibilitas Nexa."); return }
        val img = scaled(shot, 480); if (img !== shot) shot.recycle()
        if (isBlack(img)) { once("black", ctx, "TikTok menutup tangkapan layar, jadi sutradara tidak bisa melihat kamera."); img.recycle(); return }

        val list = detectFaces(img)
        val gray = grayOf(img)
        if (p.bool("director_framing") && !LiveCompanion.guestPresent && list != null) framing(ctx, img, list)

        val now = System.currentTimeMillis()
        val wantGuests = p.bool("director_guest_cam") || p.bool("director_smoke")
        if (wantGuests && list != null) {
            // --- di HP: wajah tamu yang BERGERAK = kamera menyala; foto profil diam = kamera mati
            val h = img.height.toFloat(); val w = img.width.toFloat()
            val big = list.filter { it.boundingBox.height() > h * 0.04f }.sortedByDescending { it.boundingBox.height() }
            val guestFaces = if (big.size > 1 || LiveCompanion.guestPresent) big.drop(1) else emptyList()  // terbesar = kamu
            var moving = 0
            var suspect = false
            if (prevGray != null && prevGW == gray.second && prevGH == gray.third) for (f in guestFaces) {
                val r = f.boundingBox
                val face = motion(gray, r.left / w, r.top / h, r.right / w, r.bottom / h)
                if (face > 3.5) moving++
                // tangan / benda bergerak di sekitar mulut & dagu (calon merokok) → pastikan dengan Gemini
                val fw = r.width() / w; val fh = r.height() / h
                val mouth = motion(gray, r.left / w - fw * 0.4f, r.bottom / h - fh * 0.15f, r.right / w + fw * 0.4f, r.bottom / h + fh * 0.6f)
                if (mouth > 12 && mouth > face * 1.8) suspect = true
            }
            liveHist.addLast(moving); while (liveHist.size > 3) liveHist.removeFirst()
            val liveNow = liveHist.sorted()[liveHist.size / 2]

            if (now - suspectHour > 3_600_000) { suspectHour = now; suspectCount = 0 }
            val reason = when {
                p.bool("director_smoke") && suspect && now - lastSuspect > 20_000 && suspectCount < 40 -> {
                    lastSuspect = now; suspectCount++; "curiga"
                }
                p.bool("director_smoke") && now - smokeSuspect < 60_000 && now - lastVision > 10_000 -> "pantau"   // baru saja merokok
                liveHist.size >= 3 && liveNow != confirmedLive && now - lastVision > 20_000 -> "berubah"
                (LiveCompanion.guestPresent || guests.isNotEmpty()) && p.int("director_sweep_min") > 0 &&
                    now - lastSweep > p.int("director_sweep_min") * 60_000L -> { lastSweep = now; "rutin" }
                else -> ""
            }
            if (reason.isNotEmpty() && now - lastVision >= 8_000L * visionBackoff) {
                lastVision = now
                val r = vision(ctx, img)
                confirmedLive = liveNow
                if (r != null) handleGuests(ctx, p, r) else localGuests(ctx, p, liveNow, now)                 // tanpa Gemini: perkiraan di HP
            } else if (guests.isEmpty()) localGuests(ctx, p, liveNow, now)
            remind(ctx, p, now)
        }
        prevGray = gray.first; prevGW = gray.second; prevGH = gray.third
        img.recycle()
    }

    /** Cadangan tanpa Gemini: bandingkan jumlah tamu (event TikTok) dengan wajah tamu yang bergerak. */
    private fun localGuests(ctx: Context, p: Prefs, liveNow: Int, now: Long) {
        if (!p.bool("director_guest_cam") || liveHist.size < 3) return
        val off = (LiveCompanion.eventGuests - liveNow).coerceAtLeast(0)
        if (off != localOff) {
            if (off > localOff) say(ctx, if (off == 1) "Ada tamu yang tidak membuka kamera." else "Ada $off tamu yang tidak membuka kamera.", 6)
            else if (localOff > 0 && off == 0 && LiveCompanion.eventGuests > 0) say(ctx, "Semua tamu sudah membuka kamera.", 5)
            localOff = off; localOffAt = now
        }
        val remindMs = p.int("director_cam_remind_min") * 60_000L
        if (off > 0 && remindMs > 0 && now - localOffAt >= remindMs) {
            localOffAt = now
            say(ctx, "Pengingat: masih ada $off tamu yang belum membuka kamera.", 5)
        }
    }

    /** Pengingat tamu yang belum membuka kamera (dari data terakhir, tanpa kuota). */
    private fun remind(ctx: Context, p: Prefs, now: Long) {
        val remindMs = p.int("director_cam_remind_min") * 60_000L
        if (!p.bool("director_guest_cam") || remindMs <= 0) return
        for ((k, g) in guests) if (!g.camera && now - g.lastRemind >= remindMs) {
            g.lastRemind = now
            say(ctx, "Pengingat: tamu ${g.label.ifBlank { k }} masih belum membuka kamera.", 5)
        }
    }

    private fun detectFaces(img: Bitmap): List<Face>? =
        try { Tasks.await(faces.process(InputImage.fromBitmap(img, 0)), 4, TimeUnit.SECONDS) } catch (e: Exception) { null }

    /** Gambar abu-abu kecil (lebar 120) untuk menghitung gerakan. */
    private fun grayOf(img: Bitmap): Triple<IntArray, Int, Int> {
        val gw = 120; val gh = (img.height * gw / img.width.toFloat()).toInt().coerceAtLeast(1)
        val small = Bitmap.createScaledBitmap(img, gw, gh, true)
        val px = IntArray(gw * gh); small.getPixels(px, 0, gw, 0, 0, gw, gh)
        if (small !== img) small.recycle()
        for (i in px.indices) { val c = px[i]; px[i] = ((c shr 16 and 255) * 30 + (c shr 8 and 255) * 59 + (c and 255) * 11) / 100 }
        return Triple(px, gw, gh)
    }

    /** Rata-rata perubahan terang (0–255) di kotak ternormalisasi antara tangkapan sekarang & sebelumnya. */
    private fun motion(g: Triple<IntArray, Int, Int>, l: Float, t: Float, r: Float, b: Float): Double {
        val prev = prevGray ?: return 0.0
        val (cur, gw, gh) = g
        val x0 = (l * gw).toInt().coerceIn(0, gw - 1); val x1 = (r * gw).toInt().coerceIn(x0 + 1, gw)
        val y0 = (t * gh).toInt().coerceIn(0, gh - 1); val y1 = (b * gh).toInt().coerceIn(y0 + 1, gh)
        var sum = 0L; var n = 0
        for (y in y0 until y1) for (x in x0 until x1) { val i = y * gw + x; sum += abs(cur[i] - prev[i]); n++ }
        return if (n == 0) 0.0 else sum.toDouble() / n
    }

    // ------------------------------------------------------------------ posisi kamu (di HP, tanpa kuota)
    private fun framing(ctx: Context, img: Bitmap, list: List<Face>) {
        val advice = frameAdvice(img, list)
        val key = advice.joinToString("|")
        if (key != pendingKey) { pendingKey = key; return }          // tunggu sama 2x berturut-turut
        val now = System.currentTimeMillis()
        if (advice.isEmpty()) {
            if (spokenKey.isNotEmpty()) { spokenKey = ""; say(ctx, "Posisi kamera sudah pas.", 3) }
            return
        }
        if (key != spokenKey || now - spokenAt > 30_000) {
            spokenKey = key; spokenAt = now
            say(ctx, advice.take(2).joinToString(" "), 3)
        }
    }

    /** Daftar saran posisi; kosong = sudah pas. */
    private fun frameAdvice(img: Bitmap, list: List<Face>): List<String> {
        val w = img.width.toFloat(); val h = img.height.toFloat()
        val f: Face = list.filter { it.boundingBox.height() > h * 0.05f }.maxByOrNull { it.boundingBox.height() }
            ?: return listOf("Wajahmu tidak terlihat di kamera.")
        val b = f.boundingBox
        val cx = b.exactCenterX() / w; val cy = b.exactCenterY() / h; val fh = b.height() / h
        val out = mutableListOf<String>()
        // Kamera depan seperti cermin: wajah di kiri layar → geser badan ke kanan
        when {
            cx < 0.33f -> out += "Kamu terlalu ke kiri layar, geser badan sedikit ke kanan."
            cx > 0.67f -> out += "Kamu terlalu ke kanan layar, geser badan sedikit ke kiri."
        }
        when {
            fh > 0.42f -> out += "Terlalu dekat dengan kamera, mundur sedikit."
            fh < 0.10f -> out += "Terlalu jauh dari kamera, maju sedikit."
        }
        when {
            cy < 0.20f -> out += "Wajahmu terlalu ke atas layar, naikkan sedikit posisi HP."
            cy > 0.58f -> out += "Wajahmu terlalu ke bawah layar, turunkan sedikit posisi HP."
        }
        if (abs(f.headEulerAngleZ) > 15f) out += "Kepala atau HP agak miring, luruskan sedikit."
        if (abs(f.headEulerAngleY) > 30f) out += "Wajahmu menoleh, hadapkan ke kamera."
        val light = luma(img, b)
        when {
            light < 55 -> out += "Wajahmu terlalu gelap, tambah cahaya dari depan."
            light > 225 -> out += "Wajahmu terlalu terang, kurangi cahaya."
        }
        return out
    }

    // ------------------------------------------------------------------ tamu (Gemini)
    private val PROMPT = """
        Ini tangkapan layar HP host TikTok (tunanetra) yang sedang live atau bersiap live.
        Lihat HANYA video kamera orang; abaikan komentar, tombol, hadiah, dan teks lain.
        Host = video paling besar / pemilik HP. Tamu = kotak video lain (orang yang naik ke live / co-host).
        Jawab JSON:
        {"layar_live": true bila ini layar kamera/live TikTok,
         "host_saran": "saran posisi singkat untuk host (maks 1 kalimat), kosong bila sudah pas atau tidak terlihat",
         "tamu": [{"posisi": "mis. kanan atas / kiri bawah", "nama": "nama yang tertulis di kotak tamu, kosong bila tidak ada",
                   "kamera": true bila video orang/wajah benar-benar terlihat, false bila hanya foto profil/avatar/ikon/layar gelap,
                   "merokok": true HANYA bila jelas terlihat rokok, vape, atau asap rokok di tangan/mulut,
                   "keyakinan_merokok": angka 0 sampai 1}]}
        Jangan mengarang. Bila tidak ada tamu, "tamu": [].
    """.trimIndent()

    private suspend fun vision(ctx: Context, img: Bitmap): JSONObject? = withContext(Dispatchers.IO) {
        val p = Prefs(ctx)
        val key = p.geminiApiKey
        if (key.isBlank()) { once("nokey", ctx, "Sutradara AI butuh Gemini API key untuk memeriksa tamu."); return@withContext null }
        val small = scaled(img, 512)
        val jpg = ByteArrayOutputStream().also { small.compress(Bitmap.CompressFormat.JPEG, 70, it) }.toByteArray()
        if (small !== img) small.recycle()
        val body = JSONObject()
            .put("contents", JSONArray().put(JSONObject().put("role", "user").put("parts", JSONArray()
                .put(JSONObject().put("inlineData", JSONObject().put("mimeType", "image/jpeg")
                    .put("data", Base64.encodeToString(jpg, Base64.NO_WRAP))))
                .put(JSONObject().put("text", PROMPT)))))
            .put("generationConfig", JSONObject().put("responseMimeType", "application/json").put("temperature", 0.1))
        for (model in listOf("gemini-2.5-flash-lite", "gemini-2.5-flash", p.agentModel).distinct()) {
            try {
                val r = JSONObject(String(Http.post("$API/models/$model:generateContent", body, mapOf("x-goog-api-key" to key), 30_000)))
                val txt = r.optJSONArray("candidates")?.optJSONObject(0)?.optJSONObject("content")?.optJSONArray("parts")
                    ?.optJSONObject(0)?.optString("text").orEmpty()
                visionBackoff = 1
                return@withContext JSONObject(txt.substring(txt.indexOf('{').coerceAtLeast(0)))
            } catch (e: Exception) {
                val m = e.message.orEmpty()
                if ("429" in m || "quota" in m.lowercase() || "RESOURCE_EXHAUSTED" in m) { visionBackoff = 3; continue }
                if ("404" in m) continue
                return@withContext null
            }
        }
        once("quota", ctx, "Kuota Gemini untuk memeriksa tamu sedang habis, pemeriksaan tamu diperlambat.", speak = false)
        null
    }

    private fun label(name: String, pos: String) = when {
        name.isNotBlank() && pos.isNotBlank() -> "$name di $pos"
        name.isNotBlank() -> name
        pos.isNotBlank() -> "di $pos"
        else -> "baru"
    }

    private fun handleGuests(ctx: Context, p: Prefs, r: JSONObject) {
        if (!r.optBoolean("layar_live", true)) return
        val now = System.currentTimeMillis()
        val arr = r.optJSONArray("tamu") ?: JSONArray()
        val seenKeys = mutableSetOf<String>()
        for (i in 0 until arr.length()) {
            val t = arr.optJSONObject(i) ?: continue
            val name = t.optString("nama").trim(); val pos = t.optString("posisi").trim()
            val k = name.lowercase().ifBlank { pos.lowercase() }.ifBlank { "tamu$i" }
            seenKeys += k
            val cam = t.optBoolean("kamera", true)
            val who = label(name, pos)
            val g = guests[k]
            if (g == null) {
                guests[k] = Guest(cam, now, now, seen = now, label = who)
                if (p.bool("director_guest_cam"))
                    say(ctx, if (cam) "Tamu $who membuka kamera." else "Tamu $who tidak membuka kamera.", 6)
            } else {
                g.seen = now
                if (p.bool("director_guest_cam") && g.camera != cam) {
                    say(ctx, if (cam) "Tamu $who sudah membuka kamera." else "Tamu $who menutup kameranya.", 6)
                    g.lastRemind = now
                }
                g.camera = cam; g.label = who
            }
            val smoke = t.optBoolean("merokok") && t.optDouble("keyakinan_merokok", 0.0) >= 0.6
            if (p.bool("director_smoke") && smoke) {
                smokeSuspect = now
                val gg = guests[k]!!
                if (now - gg.lastSmoke > 30_000) {
                    gg.lastSmoke = now
                    AgentRunner.log("🚭 Tamu $who terlihat merokok!")
                    say(ctx, "Peringatan! Tamu $who terlihat merokok. Turunkan tamu itu sekarang supaya live tidak kena pelanggaran.", 9)
                    if (p.bool("director_vibrate")) vibrate(ctx)
                }
            }
        }
        // Tamu yang tidak terlihat lagi di pemeriksaan ini dianggap turun
        guests.entries.removeAll { (k, _) -> k !in seenKeys }
        LiveCompanion.onVisionGuests(ctx, arr.length())
        r.optString("host_saran").takeIf { it.isNotBlank() && arr.length() > 0 && p.bool("director_framing") }?.let {
            if (it != spokenKey && now - spokenAt > 60_000) { spokenKey = it; spokenAt = now; say(ctx, it, 3) }
        }
    }

    // ------------------------------------------------------------------ cek sekarang (perintah suara / tombol)
    suspend fun checkNow(ctx: Context, speak: Boolean): String {
        val svc = NexaAccessibilityService.instance ?: return "Aksesibilitas Nexa belum menyala, jadi aku belum bisa melihat layar."
        if (Build.VERSION.SDK_INT < 30) return "Fitur ini butuh Android 11 atau lebih baru."
        val shot = svc.screenshot() ?: return "Aku belum bisa mengambil tangkapan layar. Coba matikan lalu nyalakan lagi Aksesibilitas Nexa."
        val img = scaled(shot, 480); if (img !== shot) shot.recycle()
        if (isBlack(img)) { img.recycle(); return "Layarnya gelap atau ditutup aplikasi, jadi kamera tidak terlihat." }
        val parts = mutableListOf<String>()
        detectFaces(img)?.let { frameAdvice(img, it) }?.let { advice ->
            parts += if (advice.isEmpty()) "Posisi kamu di kamera sudah pas." else advice.take(3).joinToString(" ")
        }
        vision(ctx, img)?.let { r ->
            val arr = r.optJSONArray("tamu") ?: JSONArray()
            if (arr.length() == 0) parts += "Tidak ada tamu di layar."
            for (i in 0 until arr.length()) {
                val t = arr.optJSONObject(i) ?: continue
                val who = label(t.optString("nama").trim(), t.optString("posisi").trim())
                var s = "Tamu $who " + (if (t.optBoolean("kamera", true)) "membuka kamera" else "tidak membuka kamera")
                if (t.optBoolean("merokok") && t.optDouble("keyakinan_merokok", 0.0) >= 0.6) s += ", dan terlihat merokok"
                parts += "$s."
            }
        }
        img.recycle()
        val text = parts.joinToString(" ")
        if (speak) say(ctx, text, 6)
        return text
    }

    // ------------------------------------------------------------------ bantu
    private fun scaled(b: Bitmap, maxW: Int): Bitmap =
        if (b.width <= maxW) b else Bitmap.createScaledBitmap(b, maxW, (b.height * maxW / b.width.toFloat()).toInt().coerceAtLeast(1), true)

    private fun isBlack(b: Bitmap): Boolean {
        var sum = 0L; var n = 0
        for (y in 0 until b.height step 24) for (x in 0 until b.width step 24) {
            val c = b.getPixel(x, y); sum += ((c shr 16 and 255) + (c shr 8 and 255) + (c and 255)) / 3; n++
        }
        return n > 0 && sum / n < 8
    }

    private fun luma(b: Bitmap, r: Rect): Int {
        val x0 = r.left.coerceIn(0, b.width - 1); val x1 = r.right.coerceIn(x0 + 1, b.width)
        val y0 = r.top.coerceIn(0, b.height - 1); val y1 = r.bottom.coerceIn(y0 + 1, b.height)
        var sum = 0L; var n = 0
        val sx = ((x1 - x0) / 12).coerceAtLeast(1); val sy = ((y1 - y0) / 12).coerceAtLeast(1)
        for (y in y0 until y1 step sy) for (x in x0 until x1 step sx) {
            val c = b.getPixel(x, y); sum += (0.299 * (c shr 16 and 255) + 0.587 * (c shr 8 and 255) + 0.114 * (c and 255)).toLong(); n++
        }
        return if (n == 0) 128 else (sum / n).toInt()
    }

    @Suppress("DEPRECATION")
    private fun vibrate(ctx: Context) = try {
        val v = ctx.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
        v.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 400, 150, 400, 150, 700), -1))
    } catch (_: Exception) { }
}
