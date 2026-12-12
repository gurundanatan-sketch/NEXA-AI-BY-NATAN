package com.natan.nexa.wake

import android.content.Context
import android.util.Base64
import org.json.JSONObject
import org.tensorflow.lite.Interpreter
import java.io.FileInputStream
import java.nio.ByteBuffer
import java.nio.ByteOrder
import java.nio.MappedByteBuffer
import java.nio.channels.FileChannel
import kotlin.math.exp
import kotlin.math.sqrt

/**
 * "Telinga" kata panggilan di HP (tanpa internet, tanpa bip) — sama dengan openWakeWord:
 *   audio 16 kHz → melspectrogram.tflite → embedding_model.tflite (Google speech embedding, 96 angka / 80 ms)
 *   → 16 embedding terakhir → model kata panggilan (MLP hasil pelatihan GitHub) ATAU cocokkan dengan
 *   rekaman pribadi (PersonalWake).
 * Panggil [feed] dengan potongan 1280 sampel (80 ms). Mengembalikan embedding baru (atau null).
 */
class WakeEngine(context: Context) {

    companion object {
        const val CHUNK = 1280
        private const val CTX = 480                    // 3 × 160 sampel konteks melspectrogram
        private const val MEL_WIN = 76

        private fun exists(ctx: Context, p: String) = try { ctx.assets.open(p).close(); true } catch (_: Exception) { false }
        fun available(ctx: Context): Boolean =
            (exists(ctx, "wakeword/melspectrogram.onnx") && exists(ctx, "wakeword/embedding_model.onnx")) ||
                (exists(ctx, "wakeword/melspectrogram.tflite") && exists(ctx, "wakeword/embedding_model.tflite"))

        /** Daftar model kata panggilan yang tertanam (assets/wakeword/index.json). */
        fun models(ctx: Context): List<JSONObject> = try {
            val a = JSONObject(ctx.assets.open("wakeword/index.json").bufferedReader().use { it.readText() }).getJSONArray("models")
            (0 until a.length()).map { a.getJSONObject(it) }
        } catch (_: Exception) { emptyList() }
    }

    /** Penghitung fitur: ONNX Runtime (sama persis dengan pelatihan di GitHub) atau TFLite (cadangan). */
    private interface Feat {
        fun mel(raw: FloatArray): List<FloatArray>          // frame melspectrogram (32 angka)
        fun emb(win: Array<FloatArray>): FloatArray         // 76 × 32 → 96 angka
        fun close()
    }

    private class OnnxFeat(private val ctx: Context) : Feat {
        private val env = ai.onnxruntime.OrtEnvironment.getEnvironment()
        private fun open(path: String) = env.createSession(ctx.assets.open(path).use { it.readBytes() },
            ai.onnxruntime.OrtSession.SessionOptions().apply { setIntraOpNumThreads(1) })
        private val melS = open("wakeword/melspectrogram.onnx")
        private val embS = open("wakeword/embedding_model.onnx")

        private fun frames(v: Any?, out: MutableList<FloatArray>) {
            when (v) {
                is FloatArray -> if (v.size == 32 || v.size == 96) out += v
                is Array<*> -> v.forEach { frames(it, out) }
            }
        }

        override fun mel(raw: FloatArray): List<FloatArray> {
            ai.onnxruntime.OnnxTensor.createTensor(env, java.nio.FloatBuffer.wrap(raw), longArrayOf(1, raw.size.toLong())).use { t ->
                melS.run(mapOf(melS.inputNames.first() to t)).use { r ->
                    val out = mutableListOf<FloatArray>(); frames(r[0].value, out); return out
                }
            }
        }

        override fun emb(win: Array<FloatArray>): FloatArray {
            val buf = java.nio.FloatBuffer.allocate(win.size * 32)
            win.forEach { buf.put(it) }; buf.rewind()
            ai.onnxruntime.OnnxTensor.createTensor(env, buf, longArrayOf(1, win.size.toLong(), 32, 1)).use { t ->
                embS.run(mapOf(embS.inputNames.first() to t)).use { r ->
                    val out = mutableListOf<FloatArray>(); frames(r[0].value, out); return out.first()
                }
            }
        }

        override fun close() { try { melS.close(); embS.close() } catch (_: Exception) {} }
    }

    private inner class TfliteFeat(context: Context) : Feat {
        private val mel: Interpreter
        private val emb: Interpreter
        private val melRank: Int
        private var melOut4: Array<Array<Array<FloatArray>>> = emptyArray()
        private var melOut3: Array<Array<FloatArray>> = emptyArray()

        init {
            // XNNPACK dimatikan: delegasi itu gagal saat ukuran masukan diubah
            mel = try {
                Interpreter(map(context, "wakeword/melspectrogram.tflite"), Interpreter.Options().setNumThreads(1).setUseXNNPACK(false)).also {
                    it.resizeInput(0, intArrayOf(1, CHUNK + CTX)); it.allocateTensors()
                }
            } catch (e: Exception) { throw IllegalStateException("melspectrogram.tflite: ${e.message}") }
            val s = mel.getOutputTensor(0).shape()
            melRank = s.size
            if (melRank == 4) melOut4 = Array(s[0]) { Array(s[1]) { Array(s[2]) { FloatArray(s[3]) } } }
            else melOut3 = Array(s[0]) { Array(s[1]) { FloatArray(s[2]) } }
            emb = try {
                Interpreter(map(context, "wakeword/embedding_model.tflite"), Interpreter.Options().setNumThreads(1).setUseXNNPACK(false))
            } catch (e: Exception) { throw IllegalStateException("embedding_model.tflite: ${e.message}") }
        }

        override fun mel(raw: FloatArray): List<FloatArray> =
            if (melRank == 4) { mel.run(arrayOf(raw), melOut4); melOut4[0][0].toList() }
            else { mel.run(arrayOf(raw), melOut3); melOut3[0].toList() }

        override fun emb(win: Array<FloatArray>): FloatArray {
            val x = Array(1) { Array(win.size) { t -> Array(32) { k -> FloatArray(1) { win[t][k] } } } }
            val out = Array(1) { Array(1) { Array(1) { FloatArray(96) } } }
            emb.run(x, out)
            return out[0][0][0].copyOf()
        }

        override fun close() { try { mel.close(); emb.close() } catch (_: Exception) {} }
    }

    private val feat: Feat
    /** "ONNX" atau "TFLite" — untuk catatan diagnosa. */
    val backend: String
    private val raw = FloatArray(CHUNK + CTX)
    private val melBuf = ArrayDeque<FloatArray>()
    val embeddings = ArrayDeque<FloatArray>()

    init {
        var err = ""
        var f: Feat? = null
        var name = ""
        if (has(context, "wakeword/melspectrogram.onnx") && has(context, "wakeword/embedding_model.onnx")) {
            try { f = OnnxFeat(context); name = "ONNX" } catch (e: Throwable) { err = "ONNX: ${e.message?.take(120)}; " }
        }
        if (f == null) {
            try { f = TfliteFeat(context); name = "TFLite" } catch (e: Throwable) { err += "TFLite: ${e.message?.take(200)}" }
        }
        feat = f ?: throw IllegalStateException(err.ifBlank { "model fitur tidak ada" })
        backend = name
        reset()
    }

    private fun has(ctx: Context, p: String) = try { ctx.assets.open(p).close(); true } catch (_: Exception) { false }

    private fun map(ctx: Context, path: String): MappedByteBuffer {
        val fd = ctx.assets.openFd(path)
        FileInputStream(fd.fileDescriptor).channel.use { ch ->
            return ch.map(FileChannel.MapMode.READ_ONLY, fd.startOffset, fd.declaredLength)
        }
    }

    fun reset() {
        raw.fill(0f); melBuf.clear(); embeddings.clear()
        repeat(MEL_WIN) { melBuf.addLast(FloatArray(32) { 1f }) }     // sama seperti openWakeWord (np.ones)
    }

    fun close() = feat.close()

    /** pcm: 1280 sampel int16. */
    fun feed(pcm: ShortArray): FloatArray? {
        System.arraycopy(raw, CHUNK, raw, 0, CTX)
        for (i in 0 until CHUNK) raw[CTX + i] = pcm[i].toFloat()
        for (f in feat.mel(raw)) {
            melBuf.addLast(FloatArray(32) { f[it] / 10f + 2f })
            if (melBuf.size > 200) melBuf.removeFirst()
        }
        if (melBuf.size < MEL_WIN) return null
        val start = melBuf.size - MEL_WIN
        val e = feat.emb(Array(MEL_WIN) { melBuf[start + it] })
        embeddings.addLast(e)
        if (embeddings.size > 120) embeddings.removeFirst()
        return e
    }

    /** 16 embedding terakhir, rata (16 × 96), atau null bila belum cukup. */
    fun window(): FloatArray? {
        if (embeddings.size < 16) return null
        val out = FloatArray(16 * 96)
        val s = embeddings.size - 16
        for (t in 0 until 16) System.arraycopy(embeddings[s + t], 0, out, t * 96, 96)
        return out
    }
}

/** Model kata panggilan hasil pelatihan (MLP, bobot float32 base64 dari wakeword/train.py). */
class WakeModel(json: JSONObject) {
    val phrase: String = json.optString("phrase")
    val slug: String = json.optString("slug")
    val threshold: Float = json.optDouble("threshold", 0.5).toFloat()

    private sealed class L {
        class Lin(val w: FloatArray, val b: FloatArray, val inN: Int, val outN: Int) : L()
        class Norm(val g: FloatArray, val b: FloatArray, val eps: Float) : L()
        object Relu : L()
        object Sig : L()
    }

    private val layers: List<L> = (0 until json.getJSONArray("layers").length()).mapNotNull { i ->
        val o = json.getJSONArray("layers").getJSONObject(i)
        when (o.getString("t")) {
            "linear" -> L.Lin(f(o.getString("w")), f(o.getString("b")), o.getInt("in"), o.getInt("out"))
            "layernorm" -> L.Norm(f(o.getString("g")), f(o.getString("b")), o.optDouble("eps", 1e-5).toFloat())
            "relu" -> L.Relu
            "sigmoid" -> L.Sig
            else -> null
        }
    }

    private fun f(b64: String): FloatArray {
        val bb = ByteBuffer.wrap(Base64.decode(b64, Base64.DEFAULT)).order(ByteOrder.LITTLE_ENDIAN).asFloatBuffer()
        return FloatArray(bb.remaining()).also { bb.get(it) }
    }

    fun score(x: FloatArray): Float {
        var v = x
        for (l in layers) v = when (l) {
            is L.Lin -> FloatArray(l.outN) { o ->
                var s = l.b[o]; val base = o * l.inN
                for (i in 0 until l.inN) s += l.w[base + i] * v[i]
                s
            }
            is L.Norm -> {
                val m = v.average().toFloat()
                var varr = 0f; for (a in v) varr += (a - m) * (a - m); varr /= v.size
                val d = sqrt(varr + l.eps)
                FloatArray(v.size) { (v[it] - m) / d * l.g[it] + l.b[it] }
            }
            is L.Relu -> FloatArray(v.size) { if (v[it] > 0) v[it] else 0f }
            is L.Sig -> FloatArray(v.size) { (1.0 / (1.0 + exp(-v[it].toDouble()))).toFloat() }
        }
        return v[0]
    }

    companion object {
        fun load(ctx: Context, slug: String): WakeModel? = try {
            WakeModel(JSONObject(ctx.assets.open("wakeword/$slug.json").bufferedReader().use { it.readText() }))
        } catch (_: Exception) { null }
    }
}

/** Memilih pendengar: rekaman pribadi / model terlatih yang cocok dengan nama asisten / null = pengenal Google. */
object WakeChoice {
    fun pick(ctx: Context): Pair<WakeModel?, PersonalWake.Matcher?>? {
        val prefs = com.natan.nexa.Prefs(ctx)
        if (prefs.str("wake_mode") == "google" || !WakeEngine.available(ctx)) return null
        val sel = prefs.str("wake_model").ifBlank { "auto" }
        val personal = PersonalWake.matcher(ctx)
        if (sel == "personal") return personal?.let { null to it }
        if (sel != "auto") return WakeModel.load(ctx, sel)?.let { it to null }
        val name = prefs.assistantName.trim().lowercase()
        if (personal != null && name in personal.phrase.lowercase()) return null to personal
        val m = WakeEngine.models(ctx).firstOrNull {
            val p = it.optString("phrase").lowercase(); p == "halo $name" || p == name || p.endsWith(" $name")
        }
        m?.let { j -> WakeModel.load(ctx, j.optString("slug"))?.let { return it to null } }
        return personal?.let { null to it }
    }

    fun modelThr(m: WakeModel, sens: Int) = m.threshold * floatArrayOf(1.3f, 1.15f, 1f, 0.85f, 0.7f)[sens.coerceIn(1, 5) - 1]
    fun distThr(m: PersonalWake.Matcher, sens: Int) = m.threshold * floatArrayOf(0.75f, 0.88f, 1f, 1.15f, 1.3f)[sens.coerceIn(1, 5) - 1]

    /** Uji pendengar selama [ms] milidetik: skor terbaik + apakah terpanggil (dipanggil di thread latar). */
    @android.annotation.SuppressLint("MissingPermission")
    fun test(ctx: Context, ms: Long): String {
        val pick = pick(ctx) ?: return "Pendengar mandiri belum aktif (belum ada model atau rekaman pribadi). Saat ini memakai pengenal Google."
        val (model, matcher) = pick
        val sens = com.natan.nexa.Prefs(ctx).int("wake_sens")
        val engine = WakeEngine(ctx)
        val min = android.media.AudioRecord.getMinBufferSize(16000, android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT)
        val rec = android.media.AudioRecord(android.media.MediaRecorder.AudioSource.VOICE_RECOGNITION, 16000,
            android.media.AudioFormat.CHANNEL_IN_MONO, android.media.AudioFormat.ENCODING_PCM_16BIT, maxOf(min, WakeEngine.CHUNK * 8))
        if (rec.state != android.media.AudioRecord.STATE_INITIALIZED) { rec.release(); engine.close(); return "Mikrofon tidak bisa dibuka." }
        val buf = ShortArray(WakeEngine.CHUNK)
        var best = if (model != null) 0f else Float.MAX_VALUE
        var hit = false
        val end = System.currentTimeMillis() + ms
        rec.startRecording()
        while (System.currentTimeMillis() < end) {
            var got = 0
            while (got < buf.size) { val r = rec.read(buf, got, buf.size - got); if (r <= 0) break; got += r }
            if (engine.feed(buf) == null) continue
            if (model != null) {
                val w = engine.window() ?: continue
                val s = model.score(w); if (s > best) best = s
                if (s >= modelThr(model, sens)) hit = true
            } else {
                val d = matcher!!.distance(engine.embeddings); if (d < best) best = d
                if (d <= distThr(matcher, sens)) hit = true
            }
        }
        rec.stop(); rec.release(); engine.close()
        val label = model?.phrase ?: matcher?.phrase
        return if (model != null)
            (if (hit) "✅ Terpanggil! " else "❌ Belum terpanggil. ") + "\"$label\": skor tertinggi ${"%.2f".format(best)}, perlu ${"%.2f".format(modelThr(model, sens))}."
        else (if (hit) "✅ Terpanggil! " else "❌ Belum terpanggil. ") +
            "\"$label\": jarak terdekat ${if (best == Float.MAX_VALUE) "-" else "%.2f".format(best)}, perlu ≤ ${"%.2f".format(distThr(matcher!!, sens))}."
    }
}
