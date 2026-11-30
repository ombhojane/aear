package app.omisaur.ear

import android.content.Context
import org.json.JSONArray
import org.json.JSONObject

/**
 * Rolling conversation memory. Every long-press opens a NEW Gemini Live session, which on its own
 * remembers nothing — so follow-ups like "how old is he?" lost the thread. We keep the last turns and
 * replay the recent ones into each new session (clientContent, turnComplete=false) before the user speaks.
 */
object History {
    data class Turn(val role: String, val text: String, val at: Long)   // role: "user" | "model"

    private const val MAX_STORED = 60
    private fun sp(c: Context) = c.getSharedPreferences("omi_history", Context.MODE_PRIVATE)

    fun all(c: Context): List<Turn> {
        val arr = JSONArray(sp(c).getString("turns", "[]"))
        return (0 until arr.length()).map { arr.getJSONObject(it) }.map { Turn(it.getString("r"), it.getString("t"), it.getLong("a")) }
    }

    fun add(c: Context, role: String, text: String) {
        val t = text.trim()
        if (t.isEmpty()) return
        val turns = (all(c) + Turn(role, t, System.currentTimeMillis())).takeLast(MAX_STORED)
        val arr = JSONArray()
        turns.forEach { arr.put(JSONObject().put("r", it.role).put("t", it.text).put("a", it.at)) }
        sp(c).edit().putString("turns", arr.toString()).apply()
    }

    fun clear(c: Context) = sp(c).edit().remove("turns").apply()

    /** Turns worth replaying: complete user→Omi pairs from the last 30 minutes, at most 4 exchanges.
     *  Lone turns (Omi talking to room noise, half-heard user words) are dropped: replayed, they made
     *  Omi re-run old actions. */
    fun forReplay(c: Context, windowMs: Long = 30 * 60_000L, maxPairs: Int = 4): List<Turn> {
        val cutoff = System.currentTimeMillis() - windowMs
        val recent = all(c).filter { it.at >= cutoff }
        val pairs = ArrayList<Pair<Turn, Turn>>()
        var i = 0
        while (i < recent.size - 1) {
            if (recent[i].role == "user" && recent[i + 1].role == "model") { pairs.add(recent[i] to recent[i + 1]); i += 2 } else i++
        }
        return pairs.takeLast(maxPairs).flatMap { listOf(it.first, it.second) }
    }
}
