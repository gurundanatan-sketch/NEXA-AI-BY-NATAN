package com.natan.nexa.ui

import android.Manifest
import android.content.ComponentName
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import android.speech.RecognizerIntent
import android.webkit.JavascriptInterface
import androidx.core.content.ContextCompat
import com.natan.nexa.MainActivity
import com.natan.nexa.Prefs
import com.natan.nexa.accessibility.NexaAccessibilityService
import com.natan.nexa.agent.AgentRunner
import com.natan.nexa.agent.SystemActions
import com.natan.nexa.live.LiveVoiceService
import com.natan.nexa.media.MediaClient
import com.natan.nexa.notify.NexaNotificationListener
import com.natan.nexa.tiktok.TikTokLiveManager
import com.natan.nexa.cloud.Fire
import com.natan.nexa.cloud.MyInstants
import com.natan.nexa.tiktok.Sfx
import androidx.credentials.CredentialManager
import androidx.credentials.CustomCredential
import androidx.credentials.GetCredentialRequest
import androidx.credentials.exceptions.GetCredentialCancellationException
import androidx.credentials.exceptions.GetCredentialException
import androidx.credentials.exceptions.NoCredentialException
import com.google.android.libraries.identity.googleid.GetSignInWithGoogleOption
import com.google.android.libraries.identity.googleid.GoogleIdTokenCredential
import com.natan.nexa.voice.Http
import com.natan.nexa.voice.VoiceOutput
import com.natan.nexa.wake.WakeWordService
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Jembatan JavaScript ⇄ Kotlin. Di JS dipanggil sebagai window.Android.namaFungsi(...).
 * Fungsi yang lama (gambar, upload, dll.) mengirim hasilnya lewat event NEXA.onEvent.
 */
class NexaBridge(private val act: MainActivity) {

    private val ctx = act.applicationContext
    private val prefs = Prefs(ctx)
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Main)
    private val system = SystemActions(ctx)

    private fun emit(type: String, data: JSONObject = JSONObject()) =
        act.emit(JSONObject().put("type", type).put("data", data))

    private fun has(p: String) = ContextCompat.checkSelfPermission(ctx, p) == PackageManager.PERMISSION_GRANTED

    // ------------------------------------------------------------------ pengaturan & status
    @JavascriptInterface fun getSettings(): String = prefs.toJson().toString()

    @JavascriptInterface fun saveSettings(json: String) {
        prefs.applyJson(JSONObject(json))
        act.runOnUiThread {
            act.emitStatus()
            // Pendamping live TikTok: jendela kecil & sutradara AI mengikuti pengaturan baru
            com.natan.nexa.tiktok.LiveCompanion.refreshOverlay(ctx)
            if (prefs.bool("director_on")) com.natan.nexa.director.Director.start(ctx) else com.natan.nexa.director.Director.stop()
        }
    }

    @JavascriptInterface fun getStatus(): String {
        val pm = ctx.getSystemService(PowerManager::class.java)
        return JSONObject()
            .put("accessibility", NexaAccessibilityService.isRunning)
            .put("notifications", NexaNotificationListener.isRunning)
            .put("mic", has(Manifest.permission.RECORD_AUDIO))
            .put("phone", has(Manifest.permission.ANSWER_PHONE_CALLS))
            .put("postNotif", Build.VERSION.SDK_INT < 33 || has(Manifest.permission.POST_NOTIFICATIONS))
            .put("battery", pm.isIgnoringBatteryOptimizations(ctx.packageName))
            .put("live", LiveVoiceService.isActive)
            .put("wake", WakeWordService.isRunning)
            .put("tiktok", TikTokLiveManager.connected)
            .put("apiKey", prefs.geminiApiKey.isNotBlank())
            .put("overlay", Settings.canDrawOverlays(ctx))
            .put("bt", Build.VERSION.SDK_INT < 31 || has(Manifest.permission.BLUETOOTH_CONNECT))
            .put("name", prefs.assistantName)
            .put("version", ctx.packageManager.getPackageInfo(ctx.packageName, 0).versionName)
            .toString()
    }

    @JavascriptInterface fun openSetting(which: String) = act.runOnUiThread {
        val i = when (which) {
            "accessibility" -> Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)
            "notifications" -> Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)
            "battery" -> Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))
            "assistant" -> Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)
            "app", "restricted" -> Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}"))
            "overlay" -> Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))
            "language" -> Intent(Settings.ACTION_LOCALE_SETTINGS)
            "sound" -> Intent(Settings.ACTION_SOUND_SETTINGS)
            "bluetooth" -> Intent(Settings.ACTION_BLUETOOTH_SETTINGS)
            "tts" -> Intent("com.android.settings.TTS_SETTINGS")
            else -> Intent(Settings.ACTION_SETTINGS)
        }
        try { act.startActivity(i) } catch (e: Exception) {
            act.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${ctx.packageName}")))
        }
    }

    @JavascriptInterface fun requestPermissions() = act.runOnUiThread {
        val perms = mutableListOf(Manifest.permission.RECORD_AUDIO, Manifest.permission.ANSWER_PHONE_CALLS)
        if (Build.VERSION.SDK_INT >= 33) perms += Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT >= 31) perms += Manifest.permission.BLUETOOTH_CONNECT
        // putar musik dari folder Download
        perms += if (Build.VERSION.SDK_INT >= 33) Manifest.permission.READ_MEDIA_AUDIO else Manifest.permission.READ_EXTERNAL_STORAGE
        act.permissionLauncher.launch(perms.toTypedArray())
    }

    /** Status izin penting untuk ditampilkan di Pengaturan. */
    @JavascriptInterface fun permStatus(): String = JSONObject()
        .put("overlay", Build.VERSION.SDK_INT < 23 || Settings.canDrawOverlays(ctx))
        .put("mic", has(Manifest.permission.RECORD_AUDIO))
        .put("accessibility", com.natan.nexa.accessibility.NexaAccessibilityService.instance != null)
        .put("notifications", androidx.core.app.NotificationManagerCompat.getEnabledListenerPackages(ctx).contains(ctx.packageName))
        .put("battery", (ctx.getSystemService(android.content.Context.POWER_SERVICE) as android.os.PowerManager)
            .isIgnoringBatteryOptimizations(ctx.packageName))
        .put("phone", has(Manifest.permission.ANSWER_PHONE_CALLS))
        .put("postNotif", Build.VERSION.SDK_INT < 33 || has(Manifest.permission.POST_NOTIFICATIONS))
        .put("bt", Build.VERSION.SDK_INT < 31 || has(Manifest.permission.BLUETOOTH_CONNECT))
        .put("runtime", has(Manifest.permission.RECORD_AUDIO) && has(Manifest.permission.ANSWER_PHONE_CALLS) &&
            (Build.VERSION.SDK_INT < 33 || has(Manifest.permission.POST_NOTIFICATIONS)) &&
            (Build.VERSION.SDK_INT < 31 || has(Manifest.permission.BLUETOOTH_CONNECT)))
        .put("restricted_hint", Build.VERSION.SDK_INT >= 33)
        .put("sdk", Build.VERSION.SDK_INT)
        .toString()

    /** Layar izin pertama kali sudah selesai. */
    @JavascriptInterface fun setOnboarded() = prefs.put("onboarded", true)

    @JavascriptInterface fun copyText(text: String) { act.runOnUiThread { SystemActions(ctx).copyText(text) } }

    /** Teks yang sedang disalin (untuk menempel kunci Gemini dengan satu tombol). */
    @JavascriptInterface fun pasteText(): String = try {
        val cm = ctx.getSystemService(android.content.ClipboardManager::class.java)
        cm.primaryClip?.takeIf { it.itemCount > 0 }?.getItemAt(0)?.coerceToText(ctx)?.toString().orEmpty()
    } catch (e: Exception) { "" }

    /** ID perangkat untuk kode Premium (unik per HP + aplikasi). */
    @JavascriptInterface fun deviceId(): String = com.natan.nexa.Route.device

    /** Mulai Live dengan perintah/sapaan awal (dipakai setelah login: menyapa nama pengguna). */
    @JavascriptInterface fun liveStart(command: String) = act.runOnUiThread {
        if (!has(Manifest.permission.RECORD_AUDIO)) { requestPermissions(); return@runOnUiThread }
        if (!LiveVoiceService.isActive) LiveVoiceService.start(act, greet = false, command = command)
        else LiveVoiceService.session?.sendSystemNote(command)
    }

    // ------------------------------------------------------------------ Firebase: akun, profil, saran, sound
    /**
     * Semua urusan Firebase. JS: Android.fb(id, aksi, json) → event "api" {id, ok, status, data}.
     * Aksi: status, register, login, google, reset, me, save_profile, logout,
     *       fb_send, fb_mine, fb_all, fb_reply, sounds, sound_search.
     */
    @JavascriptInterface fun fb(id: String, action: String, json: String) {
        scope.launch {
            val out = JSONObject().put("id", id)
            try {
                val body = if (json.isBlank()) JSONObject() else JSONObject(json)
                val data = if (action == "google") {
                    val token = googleIdToken()
                    withContext(Dispatchers.IO) { afterLogin(Fire.signInGoogle(ctx, token), "") }
                } else withContext(Dispatchers.IO) { fbAction(action, body) }
                out.put("ok", true).put("status", 200).put("data", data)
            } catch (e: GetCredentialCancellationException) {
                out.put("ok", false).put("status", 0).put("data", JSONObject().put("error", "Login Google dibatalkan"))
            } catch (e: NoCredentialException) {
                out.put("ok", false).put("status", 0).put("data", JSONObject().put("error",
                    "Tidak ada akun Google di HP ini. Tambahkan akun Google di Pengaturan HP → Akun, lalu coba lagi."))
            } catch (e: GetCredentialException) {
                out.put("ok", false).put("status", 0).put("data", JSONObject().put("error", "Login Google gagal: ${e.message ?: e.type}"))
            } catch (e: Fire.FireError) {
                out.put("ok", false).put("status", e.code).put("data", JSONObject().put("error", e.message))
            } catch (e: Exception) {
                out.put("ok", false).put("status", 0).put("data", JSONObject().put("error", e.message ?: "Gagal terhubung"))
            }
            emit("api", out)
        }
    }

    /** Akun Google di HP → token Google (Credential Manager). */
    private suspend fun googleIdToken(): String {
        if (!Fire.googleReady) throw Fire.FireError("Login Google belum diatur pembuat aplikasi (tools/setup_firebase.sh)")
        val option = GetSignInWithGoogleOption.Builder(com.natan.nexa.BuildConfig.FB_WEB_CLIENT_ID).build()
        val req = GetCredentialRequest.Builder().addCredentialOption(option).build()
        val cred = CredentialManager.create(act).getCredential(act, req).credential
        if (cred is CustomCredential) return GoogleIdTokenCredential.createFrom(cred.data).idToken
        throw Fire.FireError("Akun Google tidak dikenali")
    }

    private fun pub(d: JSONObject) = JSONObject()
        .put("uid", prefs.raw("fb_uid"))
        .put("login", d.optString("email").ifBlank { prefs.raw("fb_email") })
        .put("name", d.optString("name"))
        .put("username", d.optString("username"))
        .put("bio", d.optString("bio"))
        .put("photo", d.optString("photo"))
        .put("created", d.optLong("created"))
        .put("owner", prefs.bool("fb_owner"))

    /** Setelah login: ambil/buat profil di Firestore (users/{uid}) & cek pembuat aplikasi. */
    private fun afterLogin(r: JSONObject, name: String): JSONObject {
        val uid = prefs.raw("fb_uid")
        val email = r.optString("email").ifBlank { prefs.raw("fb_email") }
        val fallback = JSONObject()
            .put("name", name.ifBlank { r.optString("displayName").ifBlank { r.optString("fullName") }.ifBlank { email.substringBefore('@') } })
            .put("email", email).put("username", "").put("bio", "").put("photo", r.optString("photoUrl"))
            .put("created", System.currentTimeMillis())
        var warn = ""
        val doc = try {
            Fire.get(ctx, "users/$uid") ?: Fire.set(ctx, "users/$uid", fallback)
        } catch (e: Exception) { warn = e.message.orEmpty(); fallback }
        Fire.checkOwner(ctx)
        return JSONObject().put("session", uid).put("profile", pub(doc)).put("warning", warn)
    }

    private fun needLogin(): String {
        if (!Fire.signedIn(ctx)) throw Fire.FireError("Sesi login habis, silakan masuk lagi.", 401)
        return prefs.raw("fb_uid")
    }

    private fun fbAction(action: String, b: JSONObject): JSONObject = when (action) {
        "status" -> JSONObject().put("configured", Fire.configured).put("google", Fire.googleReady)
            .put("signedIn", Fire.signedIn(ctx)).put("owner", prefs.bool("fb_owner"))
        "register", "login" -> {
            val email = b.optString("email").trim().lowercase()
            val pass = b.optString("password")
            if (!Regex("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$").matches(email)) throw Fire.FireError("Masukkan alamat email yang benar.")
            if (pass.length < 6) throw Fire.FireError("Kata sandi minimal 6 karakter.")
            val r = if (action == "register") Fire.signUp(ctx, email, pass) else Fire.signIn(ctx, email, pass)
            afterLogin(r, b.optString("name").trim().take(40))
        }
        "reset" -> {
            val email = b.optString("email").trim().lowercase()
            if (!email.contains('@')) throw Fire.FireError("Tulis email akunmu dulu di kolom email.")
            Fire.resetPassword(ctx, email)
            JSONObject().put("sent", true)
        }
        "me" -> {
            val uid = needLogin()
            Fire.checkOwner(ctx)
            JSONObject().put("profile", pub(Fire.get(ctx, "users/$uid") ?: JSONObject()))
        }
        "save_profile" -> {
            val uid = needLogin()
            val d = JSONObject()
            if (b.has("name")) d.put("name", b.optString("name").trim().take(40))
            if (b.has("username")) {
                val un = b.optString("username").trim().lowercase().removePrefix("@")
                if (un.isNotEmpty() && !Regex("^[a-z0-9._]{3,20}$").matches(un))
                    throw Fire.FireError("Username 3–20 huruf kecil, angka, titik, atau garis bawah.")
                d.put("username", un)
            }
            if (b.has("bio")) d.put("bio", b.optString("bio").take(200))
            if (b.has("photo")) d.put("photo", b.optString("photo").take(200_000))
            d.put("email", prefs.raw("fb_email"))
            JSONObject().put("profile", pub(Fire.set(ctx, "users/$uid", d)))
        }
        "logout" -> { Fire.signOut(ctx); JSONObject().put("ok", true) }
        "fb_send" -> {
            val uid = needLogin()
            val text = b.optString("text").trim().take(2000)
            if (text.length < 3) throw Fire.FireError("Tulis saran atau masukan dulu.")
            val me = try { Fire.get(ctx, "users/$uid") } catch (_: Exception) { null } ?: JSONObject()
            Fire.add(ctx, "feedback", JSONObject().put("uid", uid).put("name", me.optString("name"))
                .put("email", prefs.raw("fb_email")).put("text", text).put("ts", System.currentTimeMillis())
                .put("replies", JSONArray()))
            JSONObject().put("ok", true)
        }
        "fb_mine" -> JSONObject().put("items", sortTs(Fire.where(ctx, "feedback", "uid", needLogin())))
        "fb_all" -> {
            needLogin()
            if (!prefs.bool("fb_owner")) throw Fire.FireError("Khusus pembuat aplikasi", 403)
            JSONObject().put("items", sortTs(Fire.list(ctx, "feedback")))
        }
        "fb_reply" -> {
            needLogin()
            val fid = b.optString("id")
            val doc = Fire.get(ctx, "feedback/$fid") ?: throw Fire.FireError("Saran tidak ditemukan")
            val reps = doc.optJSONArray("replies") ?: JSONArray()
            reps.put(JSONObject().put("text", b.optString("text").take(2000)).put("ts", System.currentTimeMillis()))
            Fire.set(ctx, "feedback/$fid", JSONObject().put("replies", reps))
            JSONObject().put("ok", true)
        }
        "sounds" -> { needLogin(); JSONObject().put("cats", Fire.sounds(ctx, b.optBoolean("force"))) }
        "sound_search" -> JSONObject().put("items", MyInstants.search(b.optString("q")))
        else -> throw Fire.FireError("Aksi tidak dikenal: $action")
    }

    private fun sortTs(a: JSONArray): JSONArray =
        JSONArray((0 until a.length()).map { a.getJSONObject(it) }.sortedByDescending { it.optLong("ts") })

    // ------------------------------------------------------------------ asisten
    @JavascriptInterface fun toggleLive() = act.runOnUiThread {
        if (!LiveVoiceService.isActive && !has(Manifest.permission.RECORD_AUDIO)) { requestPermissions(); return@runOnUiThread }
        LiveVoiceService.toggle(act, "tombol Live di aplikasi")
    }

    @JavascriptInterface fun checkUpdate() { Thread { com.natan.nexa.system.Updater.check(ctx, manual = true) }.start() }

    @JavascriptInterface fun setWake(on: Boolean) = act.runOnUiThread {
        prefs.put("wake_enabled", on)
        if (on) {
            if (!has(Manifest.permission.RECORD_AUDIO)) { requestPermissions(); return@runOnUiThread }
            WakeWordService.start(act)
        } else WakeWordService.pause(act)
        act.emitStatus()
    }

    @JavascriptInterface fun sendText(text: String) = act.runOnUiThread {
        val live = LiveVoiceService.session
        if (live != null && live.sendUserText(text)) AgentRunner.log("Kamu: $text")
        else AgentRunner.submit(act, text)
    }

    @JavascriptInterface fun stopAgent() = act.runOnUiThread { AgentRunner.stop() }

    @JavascriptInterface fun dictate() = act.runOnUiThread {
        val i = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            .putExtra(RecognizerIntent.EXTRA_LANGUAGE, "id-ID")
        try { act.speechLauncher.launch(i) } catch (e: Exception) { AgentRunner.log("Pengenal suara tidak tersedia") }
    }

    @JavascriptInterface fun testVoice(text: String, engine: String) {
        if (locked()) return
        scope.launch {
            val err = VoiceOutput(ctx).speak(text, engine.ifBlank { null }, 1f)
            emit("toast", JSONObject().put("text", err?.let { "Suara cadangan dipakai: $it" } ?: "Suara OK"))
        }
    }

    // ------------------------------------------------------------------ kontrol HP
    @JavascriptInterface fun quick(action: String, arg: String): String = try { quickInner(action, arg) } catch (e: Exception) {
        "GAGAL: ${e.message}"
    }

    private fun quickInner(action: String, arg: String): String = when (action) {
        "flash_on" -> system.flashlight(true)
        "flash_off" -> system.flashlight(false)
        "volume" -> system.setVolume(arg.toIntOrNull() ?: 50)
        "wifi", "bluetooth", "display", "internet", "volume_panel" -> system.openSettings(action.removeSuffix("_panel"))
        "open_app" -> system.openApp(arg)
        "timer" -> system.setTimer(arg.toIntOrNull() ?: 60, "NONA")
        "alarm" -> arg.split(":").let { system.setAlarm(it[0].toInt(), it.getOrElse(1) { "0" }.toInt(), "NONA") }
        "device" -> system.deviceInfo()
        "home" -> NexaAccessibilityService.instance?.pressKey("home") ?: "GAGAL: aksesibilitas belum aktif"
        "screen" -> NexaAccessibilityService.instance?.dumpScreen() ?: "GAGAL: aksesibilitas belum aktif"
        "notifications" -> NexaNotificationListener.instance?.recent("", 15) ?: "GAGAL: akses notifikasi belum aktif"
        else -> "GAGAL: aksi tidak dikenal"
    }

    @JavascriptInterface fun apps(): String =
        JSONArray(system.listApps().map { JSONObject().put("name", it.first).put("pkg", it.second) }).toString()

    @JavascriptInterface fun notes(): String = prefs.str("notes")
    @JavascriptInterface fun saveNotes(json: String) = prefs.put("notes", json)

    // ------------------------------------------------------------------ TikTok
    /** Fitur asisten AI terkunci tanpa Premium (mode mandiri). */
    private fun locked(): Boolean {
        if (com.natan.nexa.Premium.allowed(prefs)) return false
        emit("toast", JSONObject().put("text", com.natan.nexa.Premium.LOCKED))
        return true
    }

    /** Status kode Premium untuk HP ini (dicek offline). */
    @JavascriptInterface fun premiumCheck(code: String): String =
        (com.natan.nexa.Premium.info(code, com.natan.nexa.Route.device) ?: JSONObject().put("invalid", true)).toString()
    @JavascriptInterface fun premiumAllowed(): Boolean = com.natan.nexa.Premium.allowed(prefs)
    @JavascriptInterface fun isOwner(): Boolean = com.natan.nexa.Premium.isOwner(prefs)

    @JavascriptInterface fun tiktokConnect(username: String): String =
        if (locked()) "GAGAL: terkunci" else TikTokLiveManager.connect(act, username)
    @JavascriptInterface fun tiktokDisconnect() = TikTokLiveManager.disconnect(act)
    @JavascriptInterface fun tiktokTest(type: String) = act.runOnUiThread { TikTokLiveManager.test(act, type) }
    @JavascriptInterface fun tiktokPause(paused: Boolean) { TikTokLiveManager.paused = paused }
    @JavascriptInterface fun tiktokStats(): String = TikTokLiveManager.stats()

    // ------------------------------------------------------------------ pustaka pribadi
    @JavascriptInterface fun libraryList(): String = com.natan.nexa.agent.Library.list(ctx).toString()
    @JavascriptInterface fun libraryAdd() = act.runOnUiThread {
        try { act.bookPicker.launch(arrayOf("application/pdf", "text/plain")) }
        catch (e: Exception) { emit("toast", JSONObject().put("text", "Pemilih file tidak bisa dibuka")) }
    }
    @JavascriptInterface fun libraryUpdate(id: String, title: String, author: String) =
        com.natan.nexa.agent.Library.update(ctx, id, title, author)
    @JavascriptInterface fun libraryRemove(id: String) = com.natan.nexa.agent.Library.remove(ctx, id)

    // ------------------------------------------------------------------ aplikasi kitab pilihan
    @JavascriptInterface fun scriptureApps(): String {
        val s = com.natan.nexa.agent.AppShortcuts(ctx)
        fun arr(k: List<String>) = JSONArray().apply { s.candidates(k).forEach { put(JSONObject().put("label", it.first).put("pkg", it.second)) } }
        return JSONObject().put("alkitab", arr(com.natan.nexa.agent.AppShortcuts.BIBLE_KEYS))
            .put("quran", arr(com.natan.nexa.agent.AppShortcuts.QURAN_KEYS))
            .put("hadits", arr(com.natan.nexa.agent.AppShortcuts.HADITH_KEYS)).toString()
    }

    // ------------------------------------------------------------------ panggilan suara (Halo Nona)
    @JavascriptInterface fun wakeInfo(): String {
        val pick = try { com.natan.nexa.wake.WakeChoice.pick(ctx) } catch (_: Exception) { null }
        val active = when {
            pick == null -> "Pengenal suara Google (ada bip)"
            pick.first != null -> "Model terlatih \"${pick.first!!.phrase}\" (tanpa bip)"
            else -> "Rekaman pribadi \"${pick.second!!.phrase}\" (tanpa bip)"
        }
        return JSONObject()
            .put("engine", com.natan.nexa.wake.WakeEngine.available(ctx))
            .put("models", JSONArray(com.natan.nexa.wake.WakeEngine.models(ctx)))
            .put("personal", com.natan.nexa.wake.PersonalWake.info(ctx))
            .put("active", active).toString()
    }

    /** Tunda pendengar latar & Live supaya mikrofon bebas untuk merekam / menguji. */
    private fun freeMic(): Boolean {
        if (LiveVoiceService.isActive) { emit("wake", JSONObject().put("text", "Matikan Live dulu, lalu coba lagi.")); return false }
        com.natan.nexa.wake.WakeWordService.pause(ctx)
        return true
    }
    private fun resumeWake() { if (prefs.bool("wake_enabled")) com.natan.nexa.wake.WakeWordService.start(ctx) }

    @JavascriptInterface fun wakeRecord() {
        if (!has(Manifest.permission.RECORD_AUDIO)) { act.runOnUiThread { requestPermissions() }; return }
        if (!freeMic()) return
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                try {
                    Thread.sleep(400)
                    android.media.ToneGenerator(android.media.AudioManager.STREAM_MUSIC, 80).apply {
                        startTone(android.media.ToneGenerator.TONE_PROP_BEEP, 150); Thread.sleep(220); release()
                    }
                    val peak = com.natan.nexa.wake.PersonalWake.recordSample(ctx)
                    val n = com.natan.nexa.wake.PersonalWake.samples(ctx).size
                    if (peak < 1500) "Rekaman ke-$n terlalu pelan (puncak $peak). Bicara lebih dekat ke mic, atau hapus lalu ulangi."
                    else "Rekaman ke-$n tersimpan."
                } catch (e: Exception) { "Gagal merekam: ${e.message?.take(80)}" }
            }
            resumeWake()
            emit("wake", JSONObject().put("text", r).put("refresh", true))
        }
    }

    @JavascriptInterface fun wakeClear() { com.natan.nexa.wake.PersonalWake.clearSamples(ctx); emit("wake", JSONObject().put("text", "Rekaman dihapus.").put("refresh", true)) }

    @JavascriptInterface fun wakeBuild(phrase: String) {
        scope.launch {
            val r = withContext(Dispatchers.IO) {
                try { com.natan.nexa.wake.PersonalWake.build(ctx, phrase.trim().lowercase()) } catch (e: Exception) { "Gagal: ${e.message?.take(80)}" }
            }
            restartWake()
            emit("wake", JSONObject().put("text", r).put("refresh", true))
        }
    }

    @JavascriptInterface fun wakeExport(phrase: String) {
        scope.launch {
            val r = withContext(Dispatchers.IO) { com.natan.nexa.wake.PersonalWake.export(ctx, phrase.trim().lowercase()) }
            emit("wake", JSONObject().put("text", r))
        }
    }

    @JavascriptInterface fun wakeTest() {
        if (!has(Manifest.permission.RECORD_AUDIO)) { act.runOnUiThread { requestPermissions() }; return }
        if (!freeMic()) return
        scope.launch {
            emit("wake", JSONObject().put("text", "Ucapkan panggilanmu sekarang (6 detik)…"))
            val r = withContext(Dispatchers.IO) {
                try { com.natan.nexa.wake.WakeChoice.test(ctx, 6000) } catch (e: Exception) { "Gagal menguji: ${e.message?.take(80)}" }
            }
            resumeWake()
            emit("wake", JSONObject().put("text", r))
        }
    }

    /** Pengaturan panggilan berubah → mulai ulang pendengar latar (bila menyala). */
    @JavascriptInterface fun restartWake() {
        if (com.natan.nexa.wake.WakeWordService.isRunning) {
            com.natan.nexa.wake.WakeWordService.pause(ctx)
            act.window.decorView.postDelayed({ com.natan.nexa.wake.WakeWordService.start(ctx) }, 600)
        }
    }

    // ------------------------------------------------------------------ sutradara AI
    /** Cek kamera sekarang (dibacakan). */
    @JavascriptInterface fun directorCheck() {
        scope.launch {
            val r = com.natan.nexa.director.Director.checkNow(ctx, speak = true)
            emit("toast", JSONObject().put("text", r.take(200)))
        }
    }

    // ------------------------------------------------------------------ sound effect TikTok
    /** Dengarkan contoh sound effect (url MP3 myinstants). */
    @JavascriptInterface fun sfxPreview(url: String) {
        scope.launch {
            try { Sfx.play(ctx, url, prefs.int("tt_sfx_vol"), prefs.int("tt_sfx_max_sec")) }
            catch (e: Exception) { emit("toast", JSONObject().put("text", "Sound gagal diputar: ${e.message?.take(80)}")) }
        }
    }
    @JavascriptInterface fun sfxStop() = act.runOnUiThread { Sfx.stop() }

    // ------------------------------------------------------------------ suara
    /** Putar contoh suara Gemini (gemini:Kore). */
    @JavascriptInterface fun previewVoice(spec: String, text: String) {
        if (locked()) return
        scope.launch {
            val err = try { VoiceOutput(ctx).speakSpec(text, spec); null } catch (e: Exception) { e.message }
            emit("toast", JSONObject().put("text", err?.let { "Gagal: $it" } ?: "Contoh suara selesai"))
        }
    }

    /** Cek kunci Gemini milik pengguna + koneksi Firebase & kunci TikTok; hasil → event "keys". */
    @JavascriptInterface fun checkKeys() {
        scope.launch {
            val out = JSONObject()
            val key = prefs.geminiApiKey
            out.put("gemini", when {
                key.isBlank() -> "kosong"
                else -> try {
                    withContext(Dispatchers.IO) {
                        Http.get("https://generativelanguage.googleapis.com/v1beta/models?pageSize=1",
                            mapOf("x-goog-api-key" to key), 20_000)
                    }; "ok"
                } catch (e: Exception) {
                    val m = e.message.orEmpty()
                    when {
                        "API_KEY_INVALID" in m || "API key not valid" in m -> "gagal: kunci salah — salin ulang dari aistudio.google.com/apikey"
                        "429" in m || "quota" in m.lowercase() -> "gagal: kuota habis — tunggu reset harian atau aktifkan billing"
                        else -> "gagal: ${m.take(90)}"
                    }
                }
            })
            out.put("firebase", when {
                !Fire.configured -> "kosong"
                !Fire.signedIn(ctx) -> "gagal: belum login"
                else -> try { withContext(Dispatchers.IO) { Fire.token(ctx) }; "ok" } catch (e: Exception) { "gagal: ${e.message?.take(90)}" }
            })
            out.put("tiktok", if (!Fire.signedIn(ctx)) "kosong" else try {
                withContext(Dispatchers.IO) { Fire.tiktokKey = null; Fire.tiktokKey(ctx) }; "ok"
            } catch (e: Exception) { "gagal: ${e.message?.take(90)}" })
            emit("keys", out)
        }
    }

    @JavascriptInterface fun openUrl(url: String) = act.runOnUiThread {
        act.startActivity(Intent(Intent.ACTION_VIEW, Uri.parse(url)))
    }

    @JavascriptInterface fun openAccessibilityComponent() = act.runOnUiThread {
        // Beberapa HP mendukung lompat langsung ke layanan NONA
        val cn = ComponentName(ctx, NexaAccessibilityService::class.java).flattenToString()
        val i = Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS).putExtra(":settings:fragment_args_key", cn)
        act.startActivity(i)
    }
}
