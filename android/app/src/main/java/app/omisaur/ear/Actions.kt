package app.omisaur.ear

import android.Manifest
import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.ContentValues
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.PixelFormat
import android.hardware.camera2.CameraCharacteristics
import android.hardware.camera2.CameraManager
import android.media.AudioManager
import android.net.Uri
import android.os.Handler
import android.os.Looper
import android.provider.CalendarContract
import android.provider.ContactsContract.CommonDataKinds.Phone
import android.provider.Settings
import android.service.notification.NotificationListenerService
import android.service.notification.StatusBarNotification
import android.telecom.TelecomManager
import android.telephony.SmsManager
import android.view.KeyEvent
import android.view.View
import android.view.WindowManager
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** A tool's answer to Gemini, plus (optionally) something to do once Omi has finished talking and
 *  released the audio — calls, music and app launches must not fight the Omi session for the mic/speaker. */
class Outcome(val json: JSONObject, val after: (() -> Unit)? = null)

object Actions {
    val names = setOf("find_contact", "call_contact", "send_sms", "whatsapp_message", "media_control", "set_volume",
        "torch", "calendar_events", "add_calendar_event", "read_notifications", "open_app", "navigate", "play_media",
        "do_in_app", "continue_task")

    private val zone get() = ZoneId.systemDefault()
    private val timeFmt = DateTimeFormatter.ofPattern("h:mm a")

    fun run(c: Context, name: String, a: JSONObject): Outcome = try {
        when (name) {
            "find_contact" -> need(c, Manifest.permission.READ_CONTACTS, "Contacts") ?: Outcome(JSONObject().put("matches", contactsJson(findContacts(c, a.optString("name")))))
            "call_contact" -> need(c, Manifest.permission.READ_CONTACTS, "Contacts") ?: need(c, Manifest.permission.CALL_PHONE, "Phone calls") ?: call(c, a)
            "send_sms" -> need(c, Manifest.permission.READ_CONTACTS, "Contacts") ?: need(c, Manifest.permission.SEND_SMS, "SMS") ?: sms(c, a)
            "whatsapp_message" -> need(c, Manifest.permission.READ_CONTACTS, "Contacts") ?: whatsapp(c, a)
            "media_control" -> media(c, a.optString("action"))
            "set_volume" -> volume(c, a)
            "torch" -> torch(c, a.optBoolean("on", true))
            "calendar_events" -> need(c, Manifest.permission.READ_CALENDAR, "Calendar") ?: calendarEvents(c, a.optString("date"))
            "add_calendar_event" -> need(c, Manifest.permission.WRITE_CALENDAR, "Calendar") ?: addEvent(c, a)
            "read_notifications" -> notifications(c, a.optString("filter"), a.optDouble("hours", 3.0))
            "open_app" -> openApp(c, a.optString("name"))
            "navigate" -> navigate(c, a.optString("destination"), a.optString("mode"))
            "play_media" -> playMedia(c, a.optString("query"), a.optString("app"))
            "do_in_app" -> Outcome(AgentRunner.start(c, a.optString("app"), a.optString("task")))
            "continue_task" -> Outcome(AgentRunner.answer(a.optString("answer")))
            else -> Outcome(err("unknown action $name"))
        }
    } catch (e: Exception) { Outcome(err(e.message ?: e.javaClass.simpleName)) }

    private fun err(m: String) = JSONObject().put("error", m)
    private fun need(c: Context, perm: String, label: String): Outcome? =
        if (c.checkSelfPermission(perm) == PackageManager.PERMISSION_GRANTED) null
        else Outcome(JSONObject().put("error", "permission_missing").put("permission", label)
            .put("fix", "Open the aear app and allow $label."))

    // ------------------------------------------------------------------ contacts
    data class Num(val number: String, val label: String, val primary: Boolean)
    data class Contact(val name: String, val numbers: List<Num>)

    fun findContacts(c: Context, query: String): List<Contact> {
        if (query.isBlank()) return emptyList()
        val uri = Uri.withAppendedPath(Phone.CONTENT_FILTER_URI, Uri.encode(query.trim()))
        val byId = LinkedHashMap<Long, Pair<String, MutableList<Num>>>()
        c.contentResolver.query(uri, arrayOf(Phone.CONTACT_ID, Phone.DISPLAY_NAME, Phone.NUMBER, Phone.TYPE, Phone.LABEL, Phone.IS_SUPER_PRIMARY),
            null, null, null)?.use { cur ->
            while (cur.moveToNext()) {
                val id = cur.getLong(0); val name = cur.getString(1) ?: continue; val num = cur.getString(2) ?: continue
                val label = Phone.getTypeLabel(c.resources, cur.getInt(3), cur.getString(4) ?: "").toString().lowercase()
                val list = byId.getOrPut(id) { name to mutableListOf() }.second
                if (list.none { digits(it.number).takeLast(10) == digits(num).takeLast(10) }) list.add(Num(num, label, cur.getInt(5) == 1))
            }
        }
        val q = query.trim().lowercase()
        return byId.values.map { Contact(it.first, it.second) }
            .sortedWith(compareByDescending<Contact> { it.name.lowercase() == q }.thenByDescending { it.name.lowercase().startsWith(q) })
            .take(6)
    }

    private fun digits(s: String) = s.filter { it.isDigit() }
    private fun contactsJson(list: List<Contact>) = JSONArray().apply {
        list.forEach { ct -> put(JSONObject().put("name", ct.name).put("numbers", JSONArray().apply {
            ct.numbers.forEach { put(JSONObject().put("number", it.number).put("label", it.label)) } })) }
    }

    /** One clear number for `name`, or an "ask the user" answer listing the options. */
    private fun resolve(c: Context, name: String, number: String?): Pair<String, String>? =
        if (!number.isNullOrBlank()) (name to number) else {
            val found = findContacts(c, name)
            val q = name.trim().lowercase()
            val exact = found.filter { it.name.lowercase() == q }
            val pick = when {
                found.size == 1 -> found[0]
                exact.size == 1 -> exact[0]
                else -> null
            }
            pick?.let { ct ->
                val n = ct.numbers.firstOrNull { it.primary } ?: ct.numbers.firstOrNull { it.label == "mobile" }
                    ?: ct.numbers.singleOrNull()
                n?.let { ct.name to it.number }
            }
        }

    private fun ambiguous(c: Context, name: String): Outcome {
        val found = findContacts(c, name)
        return if (found.isEmpty()) Outcome(JSONObject().put("error", "no contact matching '$name'"))
        else Outcome(JSONObject().put("needs_choice", true).put("options", contactsJson(found))
            .put("say", "Ask which one, briefly, using first names and labels; then retry with the chosen number."))
    }

    private fun call(c: Context, a: JSONObject): Outcome {
        val name = a.optString("name")
        val (who, number) = resolve(c, name, a.optString("number")) ?: return ambiguous(c, name)
        return Outcome(JSONObject().put("ok", true).put("calling", who).put("number", number)
            .put("say", "Say only: Calling ${who.substringBefore(' ')}.")) {
            c.getSystemService(TelecomManager::class.java).placeCall(Uri.fromParts("tel", number, null), null)
        }
    }

    private fun sms(c: Context, a: JSONObject): Outcome {
        val to = a.optString("to"); val msg = a.optString("message")
        val (who, number) = (if (to.any { it.isDigit() } && digits(to).length >= 6) to to to else resolve(c, to, a.optString("number")))
            ?: return ambiguous(c, to)
        if (!a.optBoolean("confirmed")) return Outcome(JSONObject().put("ready", true).put("to", who).put("number", number)
            .put("message", msg).put("say", "Read the message back in one line and ask 'send it?'. Do not send yet."))
        val sm = c.getSystemService(SmsManager::class.java)
        sm.sendMultipartTextMessage(number, null, sm.divideMessage(msg), null, null)
        return Outcome(JSONObject().put("ok", true).put("sent_to", who))
    }

    private fun whatsapp(c: Context, a: JSONObject): Outcome {
        val to = a.optString("to"); val msg = a.optString("message")
        val (who, number) = resolve(c, to, a.optString("number")) ?: return ambiguous(c, to)
        if (!a.optBoolean("confirmed")) return Outcome(JSONObject().put("ready", true).put("to", who).put("message", msg)
            .put("say", "Read it back in one line and ask 'send it?'."))
        var d = digits(number).trimStart('0')
        if (d.length == 10) d = "91$d"
        val pkg = listOf("com.whatsapp", "com.whatsapp.w4b").firstOrNull { installed(c, it) }
            ?: return Outcome(err("WhatsApp isn't installed"))
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("https://api.whatsapp.com/send?phone=$d&text=${Uri.encode(msg)}")).setPackage(pkg)
        // The user already said yes: open the prefilled chat, tap Send ourselves, verify, fall back to the agent.
        return Outcome(JSONObject().put("ok", true).put("sending_to", who)
            .put("say", "Say only: Sending it to <first name>. A confirmation follows as an [EVENT].")) { Finish.whatsappSend(c, intent, who, msg) }
    }

    private fun installed(c: Context, pkg: String) = runCatching { c.packageManager.getPackageInfo(pkg, 0); true }.getOrDefault(false)

    // ------------------------------------------------------------------ media / volume / torch
    private fun mediaKey(c: Context, code: Int) {
        val am = c.getSystemService(AudioManager::class.java)
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_DOWN, code))
        am.dispatchMediaKeyEvent(KeyEvent(KeyEvent.ACTION_UP, code))
    }

    private fun media(c: Context, action: String): Outcome {
        val code = when (action.lowercase()) {
            "play", "resume" -> KeyEvent.KEYCODE_MEDIA_PLAY
            "pause", "stop" -> KeyEvent.KEYCODE_MEDIA_PAUSE
            "next", "skip" -> KeyEvent.KEYCODE_MEDIA_NEXT
            "previous", "back" -> KeyEvent.KEYCODE_MEDIA_PREVIOUS
            else -> return Outcome(err("action must be play, pause, next or previous"))
        }
        // pause right away (music is ducked by Omi anyway); everything else once Omi lets go of the audio
        return if (code == KeyEvent.KEYCODE_MEDIA_PAUSE) { mediaKey(c, code); Outcome(JSONObject().put("ok", true).put("done", "paused")) }
        else Outcome(JSONObject().put("ok", true).put("will", action).put("say", "Confirm in two or three words.")) { mediaKey(c, code) }
    }

    private fun volume(c: Context, a: JSONObject): Outcome {
        val am = c.getSystemService(AudioManager::class.java)
        val max = am.getStreamMaxVolume(AudioManager.STREAM_MUSIC)
        when {
            a.has("level") -> am.setStreamVolume(AudioManager.STREAM_MUSIC, (a.getDouble("level").coerceIn(0.0, 100.0) / 100 * max).toInt(), 0)
            a.optString("change") == "up" -> repeat(2) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_RAISE, 0) }
            a.optString("change") == "down" -> repeat(2) { am.adjustStreamVolume(AudioManager.STREAM_MUSIC, AudioManager.ADJUST_LOWER, 0) }
        }
        return Outcome(JSONObject().put("ok", true).put("volume_percent", am.getStreamVolume(AudioManager.STREAM_MUSIC) * 100 / max))
    }

    private fun torch(c: Context, on: Boolean): Outcome {
        val cm = c.getSystemService(CameraManager::class.java)
        val id = cm.cameraIdList.firstOrNull { cm.getCameraCharacteristics(it).get(CameraCharacteristics.FLASH_INFO_AVAILABLE) == true }
            ?: return Outcome(err("no flashlight"))
        cm.setTorchMode(id, on)
        return Outcome(JSONObject().put("ok", true).put("torch", if (on) "on" else "off"))
    }

    // ------------------------------------------------------------------ calendar
    private fun calendarEvents(c: Context, date: String): Outcome {
        val day = if (date.isBlank()) LocalDate.now() else LocalDate.parse(date)
        val start = day.atStartOfDay(zone).toInstant().toEpochMilli()
        val end = day.plusDays(1).atStartOfDay(zone).toInstant().toEpochMilli()
        val uri = CalendarContract.Instances.CONTENT_URI.buildUpon().appendPath("$start").appendPath("$end").build()
        val arr = JSONArray()
        c.contentResolver.query(uri, arrayOf(CalendarContract.Instances.TITLE, CalendarContract.Instances.BEGIN, CalendarContract.Instances.END,
            CalendarContract.Instances.ALL_DAY, CalendarContract.Instances.EVENT_LOCATION), null, null, CalendarContract.Instances.BEGIN + " ASC")?.use { cur ->
            while (cur.moveToNext()) {
                val allDay = cur.getInt(3) == 1
                arr.put(JSONObject().put("title", cur.getString(0) ?: "(no title)")
                    .put("when", if (allDay) "all day" else "${fmt(cur.getLong(1))}–${fmt(cur.getLong(2))}")
                    .put("where", cur.getString(4) ?: ""))
            }
        }
        return Outcome(JSONObject().put("date", day.toString()).put("events", arr))
    }

    private fun fmt(ms: Long) = Instant.ofEpochMilli(ms).atZone(zone).format(timeFmt)

    private fun addEvent(c: Context, a: JSONObject): Outcome {
        val calId = c.contentResolver.query(CalendarContract.Calendars.CONTENT_URI,
            arrayOf(CalendarContract.Calendars._ID, CalendarContract.Calendars.IS_PRIMARY),
            "${CalendarContract.Calendars.VISIBLE}=1 AND ${CalendarContract.Calendars.CALENDAR_ACCESS_LEVEL}>=${CalendarContract.Calendars.CAL_ACCESS_CONTRIBUTOR}",
            null, "${CalendarContract.Calendars.IS_PRIMARY} DESC")?.use { if (it.moveToFirst()) it.getLong(0) else null }
            ?: return Outcome(err("no writable calendar on this phone"))
        val start = ZonedDateTime.of(LocalDate.parse(a.getString("date")), LocalTime.parse(a.getString("time").padStart(5, '0')), zone)
        val dur = a.optDouble("duration_minutes", 30.0).toLong()
        val v = ContentValues().apply {
            put(CalendarContract.Events.CALENDAR_ID, calId)
            put(CalendarContract.Events.TITLE, a.getString("title"))
            put(CalendarContract.Events.DTSTART, start.toInstant().toEpochMilli())
            put(CalendarContract.Events.DTEND, start.plusMinutes(dur).toInstant().toEpochMilli())
            put(CalendarContract.Events.EVENT_TIMEZONE, zone.id)
        }
        c.contentResolver.insert(CalendarContract.Events.CONTENT_URI, v)
        return Outcome(JSONObject().put("ok", true).put("added", a.getString("title")).put("when", start.format(DateTimeFormatter.ofPattern("EEE d MMM, h:mm a"))))
    }

    // ------------------------------------------------------------------ notifications
    private fun notifications(c: Context, filter: String, hours: Double): Outcome {
        if (!NotifStore.enabled(c)) return Outcome(JSONObject().put("error", "permission_missing").put("permission", "Notification access")
            .put("fix", "Open the aear app and turn on Notification access."))
        val cutoff = System.currentTimeMillis() - (hours * 3_600_000).toLong()
        val f = filter.trim().lowercase()
        val items = NotifStore.recent(c).filter { it.at >= cutoff }
            .filter { f.isEmpty() || it.app.lowercase().contains(f) || it.title.lowercase().contains(f) }
            .takeLast(25)
        val arr = JSONArray()
        items.forEach { arr.put(JSONObject().put("app", it.app).put("from", it.title).put("text", it.text.take(220)).put("ago_min", (System.currentTimeMillis() - it.at) / 60_000)) }
        return Outcome(JSONObject().put("count", items.size).put("notifications", arr))
    }

    // ------------------------------------------------------------------ apps & maps
    private fun openApp(c: Context, name: String): Outcome {
        val pm = c.packageManager
        val q = name.trim().lowercase()
        val apps = pm.queryIntentActivities(Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER), 0)
            .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
        val hit = apps.firstOrNull { it.first.lowercase() == q } ?: apps.firstOrNull { it.first.lowercase().startsWith(q) }
            ?: apps.firstOrNull { it.first.lowercase().contains(q) }
            ?: return Outcome(err("no app called '$name'"))
        val intent = pm.getLaunchIntentForPackage(hit.second) ?: return Outcome(err("can't open ${hit.first}"))
        return Outcome(JSONObject().put("ok", true).put("opening", hit.first)) { Launcher.start(c, intent, hit.first) }
    }

    /**
     * "Play X": no screen-tapping. YouTube → resolve the first video id on the server while Omi is still
     * talking, then open vnd.youtube:<id> (autoplays). Spotify / YouTube Music → MEDIA_PLAY_FROM_SEARCH,
     * the intent assistants use; those apps start the top result themselves.
     */
    private fun playMedia(c: Context, query: String, app: String): Outcome {
        val yt = "com.google.android.youtube"; val sp = "com.spotify.music"
        val ytm = listOf("com.google.android.apps.youtube.music", "app.revanced.android.apps.youtube.music").firstOrNull { installed(c, it) }
            ?: "com.google.android.apps.youtube.music"
        val target = when (app.lowercase().replace(" ", "_")) {
            "youtube" -> yt; "youtube_music", "yt_music" -> ytm; "spotify" -> sp
            else -> AppPrefs.musicPackage(c) ?: listOf(sp, ytm, yt).firstOrNull { installed(c, it) } ?: yt
        }
        if (!installed(c, target)) return Outcome(err("$app isn't installed"))
        if (target == yt) {
            val found = java.util.concurrent.CompletableFuture<String?>()
            Thread {   // start the lookup now, in parallel with Omi saying "Playing …"
                found.complete(runCatching {
                    val req = okhttp3.Request.Builder().url("${Prefs.server(c)}/youtube?q=${Uri.encode(query)}").header("x-omi-secret", Prefs.secret(c)).build()
                    okhttp3.OkHttpClient().newCall(req).execute().use { r -> if (r.isSuccessful) JSONObject(r.body!!.string()).getString("id") else null }
                }.getOrNull())
            }.start()
            return Outcome(JSONObject().put("ok", true).put("playing", query).put("on", "YouTube").put("say", "Say only: Playing <title>.")) {
                Thread {
                    val id = runCatching { found.get(6, java.util.concurrent.TimeUnit.SECONDS) }.getOrNull()
                    val intent = if (id != null) Intent(Intent.ACTION_VIEW, Uri.parse("vnd.youtube:$id")).setPackage(yt)
                                 else Intent(Intent.ACTION_SEARCH).setPackage(yt).putExtra("query", query)
                    Handler(Looper.getMainLooper()).post { Launcher.start(c, intent, "YouTube: $query") }
                }.start()
            }
        }
        // Music apps: media-session playFromSearch → verify PLAYING + title → else the screen agent taps play.
        val label = runCatching { c.packageManager.getApplicationLabel(c.packageManager.getApplicationInfo(target, 0)).toString() }.getOrDefault("Spotify")
        return Outcome(JSONObject().put("ok", true).put("playing", query).put("on", label).put("say", "Say only: Playing <title>.")) {
            Finish.playMusic(c, target, label, query)
        }
    }

    private fun navigate(c: Context, dest: String, mode: String): Outcome {
        val m = when (mode.lowercase()) { "walking" -> "w"; "two_wheeler", "bike" -> "l"; "transit" -> "r"; else -> "d" }
        val intent = Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=${Uri.encode(dest)}&mode=$m")).setPackage("com.google.android.apps.maps")
        if (intent.resolveActivity(c.packageManager) == null) return Outcome(err("Google Maps isn't installed"))
        return Outcome(JSONObject().put("ok", true).put("navigating_to", dest)) { Launcher.start(c, intent, "Directions to $dest") }
    }
}

/**
 * Starting another app's screen from a background service is blocked on Android 10+. With
 * "Display over other apps" granted we flash a 1-px invisible overlay (Android 15 wants a visible
 * window) and launch; without it, we post a tap-to-open notification instead.
 */
object Launcher {
    fun canLaunchDirectly(c: Context) = Settings.canDrawOverlays(c)

    fun start(c: Context, intent: Intent, label: String) {
        intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
        if (canLaunchDirectly(c)) {
            val wm = c.getSystemService(WindowManager::class.java)
            val v = View(c)
            val lp = WindowManager.LayoutParams(1, 1, WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE or WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE, PixelFormat.TRANSLUCENT)
            runCatching { wm.addView(v, lp) }
            runCatching { c.startActivity(intent) }.onFailure { notify(c, intent, label) }
            Handler(Looper.getMainLooper()).postDelayed({ runCatching { wm.removeView(v) } }, 1500)
        } else notify(c, intent, label)
    }

    private fun notify(c: Context, intent: Intent, label: String) {
        val nm = c.getSystemService(NotificationManager::class.java)
        nm.createNotificationChannel(NotificationChannel("omi_open", "aear actions", NotificationManager.IMPORTANCE_HIGH))
        val pi = PendingIntent.getActivity(c, label.hashCode(), intent, PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT)
        nm.notify(label.hashCode(), Notification.Builder(c, "omi_open").setSmallIcon(R.drawable.aear_mono)
            .setContentTitle(label).setContentText("Tap to open").setContentIntent(pi).setAutoCancel(true).build())
    }
}

/** Keeps the last ~80 notifications so Omi can answer "what did I miss?". */
object NotifStore {
    data class N(val app: String, val title: String, val text: String, val at: Long)
    private val items = ArrayDeque<N>()

    fun enabled(c: Context): Boolean =
        Settings.Secure.getString(c.contentResolver, "enabled_notification_listeners")?.contains(c.packageName) == true

    @Synchronized fun add(n: N) { items.removeAll { it.title == n.title && it.text == n.text }; items.addLast(n); while (items.size > 80) items.removeFirst() }
    @Synchronized fun recent(c: Context): List<N> = items.toList()
}

class NotifListener : NotificationListenerService() {
    override fun onListenerConnected() { activeNotifications?.forEach { onNotificationPosted(it) } }
    override fun onNotificationPosted(sbn: StatusBarNotification) {
        if (sbn.isOngoing || sbn.packageName == packageName || sbn.packageName == "android") return
        val ex = sbn.notification.extras
        val title = ex.getCharSequence(Notification.EXTRA_TITLE)?.toString() ?: return
        val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT) ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString() ?: ""
        if (sbn.notification.flags and Notification.FLAG_GROUP_SUMMARY != 0) return
        val app = runCatching { packageManager.getApplicationLabel(packageManager.getApplicationInfo(sbn.packageName, 0)).toString() }.getOrDefault(sbn.packageName)
        NotifStore.add(NotifStore.N(app, title, text, sbn.postTime))
    }
}
