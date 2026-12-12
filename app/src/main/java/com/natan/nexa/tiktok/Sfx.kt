package com.natan.nexa.tiktok

import android.content.Context
import android.media.MediaPlayer
import com.natan.nexa.voice.Http
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import kotlin.coroutines.resume

/** Pemutar sound effect TikTok (MP3 dari katalog myinstants, disimpan sementara di HP). */
object Sfx {
    @Volatile private var player: MediaPlayer? = null

    /** Nilai pengaturan {"n":"nama","u":"url"} → url (kosong bila belum dipilih). */
    fun url(spec: String): String = try { JSONObject(spec).optString("u") } catch (_: Exception) { "" }

    private fun file(ctx: Context, url: String): File {
        val dir = File(ctx.cacheDir, "sfx").apply { mkdirs() }
        val h = MessageDigest.getInstance("MD5").digest(url.toByteArray()).joinToString("") { "%02x".format(it) }
        return File(dir, "$h.mp3")
    }

    /** Putar sampai selesai (maksimal maxSec detik). */
    suspend fun play(ctx: Context, url: String, volume: Int, maxSec: Int) {
        if (url.isBlank()) return
        val f = file(ctx, url)
        withContext(Dispatchers.IO) {
            if (!f.exists() || f.length() < 200) f.writeBytes(Http.get(url, mapOf("User-Agent" to "Mozilla/5.0 NONA-AI"), 30_000))
        }
        val vol = (volume.coerceIn(0, 100) / 100f)
        withContext(Dispatchers.Main) {
            stop()
            withTimeoutOrNull(maxSec.coerceIn(1, 30) * 1000L) {
                suspendCancellableCoroutine<Unit> { cont ->
                    val mp = MediaPlayer()
                    player = mp
                    try {
                        mp.setDataSource(f.absolutePath)
                        mp.setVolume(vol, vol)
                        mp.setOnCompletionListener { if (cont.isActive) cont.resume(Unit) }
                        mp.setOnErrorListener { _, _, _ -> f.delete(); if (cont.isActive) cont.resume(Unit); true }
                        mp.prepare()
                        mp.start()
                    } catch (e: Exception) {
                        f.delete(); if (cont.isActive) cont.resume(Unit)
                    }
                    cont.invokeOnCancellation { }
                }
            }
            stop()
        }
    }

    fun stop() {
        try { player?.stop() } catch (_: Exception) {}
        player?.release(); player = null
    }
}
