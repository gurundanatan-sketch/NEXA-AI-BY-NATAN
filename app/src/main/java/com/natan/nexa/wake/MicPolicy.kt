package com.natan.nexa.wake

import android.content.Context
import android.media.AudioDeviceInfo
import android.media.AudioManager
import com.natan.nexa.Prefs
import com.natan.nexa.accessibility.NexaAccessibilityService

/**
 * Berbagi mikrofon dengan TikTok.
 * Soundcard USB (mis. H8 MAX) hanya bisa dipakai SATU aplikasi. Saat TikTok tampil di layar:
 *  - "hp"    (bawaan): Nona mendengar lewat mic bawaan HP, soundcard dibiarkan untuk TikTok
 *  - "lepas"        : Nona berhenti mendengar sama sekali selama TikTok terbuka
 *  - "sama"         : tidak diubah (Nona tetap memakai mic yang sama dengan TikTok)
 */
object MicPolicy {
    private val TIKTOK = listOf("musically", "trill", "ugc.aweme", "tiktok")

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
        tiktokFront() && mode(ctx) == "hp" && externalInput(ctx) && builtinMic(ctx) != null

    /** true = jangan mendengar sama sekali selama TikTok terbuka. */
    fun releaseForTikTok(ctx: Context): Boolean = tiktokFront() && mode(ctx) == "lepas"
}
