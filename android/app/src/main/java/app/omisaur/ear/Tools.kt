package app.omisaur.ear

import android.app.AlarmManager
import android.app.PendingIntent
import android.bluetooth.BluetoothManager
import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.media.AudioDeviceInfo
import android.media.AudioManager
import android.os.BatteryManager
import org.json.JSONArray
import org.json.JSONObject
import java.time.Instant
import java.time.LocalDate
import java.time.LocalTime
import java.time.ZoneId
import java.time.ZonedDateTime
import java.time.format.DateTimeFormatter

/** Timers, reminders, alarms and the daily brief. Stored as JSON in prefs, fired by AlarmManager.setAlarmClock
 *  (exact, survives Doze, and lets the receiver start Omi's foreground service). */
object Reminders {
    data class Item(val id: String, val kind: String, val text: String, val at: Long)

    private fun sp(c: Context) = c.getSharedPreferences("omi_reminders", Context.MODE_PRIVATE)
    private val zone: ZoneId get() = ZoneId.systemDefault()
    private val fmt = DateTimeFormatter.ofPattern("EEE d MMM, h:mm a")

    fun all(c: Context): List<Item> {
        val arr = JSONArray(sp(c).getString("items", "[]"))
        return (0 until arr.length()).map { arr.getJSONObject(it) }
            .map { Item(it.getString("id"), it.getString("kind"), it.getString("text"), it.getLong("at")) }
            .sortedBy { it.at }
    }

    private fun save(c: Context, items: List<Item>) {
        val arr = JSONArray()
        items.forEach { arr.put(JSONObject().put("id", it.id).put("kind", it.kind).put("text", it.text).put("at", it.at)) }
        sp(c).edit().putString("items", arr.toString()).apply()
    }

    fun get(c: Context, id: String) = all(c).firstOrNull { it.id == id }

    fun add(c: Context, kind: String, text: String, at: Long, id: String = newId(c, kind)): Item {
        val item = Item(id, kind, text, at)
        save(c, all(c).filter { it.id != id } + item)
        schedule(c, item)
        return item
    }

    fun remove(c: Context, id: String) {
        save(c, all(c).filter { it.id != id })
        c.getSystemService(AlarmManager::class.java).cancel(pending(c, id))
    }

    fun rescheduleAll(c: Context) {
        val now = System.currentTimeMillis()
        all(c).forEach { if (it.at > now - 60_000) schedule(c, it) else if (it.kind == "brief") add(c, "brief", it.text, nextDaily(it.at), it.id) else remove(c, it.id) }
    }

    private fun newId(c: Context, kind: String): String {
        if (kind == "brief") return "brief"
        val n = sp(c).getInt("seq", 0) + 1
        sp(c).edit().putInt("seq", n).apply()
        return "${kind.first()}$n"
    }

    private fun pending(c: Context, id: String) = PendingIntent.getBroadcast(
        c, id.hashCode(), Intent(c, AlarmReceiver::class.java).putExtra("id", id),
        PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
    )

    private fun schedule(c: Context, item: Item) {
        val show = PendingIntent.getActivity(c, 0, Intent(c, MainActivity::class.java), PendingIntent.FLAG_IMMUTABLE)
        c.getSystemService(AlarmManager::class.java).setAlarmClock(AlarmManager.AlarmClockInfo(item.at, show), pending(c, item.id))
    }

    fun nextDaily(prev: Long): Long {
        var t = Instant.ofEpochMilli(prev).atZone(zone)
        while (t.toInstant().toEpochMilli() <= System.currentTimeMillis()) t = t.plusDays(1)
        return t.toInstant().toEpochMilli()
    }

    /** "HH:MM" (+ optional "YYYY-MM-DD") → next matching instant. */
    fun resolve(at: String, date: String?): Long {
        val time = LocalTime.parse(at.trim().padStart(5, '0'))
        val now = ZonedDateTime.now(zone)
        var t = if (!date.isNullOrBlank()) ZonedDateTime.of(LocalDate.parse(date.trim()), time, zone)
                else now.with(time).withSecond(0).withNano(0)
        if (date.isNullOrBlank() && !t.isAfter(now)) t = t.plusDays(1)
        return t.toInstant().toEpochMilli()
    }

    fun pretty(ms: Long): String = Instant.ofEpochMilli(ms).atZone(zone).format(fmt)

    /** What Omi is told when an item fires. */
    fun eventText(item: Item): String = when (item.kind) {
        "timer" -> "[EVENT] Your timer${if (item.text.isNotBlank()) " for ${item.text}" else ""} just finished. Tell the user right now, in a few words."
        "alarm" -> "[EVENT] Alarm${if (item.text.isNotBlank()) " (${item.text})" else ""}. Wake the user up warmly and tell them the time."
        "brief" -> "[EVENT] Daily brief time. Call weather and news, then list_reminders, and give the brief."
        else -> "[EVENT] Reminder: ${item.text}"
    }
}

class AlarmReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) {
        val id = intent.getStringExtra("id") ?: return
        val item = Reminders.get(c, id) ?: return
        if (item.kind == "brief") Reminders.add(c, "brief", item.text, Reminders.nextDaily(item.at + 60_000), "brief")
        else Reminders.remove(c, id)
        OmiService.announce(c, Reminders.eventText(item), alarm = item.kind == "alarm")
    }
}

class BootReceiver : BroadcastReceiver() {
    override fun onReceive(c: Context, intent: Intent) = Reminders.rescheduleAll(c)
}

/** Function calls Gemini makes that run on the phone. */
object PhoneTools {
    val names = setOf("set_timer", "set_reminder", "set_alarm", "daily_brief", "list_reminders", "cancel_reminder", "device_status")

    fun run(c: Context, name: String, a: JSONObject): JSONObject = try {
        when (name) {
            "set_timer" -> {
                val s = a.optDouble("seconds", 0.0).toLong()
                if (s <= 0) err("seconds must be positive") else {
                    val it = Reminders.add(c, "timer", a.optString("label"), System.currentTimeMillis() + s * 1000)
                    ok(it, "timer set")
                }
            }
            "set_reminder" -> {
                val text = a.optString("text")
                val at = when {
                    a.has("in_minutes") -> System.currentTimeMillis() + (a.getDouble("in_minutes") * 60_000).toLong()
                    a.optString("at").isNotBlank() -> Reminders.resolve(a.getString("at"), a.optString("date").ifBlank { null })
                    else -> -1L
                }
                if (at < 0) err("give in_minutes or at") else ok(Reminders.add(c, "reminder", text, at), "reminder set")
            }
            "set_alarm" -> ok(Reminders.add(c, "alarm", a.optString("label"), Reminders.resolve(a.getString("at"), a.optString("date").ifBlank { null })), "alarm set")
            "daily_brief" -> {
                val at = a.optString("at")
                if (at.equals("off", true)) { Reminders.remove(c, "brief"); JSONObject().put("ok", true).put("status", "daily brief turned off") }
                else ok(Reminders.add(c, "brief", "daily brief", Reminders.resolve(at, null), "brief"), "daily brief scheduled every day")
            }
            "list_reminders" -> {
                val arr = JSONArray()
                Reminders.all(c).forEach { arr.put(JSONObject().put("id", it.id).put("kind", it.kind).put("text", it.text).put("when", Reminders.pretty(it.at))) }
                JSONObject().put("now", Reminders.pretty(System.currentTimeMillis())).put("items", arr)
            }
            "cancel_reminder" -> {
                val id = a.optString("id")
                if (id == "all") { Reminders.all(c).forEach { Reminders.remove(c, it.id) }; JSONObject().put("ok", true).put("cancelled", "all") }
                else if (Reminders.get(c, id) == null) err("no item with id $id")
                else { Reminders.remove(c, id); JSONObject().put("ok", true).put("cancelled", id) }
            }
            "device_status" -> deviceStatus(c)
            else -> err("unknown phone tool $name")
        }
    } catch (e: Exception) { err(e.message ?: e.javaClass.simpleName) }

    private fun ok(it: Reminders.Item, status: String) =
        JSONObject().put("ok", true).put("status", status).put("id", it.id).put("when", Reminders.pretty(it.at))
            .put("now", Reminders.pretty(System.currentTimeMillis()))
    private fun err(m: String) = JSONObject().put("error", m)

    @Suppress("MissingPermission")
    private fun deviceStatus(c: Context): JSONObject {
        val bm = c.getSystemService(BatteryManager::class.java)
        val out = JSONObject()
            .put("phone_battery_percent", bm.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY))
            .put("phone_charging", bm.isCharging)
        val am = c.getSystemService(AudioManager::class.java)
        val buds = am.getDevices(AudioManager.GET_DEVICES_OUTPUTS)
            .filter { it.type == AudioDeviceInfo.TYPE_BLUETOOTH_A2DP || it.type == AudioDeviceInfo.TYPE_BLE_HEADSET }
            .map { it.productName.toString() }.distinct()
        out.put("earbuds_connected", JSONArray(buds))
        // Earbud battery isn't public API; try the hidden getter, skip quietly if blocked.
        runCatching {
            val adapter = c.getSystemService(BluetoothManager::class.java).adapter
            val levels = JSONObject()
            adapter.bondedDevices.filter { it.name in buds }.forEach { d ->
                val lvl = d.javaClass.getMethod("getBatteryLevel").invoke(d) as Int
                if (lvl in 0..100) levels.put(d.name, lvl)
            }
            if (levels.length() > 0) out.put("earbuds_battery_percent", levels)
        }
        return out
    }
}
