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

    // ---------------------------------------------------------------- suara TalkBack
    // TalkBack (dan suara aksesibilitas lain) diputar dengan penggunaan audio USAGE_ASSISTANCE_ACCESSIBILITY.
    // Selama TalkBack bicara (+ sedikit jeda), Nona tidak mendengarkan supaya tidak bangun / menjawab suara TalkBack.
    @Volatile private var a11yActive = false
    @Volatile private var a11yLastMs = 0L
    @Volatile private var pbWatching = false

    private fun isA11y(c: android.media.AudioPlaybackConfiguration) =
        c.audioAttributes.usage == android.media.AudioAttributes.USAGE_ASSISTANCE_ACCESSIBILITY

    fun watchSpeech(ctx: Context) {
        if (pbWatching) return
        pbWatching = true
        try {
            val am = ctx.applicationContext.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            am.registerAudioPlaybackCallback(object : AudioManager.AudioPlaybackCallback() {
                override fun onPlaybackConfigChanged(configs: MutableList<android.media.AudioPlaybackConfiguration>) {
                    val on = configs.any { isA11y(it) }
                    if (on || a11yActive) a11yLastMs = System.currentTimeMillis()
                    a11yActive = on
                }
            }, android.os.Handler(android.os.Looper.getMainLooper()))
        } catch (_: Exception) { pbWatching = false }
    }

    /** TalkBack sedang bicara, atau baru selesai kurang dari [tailMs] yang lalu. */
    fun a11ySpeaking(ctx: Context, tailMs: Long = 900): Boolean {
        watchSpeech(ctx)
        if (!a11yActive) try {
            val am = ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager
            if (am.activePlaybackConfigurations.any { isA11y(it) }) { a11yActive = true; a11yLastMs = System.currentTimeMillis() }
        } catch (_: Exception) {}
        return a11yActive || System.currentTimeMillis() - a11yLastMs < tailMs
    }

    /** Headset/earphone/soundcard terpasang → suara TalkBack hanya di telinga, tidak masuk ke mic. */
    fun headsetConnected(ctx: Context): Boolean = try {
        val types = setOf(android.media.AudioDeviceInfo.TYPE_WIRED_HEADPHONES, android.media.AudioDeviceInfo.TYPE_WIRED_HEADSET,
            android.media.AudioDeviceInfo.TYPE_USB_HEADSET, android.media.AudioDeviceInfo.TYPE_USB_DEVICE,
            android.media.AudioDeviceInfo.TYPE_BLUETOOTH_A2DP, android.media.AudioDeviceInfo.TYPE_BLUETOOTH_SCO,
            26 /* BLE headset */, 23 /* alat bantu dengar */, android.media.AudioDeviceInfo.TYPE_LINE_ANALOG,
            android.media.AudioDeviceInfo.TYPE_USB_ACCESSORY)
        (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager)
            .getDevices(AudioManager.GET_DEVICES_OUTPUTS).any { it.type in types }
    } catch (_: Exception) { false }

    /**
     * Tanpa headset (TalkBack lewat speaker): selama TalkBack bicara, hanya suara yang jelas LEBIH KERAS daripada
     * gema TalkBack (kamu bicara di dekat HP) yang diteruskan ke Nona.
     */
    class TalkbackGate {
        private var floor = -1.0
        private var frames = 0
        private var openUntil = 0L
        fun reset() { floor = -1.0; frames = 0; openUntil = 0L }
        fun pass(rms: Double, now: Long): Boolean {
            frames++
            if (floor < 0) floor = rms
            val loud = frames > 2 && rms > maxOf(floor * 1.8, 400.0)
            if (loud) openUntil = now + 900
            else floor = if (rms < floor) floor * 0.7 + rms * 0.3 else floor * 0.97 + rms * 0.03
            return now < openUntil
        }
    }

    /**
     * TalkBack memantau rekaman bertipe MIC / VOICE_RECOGNITION: selama ada, ia mendiamkan pembacaan otomatis
     * (ketikan, aplikasi berikutnya, pengumuman). Saat TalkBack menyala, Nona merekam dengan tipe lain.
     */
    fun talkbackOn(ctx: Context): Boolean =
        (ctx.getSystemService(Context.ACCESSIBILITY_SERVICE) as android.view.accessibility.AccessibilityManager).isTouchExplorationEnabled

    fun quietSource(): Int = if (android.os.Build.VERSION.SDK_INT >= 29) android.media.MediaRecorder.AudioSource.VOICE_PERFORMANCE
        else android.media.MediaRecorder.AudioSource.UNPROCESSED

    /** Ada aplikasi lain yang sedang merekam (mis. dikte suara keyboard)? */
    fun otherRecording(ctx: Context, ownSession: Int): Boolean = try {
        (ctx.getSystemService(Context.AUDIO_SERVICE) as AudioManager).activeRecordingConfigurations
            .any { it.clientAudioSessionId != ownSession }
    } catch (_: Exception) { false }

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
                if (talkbackOn(ctx) && otherRecording(ctx, own.audioSessionId)) return true
            } else if (am.activeRecordingConfigurations.isNotEmpty()) return true
        } catch (_: Exception) {}
        return false
    }

    /** true = jangan mendengar sama sekali selama TikTok terbuka. */
    fun releaseForTikTok(ctx: Context): Boolean = tiktokLive() && mode(ctx) == "lepas"
}
