package app.omisaur.ear

import android.app.Activity
import android.content.Context
import android.content.Intent
import android.os.Bundle
import android.service.voice.VoiceInteractionService
import android.service.voice.VoiceInteractionSession
import android.service.voice.VoiceInteractionSessionService
import android.speech.RecognitionService
import android.speech.SpeechRecognizer
import android.text.format.DateFormat
import java.util.concurrent.CopyOnWriteArrayList

/** Shared settings. */
object Prefs {
    private fun sp(c: Context) = c.getSharedPreferences("omi", Context.MODE_PRIVATE)
    fun server(c: Context): String = sp(c).getString("server", BuildConfig.DEFAULT_SERVER)!!.trimEnd('/')
    fun secret(c: Context): String = sp(c).getString("secret", "")!!
    fun earbudMic(c: Context): Boolean = sp(c).getBoolean("earbudMic", true)
    /** "Hey aear" wake word (off until you turn it on). */
    fun wake(c: Context): Boolean = sp(c).getBoolean("wake", false)
    fun setWake(c: Context, on: Boolean) = sp(c).edit().putBoolean("wake", on).apply()
    fun set(c: Context, server: String, secret: String, earbudMic: Boolean) =
        sp(c).edit().putString("server", server).putString("secret", secret).putBoolean("earbudMic", earbudMic).apply()
}

/** Tiny in-memory log the setup screen shows (last session's timeline). */
object OmiLog {
    val lines = CopyOnWriteArrayList<String>()
    val listeners = CopyOnWriteArrayList<() -> Unit>()
    private var t0 = System.currentTimeMillis()
    @Volatile var file: java.io.File? = null   // files/omi.log — OPPO throttles logcat, this doesn't drop lines
    fun reset() { lines.clear(); t0 = System.currentTimeMillis() }
    fun log(s: String) {
        val line = String.format("%6.2f  %s", (System.currentTimeMillis() - t0) / 1000.0, s)
        android.util.Log.i("OmiEar", line)
        file?.let { f -> runCatching { if (f.length() > 512_000) f.writeText(""); f.appendText("${stamp()} $line\n") } }
        lines.add(line); while (lines.size > 200) lines.removeAt(0)
        listeners.forEach { it() }
    }
    fun stamp(): String = DateFormat.format("HH:mm:ss", System.currentTimeMillis()).toString()
}

/** Invisible trampoline for earbud double-tap (VOICE_COMMAND) and the assist gesture.
 *  Being a visible activity for a moment is what lets us start a microphone foreground service. */
class TriggerActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // debug builds only: adb shell am start -n app.omisaur.ear/.TriggerActivity --es ask "remind me in 1 minute to stretch"
        val ask = intent?.getStringExtra("ask")
        val src = intent?.action?.substringAfterLast('.') ?: "trigger"
        OmiLog.file = OmiLog.file ?: java.io.File(filesDir, "omi.log")
        OmiLog.log("trigger: ${intent?.action} from ${referrer?.host ?: "?"}")
        when {
            intent?.getBooleanExtra("aear_setup", false) == true -> {}          // onboarding's chooser check, not a request
            // debug: adb shell am start -n app.omisaur.ear/.TriggerActivity --ez dump_wake true
            BuildConfig.DEBUG && intent?.getBooleanExtra("dump_wake", false) == true -> OmiLog.log("wake dump: ${WakeWord.dump(this).length() / 32000} s")
            BuildConfig.DEBUG && ask != null -> Brain.ask(this, ask)
            // No mic permission yet (fresh install): finish onboarding instead of crashing the mic service.
            checkSelfPermission(android.Manifest.permission.RECORD_AUDIO) != android.content.pm.PackageManager.PERMISSION_GRANTED ->
                startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
            else -> OmiService.toggle(this, src)
        }
        finish()
        overridePendingTransition(0, 0)
    }
}

/** Registers Omi as a "digital assistant app" so it can hold the system Assistant role. */
class OmiVoiceInteractionService : VoiceInteractionService()

class OmiSessionService : VoiceInteractionSessionService() {
    override fun onNewSession(args: Bundle?): VoiceInteractionSession = OmiSession(this)
}

class OmiSession(context: Context) : VoiceInteractionSession(context) {
    override fun onShow(args: Bundle?, showFlags: Int) {
        super.onShow(args, showFlags)
        // Hop through an activity: the assistant session window can't start a mic FGS on its own.
        startAssistantActivity(Intent(context, TriggerActivity::class.java).setAction("app.omisaur.ear.ASSIST_SESSION"))
        hide()
    }
}

/** Required by the assistant role. Omi doesn't do dictation for other apps, so it politely declines. */
class OmiRecognitionService : RecognitionService() {
    override fun onStartListening(recognizerIntent: Intent?, listener: Callback?) {
        listener?.error(SpeechRecognizer.ERROR_RECOGNIZER_BUSY)
    }
    override fun onCancel(listener: Callback?) {}
    override fun onStopListening(listener: Callback?) {}
}
