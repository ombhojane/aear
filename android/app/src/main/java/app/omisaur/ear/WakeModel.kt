package app.omisaur.ear

import android.content.Context
import okhttp3.OkHttpClient
import okhttp3.Request
import org.json.JSONObject
import java.io.File
import java.util.concurrent.TimeUnit

/**
 * The on-device "Hey aear" model (Kroko streaming English recognizer via sherpa-onnx, ~70 MB, non-commercial licence: see server/models/asr). Not bundled in the APK: fetched from the
 * aear server in the background the first time the app opens, or whenever it is missing. Settings shows the state.
 */
object WakeModel {
    enum class State { MISSING, DOWNLOADING, READY, FAILED }
    @Volatile var state = State.MISSING; private set
    @Volatile var percent = 0; private set
    @Volatile var error = ""; private set
    private const val VERSION = "kroko-en-2025-08-06"

    fun dir(c: Context) = File(c.filesDir, "wake/$VERSION")
    private fun manifest(c: Context) = File(dir(c), "manifest.json")

    /** Ready = manifest present and every file in it has the expected size. */
    fun ready(c: Context): Boolean = runCatching {
        val m = JSONObject(manifest(c).readText()).getJSONArray("files")
        (0 until m.length()).all { i -> m.getJSONObject(i).let { f -> File(dir(c), f.getString("name")).length() == f.getLong("size") } }
    }.getOrDefault(false)

    fun file(c: Context, name: String) = File(dir(c), name).absolutePath

    /** Start (or no-op) the background download. Safe to call on every app open. */
    fun ensure(c: Context) {
        val ctx = c.applicationContext
        if (state == State.DOWNLOADING) return
        if (ready(ctx)) { state = State.READY; percent = 100; return }
        state = State.DOWNLOADING; percent = 0; error = ""
        Thread({ runCatching { download(ctx) }.onFailure { e ->
            error = e.message ?: "download failed"; state = State.FAILED
            OmiLog.log("wake model download failed: $error")
        } }, "aear-wake-model").start()
    }

    private val http = OkHttpClient.Builder().connectTimeout(10, TimeUnit.SECONDS).readTimeout(60, TimeUnit.SECONDS).build()

    private fun get(c: Context, name: String, range: String? = null): okhttp3.Response {
        val b = Request.Builder().url("${Prefs.server(c)}/models/asr/$name").header("x-omi-secret", Prefs.secret(c))
        if (range != null) b.header("range", range)
        val r = http.newCall(b.build()).execute()
        if (!r.isSuccessful) { r.close(); error("server said ${r.code} for $name") }
        return r
    }

    private const val CHUNK = 8L * 1024 * 1024   // Cloud Run caps a response at 32 MB: fetch big files in 8 MB ranges

    private fun download(c: Context) {
        val d = dir(c).apply { mkdirs() }
        val m = get(c, "manifest.json").use { it.body!!.string() }
        val files = JSONObject(m).getJSONArray("files")
        val total = (0 until files.length()).sumOf { files.getJSONObject(it).getLong("size") }
        var done = 0L
        OmiLog.log("wake model: downloading ${total / 1_000_000} MB")
        for (i in 0 until files.length()) {
            val f = files.getJSONObject(i); val name = f.getString("name"); val size = f.getLong("size")
            val out = File(d, name)
            if (out.length() == size) { done += size; continue }
            val tmp = File(d, "$name.part")
            if (tmp.length() > size) tmp.delete()
            done += tmp.length()                     // resume where a dropped download stopped
            while (tmp.length() < size) {
                val from = tmp.length(); val to = minOf(size, from + CHUNK) - 1
                get(c, name, "bytes=$from-$to").use { r ->
                    r.body!!.byteStream().use { input -> java.io.FileOutputStream(tmp, true).use { o ->
                        val buf = ByteArray(64 * 1024)
                        while (true) { val n = input.read(buf); if (n < 0) break; o.write(buf, 0, n); done += n; percent = (done * 100 / total).toInt() }
                    } }
                }
            }
            if (tmp.length() != size) error("$name came out ${tmp.length()} of $size bytes")
            tmp.renameTo(out)
        }
        manifest(c).writeText(m)   // written last: its presence means "complete"
        percent = 100; state = State.READY
        OmiLog.log("wake model: ready")
        // older model versions: gone
        File(c.filesDir, "wake").listFiles()?.filter { it.name != VERSION }?.forEach { it.deleteRecursively() }
        File(c.filesDir, "kws").deleteRecursively()   // the old keyword-spotter model (replaced 30 Nov 2026)
        // "Hey aear" was already switched on and only waited for the model: start listening (works while the app is open)
        if (Prefs.wake(c)) android.os.Handler(android.os.Looper.getMainLooper()).post { runCatching { OmiService.wake(c, true) } }
    }
}
