package com.natan.nexa.wake

import android.annotation.SuppressLint
import android.content.ContentValues
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import org.json.JSONArray
import org.json.JSONObject
import java.io.ByteArrayOutputStream
import java.io.File
import java.nio.ByteBuffer
import java.nio.ByteOrder
import kotlin.math.abs
import kotlin.math.sqrt

/**
 * Kata panggilan PRIBADI dari rekaman pengguna (untuk nama asisten yang belum punya model terlatih).
 * Pengguna mengucapkan panggilannya 6–10 kali; setiap rekaman diubah menjadi deret "speech embedding".
 * Saat mendengarkan, deret terbaru dibandingkan dengan rekaman (DTW, jarak kosinus) — tanpa internet.
 * Rekaman yang sama juga bisa disimpan ke Download/NonaPanggilan/<kata>/ untuk pelatihan di GitHub.
 */
object PersonalWake {

    private const val SR = 16000
    private const val REC_SEC = 2.0
    private fun dir(ctx: Context) = File(ctx.filesDir, "wake_personal").apply { mkdirs() }
    private fun metaFile(ctx: Context) = File(dir(ctx), "meta.json")

    fun slug(p: String) = p.lowercase().replace(Regex("[^a-z0-9]+"), "_").trim('_')

    // ------------------------------------------------------------------ rekaman
    fun samples(ctx: Context): List<File> = dir(ctx).listFiles { f -> f.name.endsWith(".pcm") }?.sortedBy { it.name } ?: emptyList()

    fun clearSamples(ctx: Context) { samples(ctx).forEach { it.delete() }; metaFile(ctx).delete(); File(dir(ctx), "templates.json").delete() }

    /** Rekam satu contoh 2 detik (dipanggil di thread latar). Mengembalikan puncak suara (0–32767). */
    @SuppressLint("MissingPermission")
    fun recordSample(ctx: Context): Int {
        val n = (SR * REC_SEC).toInt()
        val min = AudioRecord.getMinBufferSize(SR, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
        val rec = AudioRecord(MediaRecorder.AudioSource.VOICE_RECOGNITION, SR, AudioFormat.CHANNEL_IN_MONO,
            AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 8192))
        if (rec.state != AudioRecord.STATE_INITIALIZED) { rec.release(); throw IllegalStateException("mikrofon tidak bisa dibuka") }
        val buf = ShortArray(n)
        rec.startRecording()
        var got = 0
        while (got < n) { val r = rec.read(buf, got, n - got); if (r <= 0) break; got += r }
        rec.stop(); rec.release()
        val peak = buf.maxOf { abs(it.toInt()) }
        val bb = ByteBuffer.allocate(n * 2).order(ByteOrder.LITTLE_ENDIAN)
        buf.forEach { bb.putShort(it) }
        File(dir(ctx), "s${System.currentTimeMillis()}.pcm").writeBytes(bb.array())
        return peak
    }

    private fun readPcm(f: File): ShortArray {
        val bb = ByteBuffer.wrap(f.readBytes()).order(ByteOrder.LITTLE_ENDIAN).asShortBuffer()
        return ShortArray(bb.remaining()).also { bb.get(it) }
    }

    // ------------------------------------------------------------------ template
    /** Ubah rekaman jadi deret embedding bagian ucapan saja. */
    private fun template(engine: WakeEngine, pcm: ShortArray): List<FloatArray> {
        engine.reset()
        val chunk = ShortArray(WakeEngine.CHUNK)
        // 1 detik sunyi dulu supaya penyangga terisi
        repeat(12) { engine.feed(chunk) }
        val energy = mutableListOf<Double>()
        val embs = mutableListOf<FloatArray>()
        var i = 0
        while (i + WakeEngine.CHUNK <= pcm.size) {
            System.arraycopy(pcm, i, chunk, 0, WakeEngine.CHUNK)
            var e = 0.0; for (s in chunk) e += s.toDouble() * s
            energy += sqrt(e / chunk.size)
            engine.feed(chunk)?.let { embs += it }
            i += WakeEngine.CHUNK
        }
        repeat(4) { engine.feed(ShortArray(WakeEngine.CHUNK))?.let { embs += it } }   // ekor ucapan
        val thr = (energy.maxOrNull() ?: 0.0) * 0.15
        val first = energy.indexOfFirst { it > thr }.coerceAtLeast(0)
        val last = energy.indexOfLast { it > thr }.coerceAtLeast(first)
        // embedding ke-k mencakup ±0,76 detik sebelum potongan ke-k → ambil sampai 4 potongan setelah ucapan selesai
        if (embs.size < 2) return emptyList()
        val from = (first + 2).coerceIn(0, embs.size - 1)
        val to = (last + 5).coerceIn(from + 1, embs.size)
        return embs.subList(from, to).toList()
    }

    /** Buat template dari semua rekaman + hitung ambang. Mengembalikan ringkasan untuk dibacakan. */
    fun build(ctx: Context, phrase: String): String {
        val files = samples(ctx)
        if (files.size < 4) return "Rekam minimal 4 contoh dulu (sekarang ${files.size})."
        if (!WakeEngine.available(ctx)) return "Model pendengar belum ada di aplikasi ini. Model dilatih otomatis saat nexa-update — tunggu sampai APK barunya terpasang."
        val engine = WakeEngine(ctx)
        val temps = files.map { template(engine, readPcm(it)) }.filter { it.size >= 3 }
        engine.close()
        if (temps.size < 4) return "Sebagian rekaman terlalu pelan atau kosong. Hapus lalu rekam ulang lebih jelas."
        // jarak antar-rekaman (tinggalkan satu): seberapa mirip ucapanmu sendiri
        val d = mutableListOf<Float>()
        for (a in temps.indices) for (b in temps.indices) if (a != b) d += dtw(temps[a], temps[b])
        val mean = d.average().toFloat()
        val sd = sqrt(d.map { (it - mean) * (it - mean) }.average()).toFloat()
        val thr = (mean + 1.5f * sd).coerceIn(0.08f, 0.6f)
        val arr = JSONArray()
        temps.forEach { t -> arr.put(JSONArray().apply { t.forEach { e -> put(JSONArray(e.map { it.toDouble() })) } }) }
        File(dir(ctx), "templates.json").writeText(JSONObject().put("phrase", phrase).put("threshold", thr.toDouble())
            .put("templates", arr).toString())
        metaFile(ctx).writeText(JSONObject().put("phrase", phrase).put("count", temps.size).toString())
        return "Panggilan pribadi \"$phrase\" siap dari ${temps.size} rekaman."
    }

    fun info(ctx: Context): JSONObject {
        val m = try { JSONObject(metaFile(ctx).readText()) } catch (_: Exception) { JSONObject() }
        return m.put("samples", samples(ctx).size).put("ready", File(dir(ctx), "templates.json").exists())
    }

    class Matcher(val phrase: String, private val temps: List<List<FloatArray>>, val threshold: Float) {
        private val maxLen = temps.maxOf { it.size }
        /** Jarak terkecil (makin kecil makin mirip) dari embedding terakhir ke rekaman. */
        fun distance(embs: ArrayDeque<FloatArray>): Float {
            if (embs.size < maxLen + 2) return Float.MAX_VALUE
            var best = Float.MAX_VALUE
            for (t in temps) {
                // bandingkan dengan jendela terakhir sepanjang template (±25%)
                for (len in intArrayOf((t.size * 0.8).toInt().coerceAtLeast(2), t.size, (t.size * 1.25).toInt())) {
                    if (len > embs.size) continue
                    val w = (embs.size - len until embs.size).map { embs[it] }
                    val dd = dtw(t, w); if (dd < best) best = dd
                }
            }
            return best
        }
    }

    fun matcher(ctx: Context): Matcher? = try {
        val o = JSONObject(File(dir(ctx), "templates.json").readText())
        val a = o.getJSONArray("templates")
        val temps = (0 until a.length()).map { i ->
            val t = a.getJSONArray(i)
            (0 until t.length()).map { j -> val e = t.getJSONArray(j); FloatArray(e.length()) { e.getDouble(it).toFloat() } }
        }
        Matcher(o.optString("phrase"), temps, o.optDouble("threshold", 0.3).toFloat())
    } catch (_: Exception) { null }

    // ------------------------------------------------------------------ DTW (jarak kosinus)
    private fun cos(a: FloatArray, b: FloatArray): Float {
        var d = 0f; var na = 0f; var nb = 0f
        for (i in a.indices) { d += a[i] * b[i]; na += a[i] * a[i]; nb += b[i] * b[i] }
        return 1f - d / (sqrt(na) * sqrt(nb) + 1e-6f)
    }

    fun dtw(a: List<FloatArray>, b: List<FloatArray>): Float {
        val n = a.size; val m = b.size
        val inf = Float.MAX_VALUE / 4
        var prev = FloatArray(m + 1) { inf }; prev[0] = 0f
        var prevLen = IntArray(m + 1)
        for (i in 1..n) {
            val cur = FloatArray(m + 1) { inf }; val curLen = IntArray(m + 1)
            for (j in 1..m) {
                val c = cos(a[i - 1], b[j - 1])
                var best = prev[j - 1]; var bl = prevLen[j - 1]
                if (prev[j] < best) { best = prev[j]; bl = prevLen[j] }
                if (cur[j - 1] < best) { best = cur[j - 1]; bl = curLen[j - 1] }
                cur[j] = best + c; curLen[j] = bl + 1
            }
            prev = cur; prevLen = curLen
        }
        return prev[m] / prevLen[m].coerceAtLeast(1)
    }

    // ------------------------------------------------------------------ simpan untuk pelatihan GitHub
    /** Salin rekaman ke Download/NonaPanggilan/<kata>/ sebagai WAV (untuk perintah nona-latih). */
    fun export(ctx: Context, phrase: String): String {
        val files = samples(ctx)
        if (files.isEmpty()) return "Belum ada rekaman."
        val folder = "NonaPanggilan/${slug(phrase)}"
        var ok = 0
        for (f in files) {
            val pcm = f.readBytes()
            val wav = ByteArrayOutputStream().apply { write(wavHeader(pcm.size)); write(pcm) }.toByteArray()
            val name = "${slug(phrase)}_${f.nameWithoutExtension}.wav"
            try {
                if (Build.VERSION.SDK_INT >= 29) {
                    val v = ContentValues().apply {
                        put(MediaStore.Downloads.DISPLAY_NAME, name)
                        put(MediaStore.Downloads.MIME_TYPE, "audio/wav")
                        put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS + "/" + folder)
                    }
                    val uri = ctx.contentResolver.insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, v) ?: continue
                    ctx.contentResolver.openOutputStream(uri)?.use { it.write(wav) }
                } else {
                    @Suppress("DEPRECATION")
                    val d = File(Environment.getExternalStoragePublicDirectory(Environment.DIRECTORY_DOWNLOADS), folder).apply { mkdirs() }
                    File(d, name).writeBytes(wav)
                }
                ok++
            } catch (_: Exception) { }
        }
        return "$ok rekaman disimpan di Download/$folder. Saat nexa-update berikutnya, rekaman ikut dikirim dan dilatih otomatis."
    }

    private fun wavHeader(dataLen: Int): ByteArray = ByteBuffer.allocate(44).order(ByteOrder.LITTLE_ENDIAN).apply {
        put("RIFF".toByteArray()); putInt(36 + dataLen); put("WAVE".toByteArray())
        put("fmt ".toByteArray()); putInt(16); putShort(1); putShort(1); putInt(SR); putInt(SR * 2); putShort(2); putShort(16)
        put("data".toByteArray()); putInt(dataLen)
    }.array()
}
