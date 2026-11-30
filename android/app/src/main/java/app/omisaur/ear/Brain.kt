package app.omisaur.ear

import android.content.Context
import android.media.AudioAttributes
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.speech.tts.TextToSpeech
import android.speech.tts.UtteranceProgressListener
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.Locale
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

/**
 * Level 2 (text mode): text → server /turn (OpenAI gpt-6-luna) → phone tools run here → results back →
 * final reply spoken with Android's built-in TTS. Typed asks, reminders, timers and app-agent results all
 * flow through here, one at a time.
 */
object Brain {
    private val http = OkHttpClient.Builder().callTimeout(60, TimeUnit.SECONDS).build()
    private val queue = Executors.newSingleThreadExecutor()
    private val main = Handler(Looper.getMainLooper())
    private var tts: TextToSpeech? = null
    @Volatile private var ttsReady = false
    @Volatile var busy = false; private set
    @Volatile var lastReply = ""; private set

    /** One conversation per device; the server forgets it after 30 idle minutes. */
    private fun session(c: Context) = "dev-" + (Settings.Secure.getString(c.contentResolver, Settings.Secure.ANDROID_ID) ?: "x")

    fun init(c: Context) {
        if (OmiLog.file == null) OmiLog.file = java.io.File(c.filesDir, "omi.log")
        if (tts != null) return
        tts = TextToSpeech(c.applicationContext) { status ->
            ttsReady = status == TextToSpeech.SUCCESS
            tts?.setAudioAttributes(AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            tts?.language = Locale("en", "IN")
            OmiLog.log("tts ready=$ttsReady engine=${tts?.defaultEngine}")
            if (ttsReady) renderCue(c.applicationContext)
        }
    }

    /** Ask Omi something in text (typed, debug, or an [EVENT]). Runs in order on a background thread. */
    fun ask(c: Context, text: String, onDone: () -> Unit = {}) {
        val ctx = c.applicationContext
        init(ctx)
        queue.execute { runTurn(ctx, text, onDone) }
    }

    private fun post(c: Context, body: JSONObject): JSONObject {
        val req = Request.Builder().url("${Prefs.server(c)}/turn").header("x-omi-secret", Prefs.secret(c))
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        http.newCall(req).execute().use { r -> return JSONObject(r.body!!.string()) }
    }

    /** What one spoken or typed turn produced. [after] = actions to run once the answer has been said. */
    class Result(val heard: String, val reply: String, val after: List<() -> Unit>, val empty: Boolean, val failed: Boolean) {
        /** aear asked something back, so the session should listen again. */
        val asks get() = reply.trimEnd().let { it.endsWith("?") || it.endsWith("？") }
    }

    /** Voice turn: [wav] (16 kHz mono PCM16) → server STT + brain → phone tools. The result arrives on the main
     *  thread; the caller speaks it, because it owns the audio route. */
    fun voice(c: Context, wav: ByteArray, onResult: (Result) -> Unit) {
        val ctx = c.applicationContext
        init(ctx)
        queue.execute {
            val body = JSONObject().put("session", session(ctx)).put("app_prefs", AppPrefs.asJson(ctx))
                .put("audio", android.util.Base64.encodeToString(wav, android.util.Base64.NO_WRAP)).put("mime", "audio/wav")
            val res = converse(ctx, body, null)
            main.post { onResult(res) }
        }
    }

    private fun runTurn(c: Context, text: String, onDone: () -> Unit) {
        OmiLog.log("» $text")
        val res = converse(c, JSONObject().put("session", session(c)).put("text", text).put("app_prefs", AppPrefs.asJson(c)), text)
        speak(res.reply) { runAfter(res.after); onDone() }
    }

    fun runAfter(after: List<() -> Unit>) = after.forEach { a -> runCatching(a).onFailure { e -> OmiLog.log("action failed: ${e.message}") } }

    /** Stop talking now (barge-in). */
    fun hush() { runCatching { tts?.stop() } }

    /** One turn against the server, tool round-trips included. [typed] = null means [first] carries audio. */
    private fun converse(c: Context, first: JSONObject, typed: String?): Result {
        busy = true
        val t0 = System.currentTimeMillis()
        val after = ArrayList<() -> Unit>()
        var text = typed ?: ""
        try {
            var r = post(c, first)
            if (typed == null) {
                text = r.optString("heard")
                OmiLog.log("heard (stt ${r.optInt("stt_ms")} ms, total ${System.currentTimeMillis() - t0} ms): $text")
                if (r.optBoolean("empty") || text.isBlank()) return Result("", "", after, empty = true, failed = r.has("error"))
            }
            var hops = 0
            while (!r.optBoolean("done") && hops++ < 6) {
                val calls = r.optJSONArray("phone_calls") ?: JSONArray()
                val results = JSONArray()
                for (i in 0 until calls.length()) {
                    val call = calls.getJSONObject(i)
                    val name = call.getString("name"); val args = call.optJSONObject("args") ?: JSONObject()
                    OmiLog.log("tool → $name $args")
                    val out: JSONObject = when (name) {
                        in PhoneTools.names -> PhoneTools.run(c, name, args)
                        in Actions.names -> Actions.run(c, name, args).also { o -> o.after?.let { after.add(it) } }.json
                        else -> JSONObject().put("error", "unknown phone tool $name")
                    }
                    OmiLog.log("   ← ${out.toString().take(140)}")
                    results.put(JSONObject().put("call_id", call.getString("call_id")).put("output", out.toString()))
                }
                r = post(c, JSONObject().put("session", session(c)).put("tool_results", results))
            }
            val reply = r.optString("reply").trim()
            lastReply = reply
            OmiLog.log("omi (${System.currentTimeMillis() - t0}ms): $reply")
            if (!text.startsWith("[EVENT]")) History.add(c, "user", text)   // events are Omi's own alarms, not the user talking
            if (reply.isNotEmpty()) History.add(c, "model", reply)
            return Result(text, reply, after, empty = false, failed = false)
        } catch (e: Exception) {
            OmiLog.log("brain error: ${e.message}")
            return Result(text, "Sorry, I can't connect right now. Try again in a moment.", after, empty = false, failed = true)
        } finally { busy = false }
    }

    /** The word "Listening" as raw audio (16-bit mono PCM + its sample rate), rendered once with the phone's own
     *  voice, so the session can play it on the earbud call channel right before it starts recording. */
    @Volatile var listeningCue: Pair<ByteArray, Int>? = null; private set
    private fun renderCue(c: Context) {
        val f = java.io.File(c.cacheDir, "cue-listening.wav")
        fun load() = runCatching {
            val b = f.readBytes(); if (b.size < 1000) return@runCatching
            val rate = (b[24].toInt() and 0xff) or ((b[25].toInt() and 0xff) shl 8) or ((b[26].toInt() and 0xff) shl 16)
            var i = 12                                     // walk the chunks to "data"
            while (i + 8 < b.size) {
                val id = String(b, i, 4); val len = (b[i + 4].toInt() and 0xff) or ((b[i + 5].toInt() and 0xff) shl 8) or ((b[i + 6].toInt() and 0xff) shl 16) or ((b[i + 7].toInt() and 0xff) shl 24)
                if (id == "data") { listeningCue = b.copyOfRange(i + 8, minOf(b.size, i + 8 + if (len > 0) len else b.size)) to rate; return@runCatching }
                i += 8 + len
            }
        }
        if (f.exists()) { load(); if (listeningCue != null) return }
        val t = tts ?: return
        t.language = Locale("en", "IN")
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(u: String?) {}
            override fun onDone(u: String?) { if (u == "cue") { load(); OmiLog.log("cue rendered: ${listeningCue?.first?.size ?: 0} bytes @ ${listeningCue?.second} Hz") } }
            @Deprecated("old API") override fun onError(u: String?) {}
        })
        t.synthesizeToFile("Listening", null, f, "cue")
    }

    /** Speak, then run [done] once the voice has finished (so calls/music don't talk over Omi). */
    fun speak(text: String, done: () -> Unit) {
        val t = tts
        if (text.isEmpty() || t == null || !ttsReady) { main.post(done); return }
        if (text.any { it in 'ऀ'..'ॿ' }) t.language = Locale("hi", "IN") else t.language = Locale("en", "IN")
        val id = "omi-${System.nanoTime()}"
        t.setOnUtteranceProgressListener(object : UtteranceProgressListener() {
            override fun onStart(u: String?) {}
            override fun onDone(u: String?) { if (u == id) main.postDelayed(done, 250) }
            @Deprecated("old API") override fun onError(u: String?) { if (u == id) main.post(done) }
        })
        t.speak(text, TextToSpeech.QUEUE_ADD, null, id)
    }
}
