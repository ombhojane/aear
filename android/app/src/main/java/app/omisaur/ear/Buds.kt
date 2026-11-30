package app.omisaur.ear

import android.bluetooth.BluetoothManager
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.media.AudioDeviceInfo
import android.media.AudioManager
import okhttp3.OkHttpClient
import okhttp3.Request
import java.io.File
import java.util.concurrent.TimeUnit
import kotlin.math.max
import kotlin.math.min

/** Which earbuds are connected, what brand they are, and a picture of them. */
object Buds {
    /** Visual identity for the drawn fallback: case/bud colours and the wordmark printed on the case. */
    data class Brand(val wordmark: String, val case: Long, val bud: Long, val ink: Long)
    data class Info(val name: String, val brand: Brand, val battery: Int?)

    private val GENERIC = Brand("", 0xFF2C2C2E, 0xFF3A3A3C, 0xFFE5E5EA)
    private val BRANDS: List<Pair<Regex, Brand>> = listOf(
        Regex("airdopes|rockerz|nirvana|immortal|\\bboat\\b") to Brand("boAt", 0xFF1D1D1F, 0xFF2A2A2D, 0xFFE4002B),
        Regex("realme") to Brand("realme", 0xFF2B2B2B, 0xFF333333, 0xFFFFC915),
        Regex("oneplus|nord buds") to Brand("OnePlus", 0xFFF2F2F2, 0xFFE8E8E8, 0xFFEB0029),
        Regex("galaxy buds|samsung") to Brand("SAMSUNG", 0xFF2D2E32, 0xFF3A3B40, 0xFFF5F5F7),
        Regex("airpods|beats") to Brand("", 0xFFFAFAFA, 0xFFF5F5F5, 0xFFC7C7CC),
        Regex("nothing|cmf") to Brand("Nothing", 0xFFEDEDED, 0xFFE0E0E0, 0xFFD71921),
        Regex("\\bjbl\\b|tune|wave buds") to Brand("JBL", 0xFF1A1A1A, 0xFF262626, 0xFFFF5A00),
        Regex("\\bsony\\b|^wf-|^wh-|linkbuds") to Brand("SONY", 0xFF1C1C1E, 0xFF2A2A2C, 0xFFF5F5F7),
        Regex("\\bnoise\\b|buds vs|buds x") to Brand("noise", 0xFF1E1E1E, 0xFF2B2B2B, 0xFFF5F5F7),
        Regex("enco|\\boppo\\b") to Brand("OPPO", 0xFFF7F7F7, 0xFFEDEDED, 0xFF046A38),
        Regex("redmi|xiaomi|\\bmi\\b") to Brand("Redmi", 0xFFFFFFFF, 0xFFF0F0F0, 0xFFFF6900),
        Regex("boult") to Brand("BOULT", 0xFF111111, 0xFF1F1F1F, 0xFFFF3B30),
        Regex("pixel buds") to Brand("Google", 0xFFF3F1EC, 0xFFE9E6DF, 0xFF4285F4),
        Regex("\\bbose\\b") to Brand("BOSE", 0xFF1A1A1A, 0xFF262626, 0xFFF5F5F7),
        Regex("marshall") to Brand("Marshall", 0xFF141414, 0xFF222222, 0xFFC9A96E),
        Regex("skullcandy") to Brand("Skullcandy", 0xFF151515, 0xFF222222, 0xFFF5F5F7),
        Regex("\\bmivi\\b") to Brand("Mivi", 0xFF1A1A1A, 0xFF262626, 0xFFFFC107),
        Regex("ptron") to Brand("pTron", 0xFF151515, 0xFF222222, 0xFF00B2FF),
        Regex("croma") to Brand("Croma", 0xFF1E1E1E, 0xFF2A2A2A, 0xFF00E9BF),
    )

    fun brandFor(name: String): Brand {
        val n = name.lowercase()
        return BRANDS.firstOrNull { it.first.containsMatchIn(n) }?.second
            ?: GENERIC.copy(wordmark = name.split(' ').firstOrNull()?.takeIf { it.length in 2..10 } ?: "")
    }

    @Suppress("MissingPermission")
    fun connected(c: Context): Info? {
        val am = c.getSystemService(AudioManager::class.java)
        val name = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .firstOrNull { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }
            ?.productName?.toString()?.takeIf { it.isNotBlank() } ?: return null
        val battery = runCatching {
            c.getSystemService(BluetoothManager::class.java).adapter.bondedDevices.firstOrNull { it.name == name }
                ?.let { d -> d.javaClass.getMethod("getBatteryLevel").invoke(d) as Int }?.takeIf { it in 0..100 }
        }.getOrNull()
        return Info(name, brandFor(name), battery)
    }

    // ------------------------------------------------------------------ product art
    private val http = OkHttpClient.Builder().callTimeout(25, TimeUnit.SECONDS).build()
    private fun slug(s: String) = s.lowercase().replace(Regex("[^a-z0-9]+"), "-").trim('-')

    /** Cached cut-out picture of this model, fetching + processing it on first use. Call off the main thread. */
    fun art(c: Context, name: String): Bitmap? {
        val dir = File(c.filesDir, "art").apply { mkdirs() }
        val file = File(dir, slug(name) + ".v2.png")
        if (file.exists()) return BitmapFactory.decodeFile(file.path)
        val miss = File(dir, slug(name) + ".miss")
        if (miss.exists() && System.currentTimeMillis() - miss.lastModified() < 6 * 3_600_000) return null
        val req = Request.Builder().url("${Prefs.server(c)}/device-art?name=${android.net.Uri.encode(name)}")
            .header("x-omi-secret", Prefs.secret(c)).build()
        val (bytes, alpha) = runCatching {
            http.newCall(req).execute().use { r -> if (!r.isSuccessful) null else r.body!!.bytes() to (r.header("x-art-alpha") == "1") }
        }.getOrNull() ?: run { miss.writeText(""); return null }
        var bmp = BitmapFactory.decodeByteArray(bytes, 0, bytes.size) ?: return null
        bmp = downscale(bmp, 900)
        if (!alpha) bmp = knockOutBackdrop(bmp)
        bmp = trim(bmp)
        file.outputStream().use { bmp.compress(Bitmap.CompressFormat.PNG, 100, it) }
        return bmp
    }

    fun forget(c: Context) { File(c.filesDir, "art").listFiles()?.forEach { it.delete() } }

    private fun downscale(b: Bitmap, maxSide: Int): Bitmap {
        val s = maxSide.toFloat() / max(b.width, b.height)
        return if (s >= 1f) b.copy(Bitmap.Config.ARGB_8888, true)
        else Bitmap.createScaledBitmap(b, (b.width * s).toInt(), (b.height * s).toInt(), true).copy(Bitmap.Config.ARGB_8888, true)
    }

    /** Store photos sit on white. Flood-fill from the edges through near-white, low-saturation pixels and
     *  fade them out by brightness — pure white vanishes, the soft grey floor shadow stays as a real shadow. */
    private fun knockOutBackdrop(b: Bitmap): Bitmap {
        val w = b.width; val h = b.height
        val px = IntArray(w * h); b.getPixels(px, 0, w, 0, 0, w, h)
        fun lum(p: Int) = ((p shr 16 and 255) * 299 + (p shr 8 and 255) * 587 + (p and 255) * 114) / 1000
        fun sat(p: Int): Int { val r = p shr 16 and 255; val g = p shr 8 and 255; val bl = p and 255; return max(r, max(g, bl)) - min(r, min(g, bl)) }
        fun bg(p: Int) = lum(p) > 200 && sat(p) < 24
        val seen = BooleanArray(w * h)
        val stack = IntArray(w * h); var sp = 0
        fun push(i: Int) { if (!seen[i] && bg(px[i])) { seen[i] = true; stack[sp++] = i } }
        for (x in 0 until w) { push(x); push((h - 1) * w + x) }
        for (y in 0 until h) { push(y * w); push(y * w + w - 1) }
        while (sp > 0) {
            val i = stack[--sp]; val x = i % w; val y = i / w
            if (x > 0) push(i - 1); if (x < w - 1) push(i + 1); if (y > 0) push(i - w); if (y < h - 1) push(i + w)
        }
        for (i in px.indices) if (seen[i]) {
            val a = ((250 - lum(px[i])) * 255 / 50).coerceIn(0, 255) / 2   // greys → soft translucent shadow
            px[i] = (a shl 24) or (px[i] and 0xFFFFFF)
        }
        b.setHasAlpha(true)   // decoded from an RGB PNG/JPEG: without this, the alpha we wrote is ignored
        b.setPixels(px, 0, w, 0, 0, w, h)
        return b
    }

    private fun trim(b: Bitmap): Bitmap {
        val w = b.width; val h = b.height
        val px = IntArray(w * h); b.getPixels(px, 0, w, 0, 0, w, h)
        var l = w; var t = h; var r = -1; var bo = -1
        for (y in 0 until h) for (x in 0 until w) if ((px[y * w + x] ushr 24) > 24) { l = min(l, x); r = max(r, x); t = min(t, y); bo = max(bo, y) }
        if (r < 0) return b
        val pad = 8
        val x0 = max(0, l - pad); val y0 = max(0, t - pad)
        return Bitmap.createBitmap(b, x0, y0, min(w, r + pad) - x0, min(h, bo + pad) - y0)
    }
}
