package app.omisaur.ear

import android.app.Activity
import android.content.Intent
import android.media.AudioFormat
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.ParcelFileDescriptor
import android.speech.RecognitionListener
import android.speech.RecognizerIntent
import android.speech.SpeechRecognizer
import org.json.JSONArray
import org.json.JSONObject
import java.io.File

/**
 * Debug-only speech-to-text lab. Streams each WAV in files/stt/ (adb push) at real-time speed into Android's
 * recognizer and records transcript + latency after the last word. Writes files/stt/results-<variant>.json.
 *   adb shell am start -n app.omisaur.ear/.SttLab --es variant ondevice-switch
 * variants: default (Google speech service) · ondevice · ondevice-switch (hi-IN with en-IN code-switching)
 */
class SttLab : Activity() {
    private val main = Handler(Looper.getMainLooper())
    private lateinit var variant: String
    private val results = JSONArray()
    private lateinit var files: List<File>
    private var i = 0
    private var forceLang: String? = null

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (!BuildConfig.DEBUG) { finish(); return }
        variant = intent.getStringExtra("variant") ?: "default"
        val dir = File(getExternalFilesDir(null), "stt")
        files = dir.listFiles { f -> f.name.endsWith(".wav") }?.sortedBy { it.name } ?: emptyList()
        OmiLog.log("stt lab: ${files.size} files, variant=$variant, ondevice available=${SpeechRecognizer.isOnDeviceRecognitionAvailable(this)}")
        forceLang = intent.getStringExtra("lang")
        if (variant == "support" || variant == "download") {
            // which languages the on-device recognizer has / can get; "download" asks it to fetch --es lang
            val r = SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
            val q = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).putExtra(RecognizerIntent.EXTRA_LANGUAGE, forceLang ?: "en-IN")
            if (variant == "download") { r.triggerModelDownload(q); OmiLog.log("stt lab: asked to download ${forceLang ?: "en-IN"}") }
            r.checkRecognitionSupport(q, mainExecutor, object : android.speech.RecognitionSupportCallback {
                override fun onSupportResult(s: android.speech.RecognitionSupport) {
                    OmiLog.log("stt support: installed=${s.installedOnDeviceLanguages} pending=${s.pendingOnDeviceLanguages} supported=${s.supportedOnDeviceLanguages.take(40)}")
                    r.destroy(); finish()
                }
                override fun onError(e: Int) { OmiLog.log("stt support error $e"); r.destroy(); finish() }
            })
            return
        }
        next()
    }

    private fun next() {
        if (i >= files.size) {
            File(getExternalFilesDir(null), "stt/results-$variant.json").writeText(results.toString(2))
            OmiLog.log("stt lab done → results-$variant.json"); finish(); return
        }
        val f = files[i++]
        val id = f.nameWithoutExtension
        val lang = forceLang ?: if (id.startsWith("en")) "en-IN" else "hi-IN"
        val rec = when (variant) {
            "ondevice", "ondevice-switch" -> SpeechRecognizer.createOnDeviceSpeechRecognizer(this)
            else -> SpeechRecognizer.createSpeechRecognizer(this)
        }
        val (read, write) = ParcelFileDescriptor.createPipe()
        val req = Intent(RecognizerIntent.ACTION_RECOGNIZE_SPEECH).apply {
            putExtra(RecognizerIntent.EXTRA_LANGUAGE_MODEL, RecognizerIntent.LANGUAGE_MODEL_FREE_FORM)
            putExtra(RecognizerIntent.EXTRA_LANGUAGE, lang)
            putExtra(RecognizerIntent.EXTRA_PARTIAL_RESULTS, true)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE, read)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_CHANNEL_COUNT, 1)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_ENCODING, AudioFormat.ENCODING_PCM_16BIT)
            putExtra(RecognizerIntent.EXTRA_AUDIO_SOURCE_SAMPLING_RATE, 16000)
            if (variant == "ondevice-switch") {
                putExtra(RecognizerIntent.EXTRA_ENABLE_LANGUAGE_SWITCH, RecognizerIntent.LANGUAGE_SWITCH_BALANCED)
                putStringArrayListExtra(RecognizerIntent.EXTRA_LANGUAGE_SWITCH_ALLOWED_LANGUAGES, arrayListOf("hi-IN", "en-IN"))
            }
            if (variant != "default") putExtra(RecognizerIntent.EXTRA_PREFER_OFFLINE, true)
        }
        var tEnd = 0L; var firstPartial = -1L; var done = false
        val t0 = System.currentTimeMillis()
        fun finishOne(text: String, err: String?) {
            if (done) return; done = true
            val now = System.currentTimeMillis()
            results.put(JSONObject().put("id", id).put("lang", lang).put("text", text).put("error", err ?: JSONObject.NULL)
                .put("after_end_ms", if (tEnd > 0) now - tEnd else -1).put("first_partial_ms", firstPartial).put("total_ms", now - t0))
            OmiLog.log("stt $id [$lang] ${if (tEnd > 0) now - tEnd else -1}ms → ${err ?: text}")
            runCatching { rec.destroy() }; runCatching { read.close() }
            main.postDelayed({ next() }, 400)
        }
        rec.setRecognitionListener(object : RecognitionListener {
            override fun onResults(b: Bundle?) = finishOne(b?.getStringArrayList(SpeechRecognizer.RESULTS_RECOGNITION)?.firstOrNull() ?: "", null)
            override fun onPartialResults(b: Bundle?) { if (firstPartial < 0) firstPartial = System.currentTimeMillis() - t0 }
            override fun onError(e: Int) = finishOne("", "error $e")
            override fun onReadyForSpeech(p: Bundle?) {}
            override fun onBeginningOfSpeech() {}
            override fun onRmsChanged(v: Float) {}
            override fun onBufferReceived(b: ByteArray?) {}
            override fun onEndOfSpeech() {}
            override fun onEvent(t: Int, p: Bundle?) {}
        })
        rec.startListening(req)
        // feed PCM at real-time speed like a live mic, then 1.2 s of silence, then close
        Thread {
            val pcm = f.readBytes().let { it.copyOfRange(44, it.size) }
            ParcelFileDescriptor.AutoCloseOutputStream(write).use { out ->
                var o = 0
                while (o < pcm.size) { val n = minOf(1280, pcm.size - o); out.write(pcm, o, n); o += n; Thread.sleep(40) }
                tEnd = System.currentTimeMillis()
                val sil = ByteArray(1280)
                repeat(30) { runCatching { out.write(sil) }; Thread.sleep(40) }
            }
        }.start()
        main.postDelayed({ finishOne("", "timeout") }, 15_000)
    }
}
