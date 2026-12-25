package com.natan.nexa.system

import android.app.PendingIntent
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.content.pm.PackageInstaller
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.widget.Toast
import com.natan.nexa.BuildConfig
import com.natan.nexa.MainActivity
import com.natan.nexa.agent.AgentRunner
import com.natan.nexa.live.LiveVoiceService
import com.natan.nexa.wake.Notifications
import org.json.JSONObject
import java.io.File
import java.net.HttpURLConnection
import java.net.URL

/** Pembaruan otomatis: unduh APK rilis terbaru dari GitHub lalu pasang. */
object Updater {
    private const val API = "https://api.github.com/repos/gurundanatan-sketch/NEXA-AI-BY-NATAN/releases/latest"
    private const val EVERY_MS = 30 * 60 * 1000L
    private var screen: java.lang.ref.WeakReference<android.app.Activity>? = null
    private var asking = false
    private var laterUntil = 0L
    private val main = Handler(Looper.getMainLooper())
    @Volatile private var busy = false
    private var scheduled = false

    private fun say(ctx: Context, text: String) {
        AgentRunner.log("⬆️ $text")
        main.post { Toast.makeText(ctx, text, Toast.LENGTH_LONG).show() }   // dibacakan TalkBack
    }

    /** Cek otomatis (paling sering tiap 6 jam), di latar. */
    fun auto(ctx: Context) {
        val app = ctx.applicationContext
        if (ctx is android.app.Activity) screen = java.lang.ref.WeakReference(ctx)
        val sp = app.getSharedPreferences("updater", Context.MODE_PRIVATE)
        // Aplikasi dibuka & ada versi yang menunggu → tawarkan lagi tanpa menunggu jadwal
        val pending = ctx is android.app.Activity && 100 + sp.getInt("pending", -100) > BuildConfig.VERSION_CODE
        if (!pending && System.currentTimeMillis() - sp.getLong("checked", 0) < EVERY_MS) return
        Thread { check(app, manual = false) }.start()
    }

    fun schedule(ctx: Context) {
        val app = ctx.applicationContext
        if (scheduled) return
        scheduled = true
        val h = Handler(Looper.getMainLooper())
        h.post(object : Runnable { override fun run() { auto(app); h.postDelayed(this, 30 * 60 * 1000L) } })
    }

    /** Blocking — panggil dari thread latar. Mengembalikan keterangan hasil. */
    fun check(ctx: Context, manual: Boolean): String {
        val app = ctx.applicationContext
        if (busy) return "Pembaruan sedang diproses."
        busy = true
        try {
            val json = JSONObject(open(API).inputStream.bufferedReader().use { it.readText() })
            app.getSharedPreferences("updater", Context.MODE_PRIVATE).edit().putLong("checked", System.currentTimeMillis()).apply()
            val run = json.optString("tag_name").removePrefix("build-").toIntOrNull()
                ?: return done(app, manual, "Belum ada rilis pembaruan.")
            if (100 + run <= BuildConfig.VERSION_CODE) return done(app, manual, "Nona sudah versi terbaru (${BuildConfig.VERSION_NAME}).")
            val assets = json.getJSONArray("assets")
            val asset = (0 until assets.length()).map { assets.getJSONObject(it) }.firstOrNull { it.getString("name").endsWith(".apk") }
                ?: return done(app, manual, "Rilis baru belum berisi APK.")
            if (!manual) { offer(app, run); return "Ada versi baru 9.0.$run." }
            if (!app.packageManager.canRequestPackageInstalls()) {
                val i = Intent(Settings.ACTION_MANAGE_UNKNOWN_APP_SOURCES, Uri.parse("package:${app.packageName}"))
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                if (manual || MainActivity.visible) try { app.startActivity(i) } catch (_: Exception) {}
                else Notifications.info(app, "Ada Nona versi baru", "Buka Nona untuk memperbarui")
                return done(app, true, "Ada versi baru. Nyalakan \"Izinkan dari sumber ini\" untuk Nona, lalu buka Nona lagi.")
                    .also { app.getSharedPreferences("updater", Context.MODE_PRIVATE).edit().putLong("checked", 0).apply() }
            }
            say(app, "Mengunduh Nona versi 9.0.$run…")
            val file = File(app.cacheDir, "update.apk")
            open(asset.getString("browser_download_url")).inputStream.use { inp -> file.outputStream().use { inp.copyTo(it) } }
            val info = app.packageManager.getPackageArchiveInfo(file.path, 0)
            if (file.length() != asset.getLong("size") || info?.packageName != app.packageName)
                return done(app, true, "Unduhan pembaruan rusak, akan dicoba lagi.")
            say(app, "Memasang versi baru. Nona akan tertutup sebentar.")
            install(app, file)
            return "Versi 9.0.$run sedang dipasang. Nona akan tertutup sebentar."
        } catch (e: Exception) {
            return done(app, manual, "Gagal memeriksa pembaruan: ${e.message?.take(80)}")
        } finally {
            busy = false
        }
    }

    /** Tawarkan unduhan: dialog bila aplikasi sedang tampil, notifikasi (sekali per versi) bila tidak. */
    private fun offer(app: Context, run: Int) {
        val sp = app.getSharedPreferences("updater", Context.MODE_PRIVATE)
        sp.edit().putInt("pending", run).apply()
        main.post {
            val a = screen?.get()
            if (a != null && MainActivity.visible && !a.isFinishing) {
                if (asking || System.currentTimeMillis() < laterUntil) return@post
                asking = true
                android.app.AlertDialog.Builder(a)
                    .setTitle("Ada Nona versi baru 9.0.$run")
                    .setMessage("Unduh dan pasang sekarang?")
                    .setPositiveButton("Unduh sekarang") { _, _ -> Thread { check(app, manual = true) }.start() }
                    .setNegativeButton("Nanti") { _, _ -> laterUntil = System.currentTimeMillis() + 6 * 60 * 60 * 1000L }
                    .setOnDismissListener { asking = false }
                    .show()
            } else if (sp.getInt("notified", 0) != run) {
                sp.edit().putInt("notified", run).apply()
                Notifications.info(app, "Ada Nona versi baru 9.0.$run", "Ketuk untuk membuka Nona dan mengunduh")
            }
        }
    }

    private fun done(ctx: Context, show: Boolean, text: String): String { if (show) say(ctx, text); return text }

    private fun open(url: String): HttpURLConnection = (URL(url).openConnection() as HttpURLConnection).apply {
        connectTimeout = 15_000; readTimeout = 60_000
        setRequestProperty("User-Agent", "NonaUpdater"); setRequestProperty("Accept", "*/*")
        if (responseCode != 200) throw java.io.IOException("HTTP $responseCode")
    }

    private fun install(ctx: Context, apk: File) {
        val installer = ctx.packageManager.packageInstaller
        val params = PackageInstaller.SessionParams(PackageInstaller.SessionParams.MODE_FULL_INSTALL)
        params.setAppPackageName(ctx.packageName)
        // Android 12+: setelah sekali dipasang lewat cara ini, pembaruan berikutnya bisa tanpa ketuk konfirmasi
        if (Build.VERSION.SDK_INT >= 31) params.setRequireUserAction(PackageInstaller.SessionParams.USER_ACTION_NOT_REQUIRED)
        val id = installer.createSession(params)
        installer.openSession(id).use { s ->
            s.openWrite("nona.apk", 0, apk.length()).use { out -> apk.inputStream().use { it.copyTo(out) }; s.fsync(out) }
            val flags = PendingIntent.FLAG_UPDATE_CURRENT or (if (Build.VERSION.SDK_INT >= 31) PendingIntent.FLAG_MUTABLE else 0)
            s.commit(PendingIntent.getBroadcast(ctx, id, Intent(ctx, UpdateReceiver::class.java), flags).intentSender)
        }
    }
}

class UpdateReceiver : BroadcastReceiver() {
    override fun onReceive(context: Context, intent: Intent) {
        when (intent.getIntExtra(PackageInstaller.EXTRA_STATUS, -999)) {
            PackageInstaller.STATUS_PENDING_USER_ACTION -> {
                @Suppress("DEPRECATION")
                val confirm = intent.getParcelableExtra<Intent>(Intent.EXTRA_INTENT) ?: return
                confirm.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
                Toast.makeText(context, "Ketuk Perbarui untuk memasang Nona versi baru", Toast.LENGTH_LONG).show()
                try { context.startActivity(confirm) } catch (_: Exception) {}
            }
            PackageInstaller.STATUS_SUCCESS -> {}
            else -> AgentRunner.log("⬆️ Pembaruan gagal dipasang: ${intent.getStringExtra(PackageInstaller.EXTRA_STATUS_MESSAGE)}")
        }
    }
}
