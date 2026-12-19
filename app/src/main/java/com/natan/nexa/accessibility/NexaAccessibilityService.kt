package com.natan.nexa.accessibility

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.graphics.Bitmap
import android.graphics.PixelFormat
import android.os.Build
import android.view.Gravity
import android.view.View
import android.view.WindowManager
import android.graphics.Path
import android.graphics.Rect
import kotlinx.coroutines.delay
import android.os.Bundle
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import kotlinx.coroutines.suspendCancellableCoroutine
import kotlin.coroutines.resume

/**
 * "Mata dan tangan" Nona.
 * - dumpScreen(): membaca pohon UI layar aktif → teks ringkas bernomor untuk Gemini
 * - click/type/scroll/global: menjalankan aksi di elemen bernomor itu
 *
 * Diaktifkan pengguna lewat: Pengaturan → Aksesibilitas → Nona – Kontrol Layar.
 */
class NexaAccessibilityService : AccessibilityService() {

    companion object {
        @Volatile
        var instance: NexaAccessibilityService? = null
            private set

        val isRunning: Boolean get() = instance != null

        /** Aplikasi yang sedang tampil (dari event jendela), mis. TikTok. */
        @Volatile var frontPackage: String = ""
            private set
        private const val MAX_ELEMENTS = 120
        private const val MAX_TEXT = 60
    }

    /** Elemen hasil dump terakhir; index = nomor yang dilihat Gemini. */
    private val lastElements = mutableListOf<AccessibilityNodeInfo>()

    override fun onServiceConnected() {
        super.onServiceConnected()
        instance = this
        com.natan.nexa.wake.MicPolicy.watchCamera(this)
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent?) {
        if (event?.eventType != AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) return
        val p = event.packageName?.toString().orEmpty()
        // abaikan bilah notifikasi, papan ketik & jendela sistem supaya tidak berkedip
        if (p.isBlank() || p == "com.android.systemui" || "inputmethod" in p || "keyboard" in p || p == "android") return
        frontPackage = p
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        hideMicOverlay()
        instance = null
        super.onDestroy()
    }

    // ---------------------------------------------------------------------
    // MEMBACA LAYAR
    // ---------------------------------------------------------------------

    /**
     * Contoh hasil:
     *   APP: com.google.android.youtube
     *   [0] button "Cari" (540,120)
     *   [1] edit "Telusuri YouTube" (400,120) editable
     */
    fun dumpScreen(): String {
        lastElements.clear()
        val root = rootInActiveWindow ?: return "LAYAR: tidak terbaca (coba lagi sebentar)"
        val sb = StringBuilder()
        sb.append("APP: ").append(root.packageName ?: "?").append('\n')
        walk(root, sb)
        if (lastElements.isEmpty()) sb.append("(tidak ada elemen yang bisa dipakai)\n")
        return sb.toString()
    }

    private fun walk(node: AccessibilityNodeInfo?, sb: StringBuilder) {
        if (node == null || lastElements.size >= MAX_ELEMENTS) return
        if (!node.isVisibleToUser) return

        val label = labelOf(node)
        val useful = node.isClickable || node.isEditable || node.isScrollable ||
            node.isCheckable || label.isNotEmpty()

        if (useful) {
            val r = Rect().also { node.getBoundsInScreen(it) }
            if (r.width() > 0 && r.height() > 0) {
                val idx = lastElements.size
                lastElements.add(node)
                sb.append('[').append(idx).append("] ")
                    .append(kindOf(node))
                if (label.isNotEmpty()) sb.append(" \"").append(label).append('"')
                sb.append(" (").append(r.centerX()).append(',').append(r.centerY()).append(')')
                if (node.isEditable) sb.append(" editable")
                if (node.isScrollable) sb.append(" scrollable")
                if (node.isCheckable) sb.append(if (node.isChecked) " checked" else " unchecked")
                if (!node.isEnabled) sb.append(" disabled")
                sb.append('\n')
            }
        }
        for (i in 0 until node.childCount) walk(node.getChild(i), sb)
    }

    private fun labelOf(n: AccessibilityNodeInfo): String {
        val t = (n.text ?: n.contentDescription ?: n.hintText ?: "").toString()
            .replace('\n', ' ').trim()
        return if (t.length > MAX_TEXT) t.take(MAX_TEXT) + "…" else t
    }

    private fun kindOf(n: AccessibilityNodeInfo): String {
        val c = n.className?.toString() ?: ""
        return when {
            n.isEditable -> "edit"
            c.endsWith("Button") || c.endsWith("ImageButton") -> "button"
            c.endsWith("CheckBox") || c.endsWith("Switch") -> "toggle"
            n.isScrollable -> "list"
            n.isClickable -> "clickable"
            else -> "text"
        }
    }

    // ---------------------------------------------------------------------
    // AKSI
    // ---------------------------------------------------------------------

    private fun element(index: Int): AccessibilityNodeInfo? = lastElements.getOrNull(index)

    suspend fun click(index: Int): String {
        val node = element(index) ?: return "GAGAL: elemen [$index] tidak ada, baca layar ulang"
        // 1) klik node itu atau induk terdekat yang bisa diklik
        var target: AccessibilityNodeInfo? = node
        while (target != null && !target.isClickable) target = target.parent
        if (target != null && target.performAction(AccessibilityNodeInfo.ACTION_CLICK)) {
            return "OK: klik [$index]"
        }
        // 2) cadangan: ketuk koordinat tengah
        val r = Rect().also { node.getBoundsInScreen(it) }
        return if (tap(r.centerX().toFloat(), r.centerY().toFloat())) "OK: ketuk [$index]"
        else "GAGAL: tidak bisa klik [$index]"
    }

    fun typeText(index: Int, text: String): String {
        val node = element(index) ?: return "GAGAL: elemen [$index] tidak ada"
        if (!node.isEditable) return "GAGAL: [$index] bukan kolom input"
        node.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
        val args = Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, text)
        }
        return if (node.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args))
            "OK: ketik di [$index]" else "GAGAL: tidak bisa mengetik di [$index]"
    }

    /** Tekan Enter / tombol kirim di keyboard (Android 11+). */
    fun pressEnter(index: Int): String {
        val node = element(index) ?: return "GAGAL: elemen [$index] tidak ada"
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            val ok = node.performAction(
                AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
            )
            return if (ok) "OK: enter di [$index]" else "GAGAL: enter tidak didukung"
        }
        return "GAGAL: enter butuh Android 11+, klik tombol cari/kirim saja"
    }

    suspend fun scroll(direction: String): String {
        val forward = direction == "down" || direction == "right"
        val scrollable = lastElements.firstOrNull { it.isScrollable }
        if (scrollable != null) {
            val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
            else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
            if (scrollable.performAction(action)) return "OK: scroll $direction"
        }
        // cadangan: gesture geser
        val dm = resources.displayMetrics
        val w = dm.widthPixels.toFloat()
        val h = dm.heightPixels.toFloat()
        val ok = when (direction) {
            "down" -> swipe(w / 2, h * 0.75f, w / 2, h * 0.25f)
            "up" -> swipe(w / 2, h * 0.25f, w / 2, h * 0.75f)
            "right" -> swipe(w * 0.8f, h / 2, w * 0.2f, h / 2)
            else -> swipe(w * 0.2f, h / 2, w * 0.8f, h / 2)
        }
        return if (ok) "OK: geser $direction" else "GAGAL: scroll"
    }

    fun pressKey(key: String): String {
        val action = when (key) {
            "back" -> GLOBAL_ACTION_BACK
            "home" -> GLOBAL_ACTION_HOME
            "recents" -> GLOBAL_ACTION_RECENTS
            "notifications" -> GLOBAL_ACTION_NOTIFICATIONS
            "quick_settings" -> GLOBAL_ACTION_QUICK_SETTINGS
            else -> return "GAGAL: tombol '$key' tidak dikenal"
        }
        return if (performGlobalAction(action)) "OK: tekan $key" else "GAGAL: tekan $key"
    }

    // ---------------------------------------------------------------------
    // GESTURE
    // ---------------------------------------------------------------------

    private suspend fun tap(x: Float, y: Float): Boolean {
        val p = Path().apply { moveTo(x, y) }
        return dispatch(GestureDescription.StrokeDescription(p, 0, 60))
    }

    private suspend fun swipe(x1: Float, y1: Float, x2: Float, y2: Float): Boolean {
        val p = Path().apply { moveTo(x1, y1); lineTo(x2, y2) }
        return dispatch(GestureDescription.StrokeDescription(p, 0, 350))
    }

    private suspend fun dispatch(stroke: GestureDescription.StrokeDescription): Boolean =
        suspendCancellableCoroutine { cont ->
            val gesture = GestureDescription.Builder().addStroke(stroke).build()
            val sent = dispatchGesture(gesture, object : GestureResultCallback() {
                override fun onCompleted(g: GestureDescription?) {
                    if (cont.isActive) cont.resume(true)
                }
                override fun onCancelled(g: GestureDescription?) {
                    if (cont.isActive) cont.resume(false)
                }
            }, null)
            if (!sent && cont.isActive) cont.resume(false)
        }

    // ---------------------------------------------------------------------
    // JENDELA KECIL "TETAP DENGAR" (saat live TikTok)
    // Android membagi mikrofon ke layanan aksesibilitas bila jendelanya ada di paling atas layar,
    // jadi Nona tetap bisa mendengar panggilan walau TikTok sedang memakai mikrofon.
    // ---------------------------------------------------------------------
    private var overlay: View? = null

    val micOverlayShown: Boolean get() = overlay != null

    fun showMicOverlay(position: String) = android.os.Handler(mainLooper).post {
        hideMicOverlayNow()
        try {
            val wm = getSystemService(WINDOW_SERVICE) as WindowManager
            val size = (14 * resources.displayMetrics.density).toInt()
            val v = View(this).apply {
                setBackgroundColor(0x3322E4FF)                     // titik kecil hampir transparan
                importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO_HIDE_DESCENDANTS
            }
            val lp = WindowManager.LayoutParams(size, size,
                WindowManager.LayoutParams.TYPE_ACCESSIBILITY_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE or
                    WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT).apply {
                gravity = when (position) {
                    "kanan_bawah" -> Gravity.BOTTOM or Gravity.END
                    "kiri_atas" -> Gravity.TOP or Gravity.START
                    "kanan_atas" -> Gravity.TOP or Gravity.END
                    else -> Gravity.BOTTOM or Gravity.START
                }
                x = 0; y = 0
                title = "Nona"
            }
            wm.addView(v, lp)
            overlay = v
        } catch (_: Exception) { overlay = null }
    }

    fun hideMicOverlay() = android.os.Handler(mainLooper).post { hideMicOverlayNow() }

    private fun hideMicOverlayNow() {
        overlay?.let { try { (getSystemService(WINDOW_SERVICE) as WindowManager).removeView(it) } catch (_: Exception) {} }
        overlay = null
    }

    // ------------------------------------------------------------------ otomasi berlabel (tanpa nomor elemen)
    private fun labelLc(n: AccessibilityNodeInfo) =
        ((n.text ?: "").toString() + " | " + (n.contentDescription ?: "").toString()).lowercase()

    private fun findNode(root: AccessibilityNodeInfo?, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (root == null) return null
        if (root.isVisibleToUser && match(root)) return root
        for (i in 0 until root.childCount) findNode(root.getChild(i), match)?.let { return it }
        return null
    }

    private suspend fun clickNode(n: AccessibilityNodeInfo): Boolean {
        var t: AccessibilityNodeInfo? = n
        while (t != null && !t.isClickable) t = t.parent
        if (t?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) return true
        val r = Rect(); n.getBoundsInScreen(r)
        return tap(r.exactCenterX(), r.exactCenterY())
    }

    /** Tunggu & klik elemen yang teks/deskripsinya SAMA PERSIS (exact) atau MEMUAT salah satu [labels]. */
    suspend fun clickLabel(labels: List<String>, exact: Boolean, timeoutMs: Long = 4000): Boolean {
        val want = labels.map { it.lowercase() }
        val end = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < end) {
            val n = findNode(rootInActiveWindow) { node ->
                val t = (node.text ?: "").toString().trim().lowercase()
                val d = (node.contentDescription ?: "").toString().trim().lowercase()
                if (exact) want.any { it == t || it == d } else want.any { it in t || it in d }
            }
            if (n != null) return clickNode(n)
            delay(300)
        }
        return false
    }

    /** Semua teks yang terlihat di layar, berurutan dari atas ke bawah. */
    fun screenTexts(): List<String> {
        val out = mutableListOf<String>()
        fun walk(n: AccessibilityNodeInfo?) {
            if (n == null) return
            if (n.isVisibleToUser) {
                val t = (n.text ?: n.contentDescription ?: "").toString().trim()
                if (t.isNotEmpty()) out += t
            }
            for (i in 0 until n.childCount) walk(n.getChild(i))
        }
        walk(rootInActiveWindow)
        return out
    }

    /** Papan ketik (keyboard) sedang tampil — pengguna sedang mengetik / dikte. */
    fun keyboardOpen(): Boolean = try {
        windows.any { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD }
    } catch (_: Exception) { false }

    /** Nomor ayat yang terlihat di layar (teks yang diawali angka, mis. "16 Karena begitu besar…" atau "16"). */
    private fun visibleNumbers(): List<Int> {
        val re = Regex("^\\s*(\\d{1,3})(?![0-9:])")
        return screenTexts().mapNotNull { t -> re.find(t)?.groupValues?.get(1)?.toIntOrNull() }.filter { it in 1..300 }
    }

    /**
     * Gulir daftar ayat ke atas/bawah sampai ayat nomor [n] terlihat (untuk ayat lain di pasal/surah yang sama,
     * tanpa membuka ulang dari awal).
     */
    suspend fun scrollToNumber(n: Int, maxScroll: Int = 40): Boolean {
        var lastSig = ""
        repeat(maxScroll) {
            val nums = visibleNumbers()
            if (n in nums) return true
            val lists = mutableListOf<AccessibilityNodeInfo>()
            fun collect(x: AccessibilityNodeInfo?) { if (x == null) return; if (x.isScrollable && x.isVisibleToUser) lists += x
                for (i in 0 until x.childCount) collect(x.getChild(i)) }
            collect(rootInActiveWindow)
            val list = lists.maxByOrNull { val r = Rect(); it.getBoundsInScreen(r); r.height() } ?: return false
            val forward = nums.isEmpty() || nums.max() < n
            val sig = nums.joinToString(",")
            if (sig == lastSig && it > 0) return false        // sudah mentok, layar tidak berubah
            lastSig = sig
            list.performAction(if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD)
            delay(350)
        }
        return n in visibleNumbers()
    }

    fun hasLabel(label: String, exact: Boolean): Boolean = findNode(rootInActiveWindow) { n ->
        val t = (n.text ?: "").toString().trim().lowercase(); val d = (n.contentDescription ?: "").toString().trim().lowercase()
        if (exact) t == label.lowercase() || d == label.lowercase() else label.lowercase() in labelLc(n)
    } != null

    /** Klik elemen pertama yang teks/deskripsinya cocok dengan [re] (mis. berkas lagu ".mp3"). */
    suspend fun clickMatching(re: Regex): String? {
        val n = findNode(rootInActiveWindow) { re.containsMatchIn(labelLc(it)) } ?: return null
        val name = (n.text ?: n.contentDescription ?: "").toString()
        return if (clickNode(n)) name else null
    }

    /** Cari elemen yang memuat [label] sambil menggulir daftar ke bawah, lalu klik. */
    suspend fun scrollFindClick(label: String, maxScroll: Int = 12): Boolean {
        val l = label.lowercase()
        repeat(maxScroll + 1) {
            findNode(rootInActiveWindow) { l in labelLc(it) }?.let { return clickNode(it) }
            // daftar yang bisa digulir & paling tinggi (bukan baris tab di atas)
            val lists = mutableListOf<AccessibilityNodeInfo>()
            fun collect(n: AccessibilityNodeInfo?) { if (n == null) return; if (n.isScrollable && n.isVisibleToUser) lists += n
                for (i in 0 until n.childCount) collect(n.getChild(i)) }
            collect(rootInActiveWindow)
            val list = lists.maxByOrNull { val r = Rect(); it.getBoundsInScreen(r); r.height() } ?: return false
            if (!list.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD)) return false
            delay(450)
        }
        return false
    }

    /**
     * Pastikan tombol sakelar (mis. "Acak"/"Shuffle") di layar aktif. Mengembalikan hasilnya untuk dibacakan.
     * Status dibaca dari isChecked / stateDescription / label ("nonaktifkan acak" = sudah aktif).
     */
    suspend fun ensureOn(keywords: List<String>): String {
        fun find(n: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
            if (n == null) return null
            val label = ((n.contentDescription ?: "").toString() + " " + (n.text ?: "").toString()).lowercase()
            if (keywords.any { it in label } && n.isVisibleToUser) return n
            for (i in 0 until n.childCount) find(n.getChild(i))?.let { return it }
            return null
        }
        fun isOn(n: AccessibilityNodeInfo): Boolean? {
            if (n.isCheckable) return n.isChecked
            val st = (if (Build.VERSION.SDK_INT >= 30) n.stateDescription?.toString() else null).orEmpty().lowercase()
            val label = (n.contentDescription ?: n.text ?: "").toString().lowercase()
            return when {
                "nonaktif" in st || " off" in " $st" || "mati" in st -> false
                "aktif" in st || " on" in " $st" -> true
                "nonaktifkan" in label || "matikan" in label || "turn off" in label || "disable" in label -> true
                "aktifkan" in label || "turn on" in label || "enable" in label -> false
                else -> null
            }
        }
        var node: AccessibilityNodeInfo? = null
        repeat(10) { if (node == null) { node = find(rootInActiveWindow); if (node == null) delay(400) } }
        val n = node ?: return "tombol acak tidak ditemukan di layar"
        if (isOn(n) == true) return "acak sudah aktif"
        var t: AccessibilityNodeInfo? = n
        while (t != null && !t.isClickable) t = t.parent
        val ok = t?.performAction(AccessibilityNodeInfo.ACTION_CLICK) ?: run {
            val r = Rect(); n.getBoundsInScreen(r); tap(r.exactCenterX(), r.exactCenterY())
        }
        delay(600)
        val after = find(rootInActiveWindow)?.let { isOn(it) }
        return when {
            !ok -> "gagal menekan tombol acak"
            after == false -> "tombol acak sudah ditekan, tapi tampaknya belum aktif"
            else -> "acak diaktifkan"
        }
    }

    /** Paket aplikasi yang sedang tampil (mis. TikTok). */
    fun foregroundPackage(): String = try { rootInActiveWindow?.packageName?.toString().orEmpty() } catch (_: Exception) { "" }

    // ---------------------------------------------------------------------
    // TANGKAPAN LAYAR (untuk sutradara AI, Android 11+)
    // ---------------------------------------------------------------------
    /** Ambil tangkapan layar sebagai Bitmap biasa (bisa diolah). null bila gagal / tidak didukung. */
    suspend fun screenshot(): Bitmap? {
        if (Build.VERSION.SDK_INT < 30) return null
        return suspendCancellableCoroutine { cont ->
            try {
                takeScreenshot(android.view.Display.DEFAULT_DISPLAY, mainExecutor,
                    object : TakeScreenshotCallback {
                        override fun onSuccess(result: ScreenshotResult) {
                            val bmp = try {
                                val hw = Bitmap.wrapHardwareBuffer(result.hardwareBuffer, result.colorSpace)
                                val soft = hw?.copy(Bitmap.Config.ARGB_8888, false)
                                hw?.recycle(); result.hardwareBuffer.close()
                                soft
                            } catch (_: Exception) { null }
                            if (cont.isActive) cont.resume(bmp)
                        }
                        override fun onFailure(errorCode: Int) { if (cont.isActive) cont.resume(null) }
                    })
            } catch (_: Exception) { if (cont.isActive) cont.resume(null) }
        }
    }
}
