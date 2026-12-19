package com.natan.nexa.tiktok

import android.content.Context
import com.natan.nexa.Prefs
import com.natan.nexa.accessibility.NexaAccessibilityService
import com.natan.nexa.agent.AgentRunner
import com.natan.nexa.director.Director
import com.natan.nexa.live.LiveVoiceService
import com.natan.nexa.wake.WakeWordService

/**
 * Pendamping saat live TikTok:
 *  - jendela kecil aksesibilitas agar Nona tetap bisa mendengar panggilan walau TikTok memakai mikrofon
 *  - mode tamu: ada tamu naik → Nona diam otomatis (tanpa kuota), hanya bangun saat dipanggil,
 *    lalu diam lagi bila sudah tidak dibutuhkan
 *  - menyalakan sutradara AI bila diaktifkan
 */
object LiveCompanion {

    /** Jumlah tamu menurut event TikTok (EulerStream). */
    @Volatile private var guestsByEvent = 0
    /** Jumlah tamu menurut sutradara AI (tangkapan layar); -1 = belum tahu. */
    @Volatile private var guestsByVision = -1
    @Volatile var liveConnected = false
        private set

    val guestPresent: Boolean get() = guestsByEvent > 0 || guestsByVision > 0
    /** Jumlah tamu terbaik yang diketahui (event TikTok / layar). */
    val eventGuests: Int get() = maxOf(guestsByEvent, guestsByVision)

    fun onConnected(ctx: Context) {
        liveConnected = true
        val p = Prefs(ctx)
        refreshOverlay(ctx)
        if (p.bool("director_on")) Director.start(ctx)
        // Supaya bisa dipanggil selama live, pastikan pendengar "Nona" menyala bila Live sedang tidak aktif
        if (p.bool("tt_guest_quiet") && p.bool("wake_enabled") && !LiveVoiceService.isActive && !WakeWordService.isRunning) WakeWordService.start(ctx)
    }

    fun onDisconnected(ctx: Context) {
        if (!liveConnected) return
        liveConnected = false
        guestsByEvent = 0; guestsByVision = -1
        NexaAccessibilityService.instance?.hideMicOverlay()
        Director.stop()
    }

    /** Tampilkan / sembunyikan jendela kecil sesuai pengaturan. */
    fun refreshOverlay(ctx: Context) {
        val p = Prefs(ctx)
        val svc = NexaAccessibilityService.instance
        if (svc == null) {
            if (liveConnected && p.bool("tt_keep_mic"))
                AgentRunner.log("Tips live: nyalakan Aksesibilitas Nona supaya Nona tetap bisa dipanggil selama live TikTok.")
            return
        }
        if (liveConnected && p.bool("tt_keep_mic")) svc.showMicOverlay(p.str("tt_overlay_pos")) else svc.hideMicOverlay()
    }

    fun onGuestJoin(ctx: Context, name: String) {
        val was = guestPresent
        guestsByEvent = (guestsByEvent + 1).coerceAtMost(8)
        if (!was) enterGuestMode(ctx, name)
    }

    fun onGuestLeave(ctx: Context) {
        val was = guestPresent
        guestsByEvent = (guestsByEvent - 1).coerceAtLeast(0)
        if (was && !guestPresent) exitGuestMode(ctx)
    }

    /** Dari sutradara AI: jumlah tamu yang terlihat di layar live. */
    fun onVisionGuests(ctx: Context, n: Int) {
        val was = guestPresent
        guestsByVision = n
        if (n == 0) guestsByEvent = 0      // layar tidak menunjukkan tamu → percayai layar
        when {
            !was && guestPresent -> enterGuestMode(ctx, "")
            was && !guestPresent -> exitGuestMode(ctx)
        }
    }

    private fun enterGuestMode(ctx: Context, name: String) {
        val p = Prefs(ctx)
        if (!p.bool("tt_guest_quiet")) return
        val who = if (name.isNotBlank()) "$name naik ke live" else "Ada tamu di live"
        val session = LiveVoiceService.session
        if (session != null) {
            session.quietNow("🤫 $who — Nona diam dulu (tanpa kuota). Panggil \"${p.assistantName}\" kalau butuh.")
        } else {
            AgentRunner.log("🤫 $who — Nona siaga diam. Panggil \"${p.assistantName}\" kalau butuh.")
            if (p.bool("wake_enabled") && !WakeWordService.isRunning) WakeWordService.start(ctx)
        }
    }

    private fun exitGuestMode(ctx: Context) {
        AgentRunner.log("👋 Tamu sudah turun dari live.")
        if (Prefs(ctx).bool("tt_guest_quiet")) TikTokLiveManager.announce(ctx, "Tamu sudah turun.", 2)
    }
}
