package com.natan.nexa.wake

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import com.natan.nexa.Prefs
import com.natan.nexa.accessibility.NexaAccessibilityService

/**
 * Berbagi mikrofon dengan TikTok.
 * Soundcard USB (mis. H8 MAX) hanya bisa dipakai SATU aplikasi. Saat di layar kamera/live TikTok
 * (TikTok tampil + kamera sedang dipakai):
 *  - "hp"    (bawaan): Nona mendengar lewat mic bawaan HP, soundcard dibiarkan untuk TikTok
 *  - "lepas"        : Nona berhenti mendengar sama sekali selama TikTok terbuka
 *  - "sama"         : tidak diubah (Nona tetap memakai mic yang sama dengan TikTok)
 */
object MicPolicy {
    private val TIKTOK = listOf("musically", "trill", "ugc.aweme", "tiktok")

    // Kamera sedang dipakai aplikasi lain (TikTok di layar persiapan live / siaran / rekam video).
    private val busyCams = java.util.Collections.synchronizedSet(mutableSetOf<String>())
    @Volatile private var watching = false
    /** Dipanggil saat kamera mulai/berhenti dipakai (supaya mic langsung pindah). */
    @Volatile var onChange: (() -> Unit)? = null

    fun watchCamera(ctx: Context) {
        if (watching) return
        watching = true
        try {
            val cm = ctx.applicationContext.getSystemService(Context.CAMERA_SERVICE) as android.hardware.camera2.CameraManager
            cm.registerAvailabilityCallback(object : android.hardware.camera2.CameraManager.AvailabilityCallback() {
                override fun onCameraUnavailable(id: String) { busyCams.add(id); onChange?.invoke() }
                override fun onCameraAvailable(id: String) { busyCams.remove(id); onChange?.invoke() }
            }, android.os.Handler(android.os.Looper.getMainLooper()))
        } catch (_: Exception) { watching = false }
    }

    val cameraBusy: Boolean get() = busyCams.isNotEmpty()

    /** Sedang di layar kamera/live TikTok (bukan sekadar menonton video atau membuka profil). */
    fun tiktokLive(): Boolean = tiktokFront() && cameraBusy

    fun tiktokFront(): Boolean {
        val p = NexaAccessibilityService.frontPackage
        return p.isNotBlank() && TIKTOK.any { it in p }
    }

    private fun mode(ctx: Context) = Prefs(ctx).str("tt_mic_mode").ifBlank { "hp" }

    /** Mic luar (USB / headset kabel / Bluetooth) sedang terpasang. */
    fun externalInput(ctx: Context): Boolean {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return am.getDevices(AudioManager.GET_DEVICES_INPUTS).any {
            it.type == AudioDeviceInfo.TYPE_USB_DEVICE || it.type == AudioDeviceInfo.TYPE_USB_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_USB_ACCESSORY || it.type == AudioDeviceInfo.TYPE_WIRED_HEADSET ||
                it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO
        }
    }

    fun builtinMic(ctx: Context): AudioDeviceInfo? {
        val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
        return am.getDevices(AudioManager.GET_DEVICES_INPUTS).firstOrNull { it.type == AudioDeviceInfo.TYPE_BUILTIN_MIC }
    }

    /** true = pakai mic bawaan HP supaya soundcard bebas untuk TikTok. */
    fun shareWithTikTok(ctx: Context): Boolean =
        tiktokLive() && mode(ctx) == "hp" && externalInput(ctx) && builtinMic(ctx) != null

    /**
     * Mic sedang dibutuhkan pihak lain → pendengar panggilan melepas mic:
     *  - keyboard tampil (mengetik dengan TalkBack / dikte suara keyboard)
     *  - aplikasi lain sedang merekam (mis. dikte Google, rekam suara, panggilan)
     */
    fun micWantedByOthers(ctx: Context, own: android.media.AudioRecord?): Boolean {
        if (NexaAccessibilityService.instance?.keyboardOpen() == true) return true
        if (android.os.Build.VERSION.SDK_INT >= 29) try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (own != null) {
                if (own.activeRecordingConfiguration?.isClientSilenced == true) return true
            } else if (am.activeRecordingConfigurations.isNotEmpty()) return true
        } catch (_: Exception) {}
        return false
    }

    /** true = jangan mendengar sama sekali selama TikTok terbuka. */
    fun releaseForTikTok(ctx: Context): Boolean = tiktokLive() && mode(ctx) == "lepas"
}
