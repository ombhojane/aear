package app.omisaur.ear

import android.annotation.SuppressLint
import android.content.Context
import android.media.AudioFormat
import android.media.AudioRecord
import android.media.MediaRecorder
import com.k2fsa.sherpa.onnx.EndpointConfig
import com.k2fsa.sherpa.onnx.EndpointRule
import com.k2fsa.sherpa.onnx.FeatureConfig
import com.k2fsa.sherpa.onnx.OnlineModelConfig
import com.k2fsa.sherpa.onnx.OnlineRecognizer
import com.k2fsa.sherpa.onnx.OnlineRecognizerConfig
import com.k2fsa.sherpa.onnx.OnlineTransducerModelConfig
import java.io.File
import kotlin.math.abs
import kotlin.math.log10

/**
 * "Hey aear", fully on the phone, nothing sent anywhere until it's heard.
 *
 * A streaming speech recognizer (Kroko English zipformer, via sherpa-onnx) turns what the PHONE mic hears into text,
 * and the text is matched against how people actually say the name ("hey ear", "hi air", "hey aear"). Picked on
 * 30 Nov 2026 after a bake-off on omi's real phone-mic recording: the 3.3M keyword spotter and Moonshine-tiny heard
 * nothing useful; Kroko heard "Hey ear, hey ear". To keep the battery cost down the recognizer only runs while
 * someone is talking: a loudness gate (room floor + 10 dB, 0.5 s pre-roll) feeds it, otherwise it idles.
 * The phone mic, not the earbuds: holding the earbud mic open all the time drops music to call quality.
 */
class WakeWord(
    private val c: Context,
    /** true = listen through the earbud mic right now (buds connected, nothing playing). */
    private val wantBuds: () -> Boolean = { false },
    /** Open (true) / release (false) the earbud mic route. */
    private val route: (Boolean) -> Unit = {},
    /** Second stage: send a short candidate clip (WAV) to the server to confirm; call back with true if it's "Hey aear". */
    private val verify: (ByteArray, String, (Boolean) -> Unit) -> Unit = { _, _, done -> done(false) },
    private val onWake: (String) -> Unit,
) {
    companion object {
        /** "hey ear", "hi air", "he ear", "high air", "hey aear"… but not "higher", "here" or "hey, here is". */
        // "Hello aear" is the dependable one: the local model hears omi's "hello" every time and the name as
        // here/ear/air/hear. "Hey/hi" only count with ear/air ("hey, here is…" is ordinary speech).
        val PHRASE = Regex("\\b(hey|hi|he|hay|high|heya)\\s*(ear|air|aear|aer|ayer|eer|eir)\\b|\\b(hello|hallo|helo)\\s*(a\\s*)?(ear|air|aear|here|hear|year|aer|ayer|eer)\\b")

        /** Debug: the last 20 s the wake listener heard, to tune on a real voice. */
        private val ring = ShortArray(16000 * 20); @Volatile private var ringPos = 0L
        fun dump(c: Context): File {
            val n = minOf(ringPos, ring.size.toLong()).toInt(); val start = ((ringPos - n) % ring.size).toInt()
            val pcm = java.io.ByteArrayOutputStream(n * 2)
            for (i in 0 until n) { val v = ring[(start + i) % ring.size].toInt(); pcm.write(v and 0xff); pcm.write(v shr 8 and 0xff) }
            val body = pcm.toByteArray(); val out = java.io.ByteArrayOutputStream()
            fun i32(v: Int) { out.write(v and 0xff); out.write(v shr 8 and 0xff); out.write(v shr 16 and 0xff); out.write(v shr 24 and 0xff) }
            fun i16(v: Int) { out.write(v and 0xff); out.write(v shr 8 and 0xff) }
            out.write("RIFF".toByteArray()); i32(36 + body.size); out.write("WAVE".toByteArray()); out.write("fmt ".toByteArray())
            i32(16); i16(1); i16(1); i32(16000); i32(32000); i16(2); i16(16); out.write("data".toByteArray()); i32(body.size); out.write(body)
            return File(c.filesDir, "wake-dump.wav").apply { writeBytes(out.toByteArray()) }
        }

        /** Loose first stage: short utterances that MIGHT be the name. omi's "Hello aear" through the buds came out as
         *  "hello here", "hello i", "appear" locally, while the cloud heard "Hello, Air". These go to verification. */
        private val CANDIDATE = Regex("\\b(hey|hi|he|hay|high|heya|hello|hallo|ok|okay|a)\\b.*\\b(ear|air|aear|aer|ayer|eer|eir|here|hear|i|ir|er|year|yeah|there)\\b")
        private val CANDIDATE_ALONE = setOf("appear", "a pier", "here", "hear", "hello", "hello i", "hey", "hi", "air", "ear")
        fun candidate(text: String): Boolean =
            text in CANDIDATE_ALONE || (text.split(" ").size <= 4 && CANDIDATE.containsMatchIn(text))

        /** The last 3 s the wake mic heard, always kept: a candidate is checked on exactly what was said. */
        private val recent = ShortArray(16000 * 3); private var recentPos = 0L
        private fun recentWav(): ByteArray {
            val n = minOf(recentPos, recent.size.toLong()).toInt(); val start = ((recentPos - n) % recent.size).toInt()
            val out = java.io.ByteArrayOutputStream(44 + n * 2)
            fun i32(v: Int) { out.write(v and 0xff); out.write(v shr 8 and 0xff); out.write(v shr 16 and 0xff); out.write(v shr 24 and 0xff) }
            fun i16(v: Int) { out.write(v and 0xff); out.write(v shr 8 and 0xff) }
            out.write("RIFF".toByteArray()); i32(36 + n * 2); out.write("WAVE".toByteArray()); out.write("fmt ".toByteArray())
            i32(16); i16(1); i16(1); i32(16000); i32(32000); i16(2); i16(16); out.write("data".toByteArray()); i32(n * 2)
            for (i in 0 until n) { val v = recent[(start + i) % recent.size].toInt(); out.write(v and 0xff); out.write(v shr 8 and 0xff) }
            return out.toByteArray()
        }

        fun normalise(t: String) = t.lowercase().replace(Regex("[^a-z ]"), " ").replace(Regex("\\s+"), " ").trim()
    }

    @Volatile private var running = false
    @Volatile private var reopen = false
    @Volatile private var verifying = false
    private var lastVerify = 0L
    /** Android hands a background app's mic all zeros (it only allows it if listening began while aear was on screen). */
    @Volatile var silenced = false; private set
    /** Re-create the recorder now (call while aear is on screen) without reloading the 70 MB model. */
    fun reopenMic() { reopen = true }
    private var thread: Thread? = null
    val isRunning get() = running

    fun start(): Boolean {
        if (running) return true
        if (!WakeModel.ready(c)) { OmiLog.log("wake: model not downloaded yet"); return false }
        running = true
        thread = Thread({ runCatching { loop() }.onFailure { OmiLog.log("wake: stopped (${it.message})") }; running = false }, "aear-wake")
            .apply { priority = Thread.MIN_PRIORITY + 1; start() }
        return true
    }

    fun stop() { running = false; thread?.join(800); thread = null }

    /** The recognizer stays loaded between conversations (loading the 70 MB model takes 9–15 s on the phone). */
    private var asr: OnlineRecognizer? = null
    fun release() { stop(); asr?.release(); asr = null }

    @SuppressLint("MissingPermission")
    private fun loop() {
        val t0 = System.currentTimeMillis()
        val cfg = OnlineRecognizerConfig().apply {
            featConfig = FeatureConfig().apply { sampleRate = 16000; featureDim = 80 }
            modelConfig = OnlineModelConfig().apply {
                transducer = OnlineTransducerModelConfig().apply {
                    encoder = WakeModel.file(c, "encoder.onnx"); decoder = WakeModel.file(c, "decoder.onnx"); joiner = WakeModel.file(c, "joiner.onnx")
                }
                tokens = WakeModel.file(c, "tokens.txt"); numThreads = 1; provider = "cpu"; modelType = ""   // "" = from the model's metadata
            }
            enableEndpoint = true
            endpointConfig = EndpointConfig().apply {
                rule1 = EndpointRule(false, 1.2f, 0f)
                rule2 = EndpointRule(true, 0.6f, 0f)    // (must contain speech, trailing silence s, min length s)
                rule3 = EndpointRule(false, 0f, 8f)
            }
            decodingMethod = "greedy_search"
        }
        val loaded = asr != null
        val asr = asr ?: OnlineRecognizer(null, cfg).also { asr = it }
        var stream = asr.createStream("")
        val rate = 16000
        var buds = false
        fun openMic(): AudioRecord {
            buds = wantBuds(); route(buds)
            // earbud mic (Bluetooth SCO) comes through the voice-call path; the phone mic through the recognition path
            val r = AudioRecord(if (buds) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION, rate, AudioFormat.CHANNEL_IN_MONO,
                AudioFormat.ENCODING_PCM_16BIT, maxOf(AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT), 6400))
            if (r.state != AudioRecord.STATE_INITIALIZED) { r.release(); error("mic busy") }
            r.startRecording(); return r
        }
        var rec = runCatching { openMic() }.getOrElse { route(false); throw it }
        OmiLog.log("wake: listening for “Hey aear” on the ${if (buds) "earbud" else "phone"} mic (${if (loaded) "model already loaded" else "loaded in ${System.currentTimeMillis() - t0} ms"})")
        var tRoute = System.currentTimeMillis()

        val buf = ShortArray(1600)                         // 100 ms
        val preRoll = ArrayDeque<FloatArray>()             // 0.5 s before the gate opens, so "hey" isn't clipped
        val floorWin = ArrayDeque<Double>()                // last 3 s of chunk peaks → room floor
        var openUntil = 0L; var gateOpen = false; var fed = false
        var tStat = System.currentTimeMillis(); var decodeNs = 0L; var speechMs = 0; var zeroMs = 0
        var routeVotes = 0; var uttMs = 0
        val checks = ArrayDeque<Long>()                    // when we asked the server, for a budget
        try {
            while (running) {
                // every 2 s: music started/stopped or buds (dis)connected → switch between earbud and phone mic
                // (must hold for 3 checks in a row: a video's pauses made it flap between mics every few seconds)
                if (System.currentTimeMillis() - tRoute > 2_000) {
                    tRoute = System.currentTimeMillis()
                    routeVotes = if (wantBuds() != buds) routeVotes + 1 else 0
                    if (routeVotes >= 3) { routeVotes = 0; reopen = true }
                }
                if (reopen) {
                    reopen = false; runCatching { rec.stop() }; rec.release(); rec = openMic(); zeroMs = 0; silenced = false; floorWin.clear()
                    stream.release(); stream = asr.createStream(""); fed = false
                    OmiLog.log("wake: now on the ${if (buds) "earbud" else "phone"} mic")
                }
                val n = rec.read(buf, 0, buf.size)
                if (n <= 0) continue
                var peak = 0
                val f = FloatArray(n) { i -> val s = buf[i].toInt(); if (abs(s) > peak) peak = abs(s); s / 32768f }
                if (BuildConfig.DEBUG) for (i in 0 until n) { ring[(ringPos % ring.size).toInt()] = buf[i]; ringPos++ }
                for (i in 0 until n) { recent[(recentPos % recent.size).toInt()] = buf[i]; recentPos++ }
                val db = if (peak == 0) -96.0 else 20 * log10(peak / 32768.0)
                zeroMs = if (peak == 0) zeroMs + 100 else 0
                if (zeroMs >= 3_000 && !silenced) { silenced = true; OmiLog.log("wake: Android is silencing the mic (listening began while aear was off screen) — open aear to re-arm") }
                if (peak != 0) silenced = false
                floorWin.addLast(db); if (floorWin.size > 30) floorWin.removeFirst()
                val floor = floorWin.sorted()[floorWin.size / 5]
                val now = System.currentTimeMillis()
                // Earbud mic = near-field: the wearer's own voice peaks around -10..-2 dB while a TV or other people stay
                // below about -20 dB, so an absolute bar isolates YOU. The phone mic only has the relative bar.
                val bar = if (buds) maxOf(floor + 10, -16.0) else floor + 10
                if (db > bar && db > -50) openUntil = now + (if (buds) 700 else 1_000)

                if (now < openUntil) {
                    if (!gateOpen) { gateOpen = true; preRoll.forEach { stream.acceptWaveform(it, rate) }; preRoll.clear() }
                    stream.acceptWaveform(f, rate); fed = true; speechMs += 100; uttMs += 100
                } else {
                    if (gateOpen) { gateOpen = false; stream.acceptWaveform(FloatArray(9600), rate) }   // flush the tail
                    preRoll.addLast(f); if (preRoll.size > 5) preRoll.removeFirst()
                }
                if (fed) {
                    val t = System.nanoTime()
                    while (asr.isReady(stream)) asr.decode(stream)
                    decodeNs += System.nanoTime() - t
                    val text = normalise(asr.getResult(stream).text)
                    if (text.isNotEmpty() && PHRASE.containsMatchIn(text)) {
                        OmiLog.log("wake: heard “$text”")
                        running = false
                        onWake(text)
                        break
                    }
                    if (asr.isEndpoint(stream) || (!gateOpen && now > openUntil + 600)) {
                        while (checks.isNotEmpty() && now - checks.first() > 600_000) checks.removeFirst()
                        val words = if (text.isEmpty()) 0 else text.split(" ").size
                        // Short utterance (0.3–2.5 s, ≤4 words): the local model often mishears the name ("higher",
                        // "hello here", nothing at all), so ask the server. Over 12 checks in 10 min (a TV is on) → only on a local match.
                        val short = uttMs in 300..2_500 && words <= 4 && (checks.size < 12 || candidate(text))
                        if (short && !verifying && now - lastVerify > 2_500) {
                            verifying = true; lastVerify = now; checks.addLast(now)
                            OmiLog.log("wake: maybe (${uttMs} ms) “$text” → checking")
                            verify(recentWav(), text) { yes ->
                                verifying = false
                                if (yes && running) { OmiLog.log("wake: confirmed"); running = false; onWake(text) }
                            }
                        } else if (text.isNotEmpty()) OmiLog.log("wake: (not it, ${uttMs} ms) “$text”")
                        stream.release(); stream = asr.createStream(""); fed = false; uttMs = 0
                    }
                }
                if (now - tStat > 30_000) {
                    OmiLog.log("wake: 30 s · speech ${speechMs / 1000.0} s · ${decodeNs / 1_000_000} ms decoding · floor ${floor.toInt()} dB")
                    tStat = now; decodeNs = 0; speechMs = 0
                }
            }
        } finally {
            runCatching { rec.stop() }; rec.release()
            stream.release()
            route(false)
        }
    }
}
