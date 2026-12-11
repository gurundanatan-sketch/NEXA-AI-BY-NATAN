package com.natan.nexa.cloud

import android.content.Context
import android.content.pm.PackageManager
import android.os.Build
import com.natan.nexa.BuildConfig
import com.natan.nexa.Prefs
import okhttp3.FormBody
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.io.File
import java.security.MessageDigest
import java.util.concurrent.TimeUnit

/**
 * Firebase lewat REST (tanpa SDK): login email/kata sandi & Google (Firebase Auth) dan
 * database Firestore (profil, saran, kunci TikTok Euler Stream, katalog sound effect).
 * Konfigurasi proyek ditanam saat build dari GitHub Secrets (tools/setup_firebase.sh di Termux).
 */
object Fire {
    private const val AUTH = "https://identitytoolkit.googleapis.com/v1/accounts:"
    private val KEY get() = BuildConfig.FB_API_KEY
    private val DB get() = "https://firestore.googleapis.com/v1/projects/${BuildConfig.FB_PROJECT_ID}/databases/(default)/documents"
    private val JSON_TYPE = "application/json; charset=utf-8".toMediaType()
    private val http = OkHttpClient.Builder()
        .connectTimeout(15, TimeUnit.SECONDS).readTimeout(40, TimeUnit.SECONDS).build()

    val configured: Boolean get() = BuildConfig.FB_API_KEY.isNotBlank() && BuildConfig.FB_PROJECT_ID.isNotBlank()
    val googleReady: Boolean get() = configured && BuildConfig.FB_WEB_CLIENT_ID.isNotBlank()

    class FireError(msg: String, val code: Int = 0) : RuntimeException(msg)

    // ------------------------------------------------------------------ HTTP
    @Volatile private var cert: String? = null

    /** SHA-1 sertifikat tanda tangan APK — dikirim agar kunci Firebase yang dibatasi ke aplikasi Android tetap diterima. */
    private fun certSha1(ctx: Context): String = cert ?: try {
        val pm = ctx.packageManager
        val sig = if (Build.VERSION.SDK_INT >= 28) {
            val info = pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNING_CERTIFICATES).signingInfo!!
            (if (info.hasMultipleSigners()) info.apkContentsSigners else info.signingCertificateHistory)!!.first()
        } else {
            @Suppress("DEPRECATION")
            pm.getPackageInfo(ctx.packageName, PackageManager.GET_SIGNATURES).signatures!!.first()
        }
        MessageDigest.getInstance("SHA-1").digest(sig.toByteArray()).joinToString("") { "%02X".format(it) }
    } catch (e: Exception) { "" }.also { cert = it }

    private fun request(ctx: Context, url: String, bearer: String? = null): Request.Builder =
        Request.Builder().url(url)
            .header("X-Android-Package", ctx.packageName)
            .header("X-Android-Cert", certSha1(ctx))
            .apply { if (bearer != null) header("Authorization", "Bearer $bearer") }

    private fun exec(req: Request): String {
        http.newCall(req).execute().use { r ->
            val text = r.body?.string().orEmpty()
            if (!r.isSuccessful) throw FireError(explain(text, r.code), r.code)
            return text
        }
    }

    private fun send(ctx: Context, method: String, url: String, body: JSONObject?, bearer: String?): String {
        val rb = request(ctx, url, bearer)
        val payload = body?.toString()?.toRequestBody(JSON_TYPE)
        rb.method(method, payload ?: if (method == "GET" || method == "DELETE") null else "{}".toRequestBody(JSON_TYPE))
        return exec(rb.build())
    }

    /** Pesan error Firebase → bahasa Indonesia yang mudah dipahami. */
    private fun explain(text: String, code: Int): String {
        val raw = try {
            val e = JSONObject(text).opt("error")
            if (e is JSONObject) e.optString("message").ifBlank { e.optString("status") } else e?.toString().orEmpty()
        } catch (_: Exception) { text.take(160) }
        val m = raw.uppercase()
        return when {
            "EMAIL_EXISTS" in m -> "Email ini sudah terdaftar. Pilih Masuk (atau Masuk dengan Google)."
            "INVALID_LOGIN_CREDENTIALS" in m || "INVALID_PASSWORD" in m || "EMAIL_NOT_FOUND" in m ->
                "Email atau kata sandi salah. Belum punya akun? Pilih Daftar."
            "WEAK_PASSWORD" in m -> "Kata sandi terlalu lemah — minimal 6 karakter."
            "INVALID_EMAIL" in m -> "Format email salah."
            "MISSING_PASSWORD" in m -> "Kata sandi belum diisi."
            "TOO_MANY_ATTEMPTS" in m -> "Terlalu banyak percobaan. Tunggu beberapa menit lalu coba lagi."
            "USER_DISABLED" in m -> "Akun ini dinonaktifkan oleh pembuat aplikasi."
            "OPERATION_NOT_ALLOWED" in m -> "Metode login ini belum diaktifkan di Firebase (Authentication → Sign-in method)."
            "TOKEN_EXPIRED" in m || "INVALID_REFRESH_TOKEN" in m || "USER_NOT_FOUND" in m -> "Sesi login habis, silakan masuk lagi."
            "INVALID_IDP_RESPONSE" in m -> "Login Google ditolak Firebase. Pastikan SHA-1 aplikasi sudah didaftarkan (setup_firebase.sh)."
            "API KEY NOT VALID" in m || "API_KEY_INVALID" in m -> "Kunci Firebase tidak valid. Jalankan setup_firebase.sh lagi."
            "ARE BLOCKED" in m || "BLOCKED" in m -> "Kunci Firebase menolak aplikasi ini. Daftarkan SHA-1 lewat setup_firebase.sh."
            "PERMISSION_DENIED" in m || code == 403 -> "Akses ditolak database. Pasang aturan Firestore lewat setup_firebase.sh."
            code == 404 -> "Data tidak ditemukan"
            else -> raw.ifBlank { "Gagal terhubung ke Firebase (HTTP $code)" }
        }
    }

    // ------------------------------------------------------------------ Auth
    private fun need() { if (!configured) throw FireError("Firebase belum diatur pembuat aplikasi (tools/setup_firebase.sh)") }

    private fun auth(ctx: Context, method: String, body: JSONObject): JSONObject {
        need()
        return JSONObject(send(ctx, "POST", "$AUTH$method?key=$KEY", body, null))
    }

    private fun keep(ctx: Context, r: JSONObject) {
        val p = Prefs(ctx)
        p.put("fb_uid", r.optString("localId", r.optString("user_id")))
        p.put("fb_token", r.optString("idToken", r.optString("id_token")))
        p.put("fb_refresh", r.optString("refreshToken", r.optString("refresh_token")))
        val sec = r.optString("expiresIn", r.optString("expires_in", "3600")).toLongOrNull() ?: 3600
        p.put("fb_exp", (System.currentTimeMillis() + sec * 1000).toString())
        if (r.optString("email").isNotBlank()) p.put("fb_email", r.optString("email"))
    }

    fun signUp(ctx: Context, email: String, pass: String): JSONObject =
        auth(ctx, "signUp", JSONObject().put("email", email).put("password", pass).put("returnSecureToken", true)).also { keep(ctx, it) }

    fun signIn(ctx: Context, email: String, pass: String): JSONObject =
        auth(ctx, "signInWithPassword", JSONObject().put("email", email).put("password", pass).put("returnSecureToken", true))
            .also { keep(ctx, it) }

    /** Token Google (Credential Manager) → akun Firebase. */
    fun signInGoogle(ctx: Context, googleIdToken: String): JSONObject =
        auth(ctx, "signInWithIdp", JSONObject()
            .put("postBody", "id_token=$googleIdToken&providerId=google.com")
            .put("requestUri", "http://localhost").put("returnSecureToken", true).put("returnIdpCredential", true))
            .also { keep(ctx, it) }

    fun resetPassword(ctx: Context, email: String) {
        auth(ctx, "sendOobCode", JSONObject().put("requestType", "PASSWORD_RESET").put("email", email))
    }

    fun signOut(ctx: Context) {
        val p = Prefs(ctx)
        listOf("fb_uid", "fb_token", "fb_refresh", "fb_email").forEach { p.put(it, "") }
        p.put("fb_exp", "0"); p.put("fb_owner", false)
        tiktokKey = null
    }

    fun signedIn(ctx: Context) = Prefs(ctx).raw("fb_refresh").isNotEmpty() && Prefs(ctx).raw("fb_uid").isNotEmpty()

    /** Token login yang masih berlaku (diperbarui otomatis tiap ±1 jam). */
    @Synchronized
    fun token(ctx: Context): String {
        need()
        val p = Prefs(ctx)
        val refresh = p.raw("fb_refresh")
        if (refresh.isEmpty()) throw FireError("Belum login", 401)
        val exp = p.raw("fb_exp").toLongOrNull() ?: 0
        if (System.currentTimeMillis() < exp - 120_000 && p.raw("fb_token").isNotEmpty()) return p.raw("fb_token")
        val req = request(ctx, "https://securetoken.googleapis.com/v1/token?key=$KEY")
            .post(FormBody.Builder().add("grant_type", "refresh_token").add("refresh_token", refresh).build()).build()
        val r = try { JSONObject(exec(req)) } catch (e: FireError) {
            if (e.code in 400..403) signOut(ctx)
            throw e
        }
        keep(ctx, r)
        return p.raw("fb_token")
    }

    // ------------------------------------------------------------------ Firestore (format nilai)
    private fun enc(v: Any?): JSONObject = JSONObject().apply {
        when (v) {
            null, JSONObject.NULL -> put("nullValue", JSONObject.NULL)
            is Boolean -> put("booleanValue", v)
            is Int, is Long -> put("integerValue", v.toString())
            is Number -> put("doubleValue", v.toDouble())
            is JSONObject -> put("mapValue", JSONObject().put("fields", fields(v)))
            is JSONArray -> put("arrayValue", JSONObject().put("values",
                JSONArray().also { a -> for (i in 0 until v.length()) a.put(enc(v.get(i))) }))
            else -> put("stringValue", v.toString())
        }
    }

    private fun fields(o: JSONObject) = JSONObject().also { f -> o.keys().forEach { f.put(it, enc(o.get(it))) } }

    private fun dec(v: JSONObject): Any = when {
        v.has("stringValue") -> v.getString("stringValue")
        v.has("integerValue") -> v.getString("integerValue").toLongOrNull() ?: 0L
        v.has("doubleValue") -> v.getDouble("doubleValue")
        v.has("booleanValue") -> v.getBoolean("booleanValue")
        v.has("timestampValue") -> v.getString("timestampValue")
        v.has("mapValue") -> decFields(v.getJSONObject("mapValue").optJSONObject("fields"))
        v.has("arrayValue") -> JSONArray().also { a ->
            val vals = v.getJSONObject("arrayValue").optJSONArray("values") ?: JSONArray()
            for (i in 0 until vals.length()) a.put(dec(vals.getJSONObject(i)))
        }
        else -> JSONObject.NULL
    }

    private fun decFields(f: JSONObject?) = JSONObject().also { o -> f?.keys()?.forEach { o.put(it, dec(f.getJSONObject(it))) } }

    private fun decDoc(doc: JSONObject) = decFields(doc.optJSONObject("fields"))
        .put("id", doc.optString("name").substringAfterLast('/'))

    // ------------------------------------------------------------------ Firestore (operasi)
    fun get(ctx: Context, path: String): JSONObject? = try {
        decDoc(JSONObject(send(ctx, "GET", "$DB/$path", null, token(ctx))))
    } catch (e: FireError) { if (e.code == 404) null else throw e }

    /** Tulis/gabung field tertentu (dokumen dibuat bila belum ada). */
    fun set(ctx: Context, path: String, data: JSONObject): JSONObject {
        val mask = data.keys().asSequence().joinToString("&") { "updateMask.fieldPaths=$it" }
        return decDoc(JSONObject(send(ctx, "PATCH", "$DB/$path?$mask", JSONObject().put("fields", fields(data)), token(ctx))))
    }

    fun add(ctx: Context, collection: String, data: JSONObject): JSONObject =
        decDoc(JSONObject(send(ctx, "POST", "$DB/$collection", JSONObject().put("fields", fields(data)), token(ctx))))

    fun list(ctx: Context, collection: String): JSONArray {
        val out = JSONArray()
        var page = ""
        do {
            val r = JSONObject(send(ctx, "GET", "$DB/$collection?pageSize=300" +
                (if (page.isNotEmpty()) "&pageToken=$page" else ""), null, token(ctx)))
            val docs = r.optJSONArray("documents") ?: JSONArray()
            for (i in 0 until docs.length()) out.put(decDoc(docs.getJSONObject(i)))
            page = r.optString("nextPageToken")
        } while (page.isNotEmpty())
        return out
    }

    /** Dokumen dengan field == nilai (mis. saran milik pengguna ini). */
    fun where(ctx: Context, collection: String, field: String, value: String): JSONArray {
        val q = JSONObject().put("structuredQuery", JSONObject()
            .put("from", JSONArray().put(JSONObject().put("collectionId", collection)))
            .put("where", JSONObject().put("fieldFilter", JSONObject()
                .put("field", JSONObject().put("fieldPath", field)).put("op", "EQUAL").put("value", enc(value)))))
        val res = JSONArray(send(ctx, "POST", "$DB:runQuery", q, token(ctx)))
        val out = JSONArray()
        for (i in 0 until res.length()) res.getJSONObject(i).optJSONObject("document")?.let { out.put(decDoc(it)) }
        return out
    }

    // ------------------------------------------------------------------ data aplikasi
    @Volatile var tiktokKey: String? = null

    /** Kunci Euler Stream milik pembuat aplikasi (Firestore config/tiktok.euler_key). */
    fun tiktokKey(ctx: Context): String {
        tiktokKey?.let { if (it.isNotBlank()) return it }
        val k = get(ctx, "config/tiktok")?.optString("euler_key").orEmpty().trim()
        if (k.isBlank()) throw FireError("Kunci TikTok belum disimpan pembuat aplikasi di Firebase (setup_firebase.sh)")
        tiktokKey = k
        return k
    }

    /** Apakah akun ini pembuat aplikasi (config/app.owner_uid)? */
    fun checkOwner(ctx: Context): Boolean {
        val owner = try { get(ctx, "config/app")?.optString("owner_uid").orEmpty() } catch (_: Exception) { "" }
        val me = Prefs(ctx).raw("fb_uid")
        val yes = owner.isNotBlank() && owner == me
        Prefs(ctx).put("fb_owner", yes)
        return yes
    }

    /** Katalog sound effect (koleksi sound_catalog). Disimpan sementara 12 jam supaya hemat kuota. */
    fun sounds(ctx: Context, force: Boolean = false): JSONArray {
        val cache = File(ctx.cacheDir, "sound_catalog.json")
        if (!force && cache.exists() && System.currentTimeMillis() - cache.lastModified() < 12 * 3_600_000L) {
            try { return JSONArray(cache.readText()) } catch (_: Exception) {}
        }
        val docs = list(ctx, "sound_catalog")
        val cats = (0 until docs.length()).map { docs.getJSONObject(it) }
            .sortedBy { it.optLong("order", 999) }
            .map { d ->
                val items = try { JSONArray(d.optString("items", "[]")) } catch (_: Exception) { JSONArray() }
                JSONObject().put("id", d.optString("id")).put("name", d.optString("name", d.optString("id"))).put("items", items)
            }
        val arr = JSONArray(cats)
        try { cache.writeText(arr.toString()) } catch (_: Exception) {}
        return arr
    }
}
