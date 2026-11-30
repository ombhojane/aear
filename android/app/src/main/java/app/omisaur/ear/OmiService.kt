package app.omisaur.ear

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.bluetooth.BluetoothDevice
import android.bluetooth.BluetoothHeadset
import android.bluetooth.BluetoothManager
import android.bluetooth.BluetoothProfile
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.media.AudioAttributes
import android.media.AudioDeviceInfo
import android.media.AudioFocusRequest
import android.media.AudioFormat
import android.media.AudioManager
import android.media.AudioRecord
import android.media.AudioTrack
import android.media.MediaRecorder
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import okhttp3.Call
import okhttp3.Callback
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import okhttp3.Response
import java.io.IOException
import java.io.ByteArrayOutputStream
import java.util.concurrent.LinkedBlockingQueue
import java.util.concurrent.TimeUnit
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.log10
import kotlin.math.min
import kotlin.math.sin

/**
 * One aear conversation = this foreground service, Bolo-style:
 *   trigger (bud long-press / assist / in-app button) → earbud mic opens → chirp → record →
 *   end of speech detected on the phone → one request (server does speech-to-text + brain) →
 *   phone tools run → the answer is spoken → if aear asked something back it listens again, else it closes
 *   and hands the audio back to your music.
 * Trigger again while listening = "I'm done, send it". While aear is talking = interrupt and listen.
 */
class OmiService : Service() {
    companion object {
        private const val ACTION_TOGGLE = "app.omisaur.ear.TOGGLE"
        private const val ACTION_STOP = "app.omisaur.ear.STOP"
        private const val ACTION_ANNOUNCE = "app.omisaur.ear.ANNOUNCE"
        private const val ACTION_WAKE = "app.omisaur.ear.WAKE"
        private const val CHANNEL = "omi"
        private const val NOTIF_ID = 7
        private const val MAX_FOLLOW_UPS = 8
        @Volatile var active = false
        /** idle · opening · listening · thinking · speaking (the home screen shows it). */
        @Volatile var phase = "idle"

        fun toggle(ctx: Context, src: String) {
            ctx.startForegroundService(Intent(ctx, OmiService::class.java).setAction(ACTION_TOGGLE).putExtra("src", src))
        }

        /** Start / stop listening for "Hey aear" (call while the app is on screen: Android only lets a visible app open
         *  the mic in the background). The service then stays up between conversations. */
        fun wake(ctx: Context, on: Boolean) {
            Prefs.setWake(ctx, on)
            if (on || active) ctx.startForegroundService(Intent(ctx, OmiService::class.java).setAction(ACTION_WAKE).putExtra("on", on))
        }
        /** "Hey aear" is armed right now. */
        @Volatile var wakeListening = false

        /** A timer/reminder/alarm/brief fired: aear says it in your ear. */
        fun announce(ctx: Context, event: String, alarm: Boolean) {
            ctx.startForegroundService(Intent(ctx, OmiService::class.java).setAction(ACTION_ANNOUNCE)
                .putExtra("event", event).putExtra("alarm", alarm))
        }
    }

    private val main = Handler(Looper.getMainLooper())
    private lateinit var am: AudioManager
    private var headset: BluetoothHeadset? = null
    private var session: VoiceSession? = null
    private var wake: PowerManager.WakeLock? = null
    private var hotword: WakeWord? = null

    override fun onBind(intent: Intent?): IBinder? = null

    override fun onCreate() {
        super.onCreate()
        am = getSystemService(AudioManager::class.java)
        OmiLog.file = java.io.File(filesDir, "omi.log")
        Brain.init(this)               // warm the voice (and the "Listening" cue) before the first answer needs it
        getSystemService(NotificationManager::class.java).createNotificationChannel(
            NotificationChannel(CHANNEL, "aear conversation", NotificationManager.IMPORTANCE_LOW))
        // The HFP profile lets us answer the earbud's "voice recognition" request (AT+BVRA) and open its mic.
        if (canBluetooth()) runCatching {
            getSystemService(BluetoothManager::class.java).adapter?.getProfileProxy(this, object : BluetoothProfile.ServiceListener {
                override fun onServiceConnected(p: Int, proxy: BluetoothProfile) { headset = proxy as BluetoothHeadset }
                override fun onServiceDisconnected(p: Int) { headset = null }
            }, BluetoothProfile.HEADSET)
        }
    }

    private fun canBluetooth() = checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        // Must go foreground right away, every start. A microphone service without the mic permission is a crash on
        // Android 14+, so announcements (speech only) and a not-yet-onboarded phone use the plain short type.
        val micOk = checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED
        val needsMic = intent?.action != ACTION_ANNOUNCE && intent?.action != ACTION_STOP
        if (!goForeground(mic = micOk && (needsMic || session?.closed == false || wakeListening))) { stopSelf(); return START_NOT_STICKY }
        if (needsMic && !micOk) {
            OmiLog.log("no microphone permission → onboarding")
            runCatching { startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)) }
            shutDown(); return START_NOT_STICKY
        }
        val src = intent?.getStringExtra("src") ?: "?"
        val cur = session?.takeIf { !it.closed }
        when (intent?.action) {
            ACTION_ANNOUNCE -> {
                val event = intent.getStringExtra("event") ?: return START_NOT_STICKY
                OmiLog.log("⏰ $event")
                Brain.ask(this, event) { if (session?.closed != false) shutDown() }
            }
            ACTION_STOP -> { OmiLog.log("⏹ notification → stop"); if (cur != null) cur.end(sound = true) else { Prefs.setWake(this, false); stopHotword(); shutDown() } }
            ACTION_WAKE -> if (intent.getBooleanExtra("on", false)) {
                // Called while aear is on screen: if already listening, just re-open the mic so Android doesn't silence it.
                val h = hotword
                if (cur == null) { if (h != null && h.isRunning) { goForeground(mic = true); h.reopenMic() } else startHotword() }
            } else { stopHotword(); if (cur == null) shutDown() }
            else -> if (cur != null) cur.onTrigger(src) else startSession(src)
        }
        return START_NOT_STICKY
    }

    private fun startSession(src: String) {
        stopHotword()                  // one mic owner at a time
        OmiLog.reset()
        OmiLog.log("▶ $src → aear (${OmiLog.stamp()})")
        session = VoiceSession().also { it.start() }
    }

    private fun startHotword() {
        if (!Prefs.wake(this)) return
        val w = hotword ?: WakeWord(this, wantBuds = ::budsIdle, route = ::routeWake, verify = ::verifyWake) { _ ->
            main.post { if (session?.closed != false) startSession("wake") }
        }.also { hotword = it }
        wakeListening = w.start()
        if (wakeListening) { active = false; phase = "idle"; goForeground(mic = true) } else shutDown()
    }

    private fun stopHotword() { wakeListening = false; hotword?.stop() }

    /** Wake second stage: the server transcribes the 3 s candidate clip and says whether it was "Hey aear". */
    private val wakeHttp = OkHttpClient.Builder().callTimeout(6, TimeUnit.SECONDS).build()
    private fun verifyWake(wav: ByteArray, local: String, done: (Boolean) -> Unit) {
        val body = org.json.JSONObject().put("audio", android.util.Base64.encodeToString(wav, android.util.Base64.NO_WRAP)).put("local", local)
        val req = Request.Builder().url("${Prefs.server(this)}/wake/verify").header("x-omi-secret", Prefs.secret(this))
            .post(body.toString().toRequestBody("application/json".toMediaType())).build()
        wakeHttp.newCall(req).enqueue(object : Callback {
            override fun onFailure(call: Call, e: IOException) { OmiLog.log("wake: check failed (${e.message})"); done(false) }
            override fun onResponse(call: Call, response: Response) {
                val j = runCatching { org.json.JSONObject(response.body?.string().orEmpty()) }.getOrNull()
                OmiLog.log("wake: server heard “${j?.optString("heard")}” → ${j?.optBoolean("wake")}")
                done(j?.optBoolean("wake") == true)
            }
        })
    }

    // "Hey aear" through the earbuds: their mic is at your mouth (room floor −72 dB vs up to −4 dB on a phone next to a
    // TV). Only while nothing is playing: holding the earbud mic open turns music into call-quality audio.
    private var wakeRouted = false
    private fun budsMic(): AudioDeviceInfo? = am.availableCommunicationDevices.firstOrNull {
        it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
    }
    private fun budsIdle(): Boolean = Prefs.earbudMic(this) && budsMic() != null &&
        !am.isMusicActive && am.mode != AudioManager.MODE_IN_CALL && am.mode != AudioManager.MODE_RINGTONE
    private fun routeWake(buds: Boolean) {
        if (buds) { am.mode = AudioManager.MODE_IN_COMMUNICATION; budsMic()?.let { am.setCommunicationDevice(it) }; wakeRouted = true }
        else if (wakeRouted) { am.clearCommunicationDevice(); am.mode = AudioManager.MODE_NORMAL; wakeRouted = false }
    }

    /** A conversation ended: go back to waiting for "Hey aear" if it's on, else stop the service. */
    private fun idle() { if (Prefs.wake(this) && WakeModel.ready(this)) startHotword() else shutDown() }

    private fun goForeground(mic: Boolean): Boolean {
        val stop = PendingIntent.getService(this, 1, Intent(this, OmiService::class.java).setAction(ACTION_STOP),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        val n = Notification.Builder(this, CHANNEL)
            .setSmallIcon(R.drawable.aear_mono)
            .setContentTitle(if (wakeListening && session?.closed != false) "Say “Hello aear”" else "aear is listening")
            .setContentText(if (wakeListening && session?.closed != false) "Listening for the wake word on this phone, nothing leaves it"
                else "Stop talking and it answers. Tap the bud again to send now.")
            .setOngoing(true)
            .addAction(Notification.Action.Builder(null, if (wakeListening && session?.closed != false) "Turn off" else "Stop", stop).build())
            .build()
        return runCatching {
            startForeground(NOTIF_ID, n, if (mic) ServiceInfo.FOREGROUND_SERVICE_TYPE_MICROPHONE else ServiceInfo.FOREGROUND_SERVICE_TYPE_SHORT_SERVICE)
        }.onFailure { OmiLog.log("can't start foreground (${if (mic) "mic" else "short"}): ${it.message?.take(120)}") }.isSuccess
    }

    override fun onTimeout(startId: Int, fgsType: Int) { OmiLog.log("short service timeout"); session?.end(sound = false) ?: shutDown() }

    private fun shutDown() {
        active = false; phase = "idle"
        wake?.let { if (it.isHeld) it.release() }
        stopForeground(STOP_FOREGROUND_REMOVE)
        stopSelf()
    }

    override fun onDestroy() {
        session?.end(sound = false)
        hotword?.release(); wakeListening = false
        runCatching { headset?.let { getSystemService(BluetoothManager::class.java).adapter?.closeProfileProxy(BluetoothProfile.HEADSET, it) } }
        super.onDestroy()
    }

    // ------------------------------------------------------------------ one conversation
    inner class VoiceSession {
        @Volatile var closed = false
        private val useBuds = Prefs.earbudMic(this@OmiService)
        private var focus: AudioFocusRequest? = null
        private var player: Player? = null
        private var recorder: AudioRecord? = null
        @Volatile private var micOn = false
        private var pcm = ByteArrayOutputStream()
        private var vad = Vad()
        private var vrDevice: BluetoothDevice? = null
        private var routed = false
        private var followUps = 0
        private var saidListening = false
        private var ignoreUntil = 0L
        private var retried = false
        private var generation = 0          // bumps when a reply is abandoned (interrupt/stop)
        private val tStart = System.currentTimeMillis()

        fun start() {
            active = true
            wake = getSystemService(PowerManager::class.java)
                .newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "aear:session").apply { acquire(5 * 60_000L) }
            requestFocus()                     // pauses music for the length of the chat
            openRoute { listen(followUp = false) }
            main.postDelayed(capper, 180_000)
        }

        private val capper = Runnable { if (!closed) { OmiLog.log("3 min cap → closing"); end(sound = true) } }

        /** Bud long-press / button while a session is running. */
        fun onTrigger(src: String) {
            when (phase) {
                // Tap while listening: "I'm done, send it". But a tap before you've said anything (common right after
                // aear answers, when you tap to reply) just means "I'm here": keep listening instead of closing.
                "listening" -> if (vad.voiced >= 3) { OmiLog.log("⏎ $src → send now"); stopListening(force = true) }
                    else OmiLog.log("⏎ $src → already listening, go ahead")
                "speaking" -> { OmiLog.log("✋ $src → interrupt"); generation++; Brain.hush(); openRoute { listen(followUp = true) } }
                else -> { OmiLog.log("⏹ $src → stop"); generation++; end(sound = true) }
            }
        }

        // ---- audio route: earbud mic over Bluetooth HFP (SCO), or the phone mic
        private fun requestFocus() {
            val attrs = AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build()
            focus = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
                .setAudioAttributes(attrs).setOnAudioFocusChangeListener { }.build()
            am.requestAudioFocus(focus!!)
        }

        @Suppress("MissingPermission")
        private fun openRoute(waited: Int = 0, then: () -> Unit) {
            phase = "opening"
            // The HFP proxy connects asynchronously when the service is created; give it up to ~400 ms.
            if (useBuds && canBluetooth() && headset == null && waited < 5) { main.postDelayed({ openRoute(waited + 1, then) }, 80); return }
            val dev = if (useBuds && canBluetooth()) runCatching { headset?.connectedDevices?.firstOrNull() }.getOrNull() else null
            if (!useBuds || (dev == null && sco() == null)) { OmiLog.log("mic: phone"); routed = false; then(); return }
            val t0 = System.currentTimeMillis()
            // Answer/raise the earbud's voice-recognition request: closes the 5 s BVRA window the Bluetooth stack
            // otherwise holds after a long-press (presses in it are dropped) and brings up the earbud mic.
            if (dev != null) {
                val ok = runCatching { headset?.startVoiceRecognition(dev) == true }.getOrDefault(false)
                if (ok) vrDevice = dev
                OmiLog.log("voice recognition on ${dev.name}: ${if (ok) "started" else "not started"}")
            }
            am.mode = AudioManager.MODE_IN_COMMUNICATION
            sco()?.let { OmiLog.log("earbud mic: ${it.productName} (${if (am.setCommunicationDevice(it)) "routed" else "route failed"})") }
            routed = true
            // wait (≤1.5 s) until the SCO link is really up, or the first words go to the phone mic / nowhere
            val poll = object : Runnable {
                override fun run() {
                    if (closed) return
                    val up = runCatching { dev != null && headset?.isAudioConnected(dev) == true }.getOrDefault(false) ||
                        am.communicationDevice?.type.let { it == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it == AudioDeviceInfo.TYPE_BLE_HEADSET }
                    val waited = System.currentTimeMillis() - t0
                    if ((up && waited > 250) || waited > 1500) { OmiLog.log("route ready +$waited ms (sco=$up)"); then() }
                    else main.postDelayed(this, 80)
                }
            }
            main.postDelayed(poll, 80)
        }

        private fun sco(): AudioDeviceInfo? = am.availableCommunicationDevices.firstOrNull {
            it.type == AudioDeviceInfo.TYPE_BLUETOOTH_SCO || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET
        }

        @Suppress("MissingPermission")
        private fun closeRoute() {
            player?.release(); player = null
            if (!routed) return
            routed = false
            vrDevice?.let { d -> runCatching { headset?.stopVoiceRecognition(d) } }
            vrDevice = null
            am.clearCommunicationDevice()
            am.mode = AudioManager.MODE_NORMAL
        }

        private fun tones(): Player {
            val want = routed
            player?.let { if (it.sco == want) return it; it.release() }
            return Player(want).also { it.start(); player = it }
        }

        // ---- listening: 16 kHz mono PCM16, 50 ms frames, end of speech found on the phone
        @Suppress("MissingPermission")
        private fun listen(followUp: Boolean) {
            if (closed) return
            phase = "listening"
            pcm = ByteArrayOutputStream(); vad = Vad(if (followUp) 15_000 else 10_000)
            // The "go ahead" cue, like an assistant's: a clear rising beep, and on the first turn the word "Listening".
            // Recording starts now but everything before the cue ends is thrown away, so the cue never lands in the request.
            val p = tones()
            var cueMs = if (followUp) p.again() else p.listening()
            if (!followUp && !saidListening) Brain.listeningCue?.let { (pcmCue, rate) -> cueMs += p.speech(pcmCue, rate); saidListening = true }
            ignoreUntil = System.currentTimeMillis() + cueMs + 120
            val rate = 16000
            val min = AudioRecord.getMinBufferSize(rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT)
            val source = if (routed) MediaRecorder.AudioSource.VOICE_COMMUNICATION else MediaRecorder.AudioSource.VOICE_RECOGNITION
            val rec = try { AudioRecord(source, rate, AudioFormat.CHANNEL_IN_MONO, AudioFormat.ENCODING_PCM_16BIT, maxOf(min, 6400)) }
                catch (e: Exception) { OmiLog.log("mic failed: ${e.message}"); fail(); return }
            if (rec.state != AudioRecord.STATE_INITIALIZED) { OmiLog.log("mic not initialised (permission?)"); rec.release(); fail(); return }
            recorder = rec; micOn = true
            rec.startRecording()
            val gen = generation
            Thread({
                val buf = ByteArray(1600)              // 50 ms
                while (micOn) {
                    var got = 0
                    while (micOn && got < buf.size) { val n = rec.read(buf, got, buf.size - got); if (n <= 0) break; got += n }
                    if (got <= 0) continue
                    val frame = buf.copyOf(got)
                    main.post { if (micOn && gen == generation) onFrame(frame) }
                }
            }, "aear-mic").start()
        }

        private fun onFrame(frame: ByteArray) {
            if (closed || phase != "listening") return
            if (System.currentTimeMillis() < ignoreUntil) return
            pcm.write(frame)
            when (vad.feed(peakDb(frame))) {
                Vad.Verdict.DONE -> stopListening(force = false)
                Vad.Verdict.NOTHING -> stopListening(force = false)
                Vad.Verdict.MORE -> {}
            }
        }

        private fun stopMic() {
            micOn = false
            recorder?.let { runCatching { it.stop() }; it.release() }
            recorder = null
        }

        private fun stopListening(force: Boolean) {
            if (phase != "listening") return
            stopMic()
            OmiLog.log("heard ${pcm.size() / 32} ms · ${vad.summary()}")
            if (!vad.spoke && !(force && vad.voiced >= 3)) {
                OmiLog.log("nothing said → closing")
                end(sound = true); return
            }
            send(wav(pcm.toByteArray()))
        }

        // ---- thinking → speaking
        private fun send(wav: ByteArray) {
            phase = "thinking"
            tones().thinking()
            val gen = generation
            // Speak over normal Bluetooth audio (A2DP, full quality): let the earbud mic go while the server thinks.
            main.postDelayed({ if (gen == generation && phase == "thinking") closeRoute() }, 250)
            Brain.voice(this@OmiService, wav) { res -> if (gen == generation && !closed) onResult(res) }
        }

        private fun onResult(res: Brain.Result) {
            if (res.empty) {
                OmiLog.log(if (res.failed) "speech-to-text failed" else "no words in it")
                phase = "speaking"; closeRoute()
                val gen = generation
                val line = if (res.failed) "Sorry, I can't connect right now." else "Sorry, I didn't catch that."
                Brain.speak(line) {
                    if (gen != generation || closed) return@speak
                    if (!res.failed && !retried) { retried = true; openRoute { listen(followUp = true) } } else end(sound = false)
                }
                return
            }
            retried = false
            phase = "speaking"
            closeRoute()
            val gen = generation
            Brain.speak(res.reply) {
                if (gen != generation || closed) return@speak
                // Keep the conversation open (15 s for a follow-up) unless the answer launched something that needs
                // the audio or the screen (a call, music, maps): then get out of its way.
                if (!res.failed && res.after.isEmpty() && followUps++ < MAX_FOLLOW_UPS) openRoute { listen(followUp = true) }
                else end(sound = false, after = res.after)
            }
        }

        fun fail() { tones().oops(); end(sound = false, linger = 600) }

        fun end(sound: Boolean, after: List<() -> Unit> = emptyList(), linger: Long = 350) {
            if (closed) return
            closed = true
            main.removeCallbacks(capper)
            stopMic()
            if (sound) tones().bye()
            main.postDelayed({
                closeRoute()
                focus?.let { am.abandonAudioFocusRequest(it) }   // music resumes
                // actions that need the audio/screen free (calls, music, opening apps) go last
                if (after.isNotEmpty()) main.postDelayed({ Brain.runAfter(after) }, 350)
                OmiLog.log("idle (${(System.currentTimeMillis() - tStart) / 1000.0}s)")
                if (session === this) session = null
                idle()
            }, if (sound) linger else 120)
        }
    }

    // ------------------------------------------------------------------ end of speech (ported from Bolo)
    /**
     * Tuned on a real OPPO in a real room for Bolo (paytm-hackathon BoloScreen.tsx), per 50 ms slice of PEAK dBFS:
     *   floor   20th percentile of the last 2.5 s, learnt for 0.6 s; dead-silent wake-up slices are ignored
     *   level   smoothed 50/50 (one spike is a dropped tray, not a word)
     *   spoke   2 clear slices (+15 dB over the room) and 5 voiced (+9 dB)
     *   done    1.2 s under both the room band and your own voice less 8 dB (0.9 s in Bolo; earbud mics need more)
     *   waits   [quietCapMs] for you to start: 10 s when you open aear, 15 s for a follow-up; 30 s hard cap
     */
    class Vad(private val quietCapMs: Long = 10_000) {
        enum class Verdict { MORE, DONE, NOTHING }
        private val win = ArrayList<Double>()
        private val ownLevels = ArrayList<Double>()
        private var floor = -60.0; private var level = -90.0
        private var strong = 0; var voiced = 0; private set
        private var ageMs = 0L; private var lastVoiceAt = 0L
        val spoke get() = strong >= 2 && voiced >= 5

        fun feed(raw: Double): Verdict {
            ageMs += 50
            if (raw > -89) { win.add(raw); if (win.size > 50) win.removeAt(0); floor = pct(win, 0.2) }
            val db = maxOf(raw, -90.0)
            level = if (level <= -89) db else level * 0.5 + db * 0.5
            if (ageMs < 600 || win.size < 6) return Verdict.MORE
            val isVoiced = level > floor + 9
            if (raw > floor + 15) strong++
            if (isVoiced) { voiced++; ownLevels.add(level); if (ownLevels.size > 40) ownLevels.removeAt(0) }
            val own = if (spoke) pct(ownLevels, 0.5) - 8 else Double.NEGATIVE_INFINITY
            if (level >= maxOf(floor + 9, own)) lastVoiceAt = ageMs
            return when {
                spoke && ageMs - lastVoiceAt >= 1_200 -> Verdict.DONE
                ageMs > 30_000 -> if (spoke) Verdict.DONE else Verdict.NOTHING
                !spoke && ageMs > quietCapMs -> Verdict.NOTHING
                else -> Verdict.MORE
            }
        }
        fun summary() = "floor ${floor.toInt()} dB, voiced $voiced, strong $strong, spoke $spoke"
        private fun pct(xs: List<Double>, p: Double): Double {
            if (xs.isEmpty()) return -60.0
            val s = xs.sorted(); return s[min(s.size - 1, (s.size * p).toInt())]
        }
    }

    private fun peakDb(frame: ByteArray): Double {
        var peak = 0; var i = 0
        while (i + 1 < frame.size) { val s = abs(((frame[i + 1].toInt() shl 8) or (frame[i].toInt() and 0xff)).toShort().toInt()); if (s > peak) peak = s; i += 2 }
        return if (peak == 0) -160.0 else 20 * log10(peak / 32768.0)
    }

    private fun wav(pcm: ByteArray, rate: Int = 16000): ByteArray {
        val out = ByteArrayOutputStream(44 + pcm.size)
        fun i32(v: Int) { out.write(v and 0xff); out.write(v shr 8 and 0xff); out.write(v shr 16 and 0xff); out.write(v shr 24 and 0xff) }
        fun i16(v: Int) { out.write(v and 0xff); out.write(v shr 8 and 0xff) }
        out.write("RIFF".toByteArray()); i32(36 + pcm.size); out.write("WAVE".toByteArray())
        out.write("fmt ".toByteArray()); i32(16); i16(1); i16(1); i32(rate); i32(rate * 2); i16(2); i16(16)
        out.write("data".toByteArray()); i32(pcm.size); out.write(pcm)
        return out.toByteArray()
    }

    // ------------------------------------------------------------------ earcons (24 kHz PCM16)
    class Player(val sco: Boolean) {
        private val rate = 24000
        private val q = LinkedBlockingQueue<ByteArray>()
        @Volatile private var running = true
        private val track: AudioTrack = AudioTrack.Builder()
            .setAudioAttributes(AudioAttributes.Builder()
                .setUsage(if (sco) AudioAttributes.USAGE_VOICE_COMMUNICATION else AudioAttributes.USAGE_ASSISTANT)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH).build())
            .setAudioFormat(AudioFormat.Builder().setSampleRate(rate).setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                .setChannelMask(AudioFormat.CHANNEL_OUT_MONO).build())
            .setTransferMode(AudioTrack.MODE_STREAM)
            .setBufferSizeInBytes(maxOf(AudioTrack.getMinBufferSize(rate, AudioFormat.CHANNEL_OUT_MONO, AudioFormat.ENCODING_PCM_16BIT), rate / 5 * 2))
            .build()

        fun start() {
            track.play()
            Thread({
                while (running) {
                    val b = try { q.poll(100, TimeUnit.MILLISECONDS) } catch (_: InterruptedException) { null } ?: continue
                    track.write(b, 0, b.size)
                }
            }, "aear-tones").start()
        }
        fun release() { running = false; q.clear(); runCatching { track.stop() }; runCatching { track.release() } }

        /** Queue a tone sequence; returns how long it plays, in ms. */
        private fun tones(notes: DoubleArray, dur: Double, vol: Double): Int {
            val per = (rate * dur).toInt()
            val out = ByteArray(per * notes.size * 2)
            for ((k, f) in notes.withIndex()) for (i in 0 until per) {
                val env = min(1.0, i / 120.0) * min(1.0, (per - i) / 600.0)
                val v = (sin(2 * PI * f * i / rate) * env * vol * 32767).toInt()
                val idx = (k * per + i) * 2
                out[idx] = (v and 0xff).toByte(); out[idx + 1] = ((v shr 8) and 0xff).toByte()
            }
            q.offer(out)
            return (notes.size * dur * 1000).toInt()
        }
        /** Queue recorded speech (16-bit mono PCM at [srcRate]); returns its length in ms. */
        fun speech(pcm: ByteArray, srcRate: Int): Int {
            val n = pcm.size / 2
            if (n == 0 || srcRate <= 0) return 0
            val outN = (n.toLong() * rate / srcRate).toInt()
            val out = ByteArray(outN * 2)
            for (i in 0 until outN) {                       // linear resample to the track's 24 kHz
                val pos = i.toDouble() * srcRate / rate; val a = pos.toInt().coerceAtMost(n - 1); val b = (a + 1).coerceAtMost(n - 1); val fr = pos - a
                fun at(k: Int) = ((pcm[k * 2 + 1].toInt() shl 8) or (pcm[k * 2].toInt() and 0xff)).toShort().toInt()
                val v = (at(a) * (1 - fr) + at(b) * fr).toInt()
                out[i * 2] = (v and 0xff).toByte(); out[i * 2 + 1] = ((v shr 8) and 0xff).toByte()
            }
            q.offer(out)
            return (outN * 1000L / rate).toInt()
        }
        fun listening() = tones(doubleArrayOf(660.0, 990.0), 0.09, 0.5)     // rising: go ahead
        fun again() = tones(doubleArrayOf(880.0, 1100.0), 0.06, 0.4)        // short rising: your turn again
        fun thinking() = tones(doubleArrayOf(990.0, 660.0), 0.06, 0.3)      // falling: got it
        fun bye() = tones(doubleArrayOf(880.0, 587.0), 0.07, 0.3)
        fun oops() = tones(doubleArrayOf(300.0, 220.0), 0.12, 0.4)
    }
}
