package app.omisaur.ear

import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.media.MediaMetadata
import android.media.session.MediaController
import android.media.session.MediaSessionManager
import android.media.session.PlaybackState
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.view.accessibility.AccessibilityNodeInfo

/**
 * "Finishers": every app action = fast start (intent / media session) → VERIFY the result happened →
 * if not, hand the rest to the screen agent. Runs off the main thread; reports through Omi's voice.
 */
object Finish {
    private val main = Handler(Looper.getMainLooper())

    // ------------------------------------------------------------------ helpers
    private fun sessions(c: Context): List<MediaController> = runCatching {
        c.getSystemService(MediaSessionManager::class.java).getActiveSessions(ComponentName(c, NotifListener::class.java))
    }.getOrDefault(emptyList())

    private fun words(s: String) = s.lowercase().split(Regex("[^\\p{L}\\p{N}]+")).filter { it.length > 1 }.toSet()

    /** Does what's playing look like what was asked for? (word overlap of title/artist vs query) */
    private fun matches(meta: MediaMetadata?, query: String): Boolean {
        val have = words(listOfNotNull(meta?.getString(MediaMetadata.METADATA_KEY_TITLE), meta?.getString(MediaMetadata.METADATA_KEY_ARTIST),
            meta?.getString(MediaMetadata.METADATA_KEY_ALBUM)).joinToString(" "))
        val want = words(query)
        return want.isEmpty() || want.count { it in have } * 2 >= want.size
    }

    private fun nowPlaying(c: Context, pkg: String?, query: String): MediaController? =
        sessions(c).firstOrNull { (pkg == null || it.packageName == pkg) && it.playbackState?.state == PlaybackState.STATE_PLAYING && matches(it.metadata, query) }

    private fun waitUntil(ms: Long, cond: () -> Boolean): Boolean {
        val end = System.currentTimeMillis() + ms
        while (System.currentTimeMillis() < end) { if (runCatching(cond).getOrDefault(false)) return true; Thread.sleep(250) }
        return false
    }

    private fun announce(c: Context, text: String) = main.post { Brain.ask(c, "[EVENT] $text") }

    // ------------------------------------------------------------------ music
    /**
     * Play a song for real. 1) media-session playFromSearch on the app's live session (Spotify supports it),
     * 2) else open the app with MEDIA_PLAY_FROM_SEARCH, wait for its session, playFromSearch again,
     * 3) verify PLAYING + title match, 4) else the screen agent taps the top result.
     */
    fun playMusic(c: Context, pkg: String, appLabel: String, query: String) = Thread {
        val t0 = System.currentTimeMillis()
        fun session() = sessions(c).firstOrNull { it.packageName == pkg }
        fun fromSearch(s: MediaController): Boolean {
            val ok = (s.playbackState?.actions ?: 0L) and PlaybackState.ACTION_PLAY_FROM_SEARCH != 0L
            if (ok) s.transportControls.playFromSearch(query, Bundle())
            return ok
        }
        var tried = session()?.let(::fromSearch) ?: false
        if (!tried) {
            val i = Intent("android.media.action.MEDIA_PLAY_FROM_SEARCH").setPackage(pkg)
                .putExtra(android.app.SearchManager.QUERY, query).putExtra("android.intent.extra.focus", "vnd.android.cursor.item/*")
            main.post { Launcher.start(c, i, "Play $query") }
            if (waitUntil(5000) { session() != null }) { Thread.sleep(600); tried = session()?.let(::fromSearch) ?: false }
        }
        val playing = waitUntil(7000) { nowPlaying(c, pkg, query) != null }
        val title = nowPlaying(c, pkg, query)?.metadata?.getString(MediaMetadata.METADATA_KEY_TITLE)
        OmiLog.log("music: fromSearch=$tried playing=$playing title=$title (${System.currentTimeMillis() - t0}ms)")
        if (!playing) {
            OmiLog.log("music not verified → screen agent finishes it")
            val r = AgentRunner.start(c, appLabel, "Play the song \"$query\" now: search it if needed and tap the top matching song row so it starts playing. Done = it is playing.",
                verify = { nowPlaying(c, pkg, query) != null || waitUntil(3000) { nowPlaying(c, pkg, query) != null } })
            if (r.has("error")) announce(c, "I opened $appLabel but couldn't press play: ${r.optString("fix", r.optString("error"))}")
        }
    }.start()

    // ------------------------------------------------------------------ WhatsApp
    private val SEND_IDS = listOf("com.whatsapp:id/send", "com.whatsapp.w4b:id/send", "com.whatsapp:id/conversation_send")

    /** After the prefilled chat opens: tap Send, verify the entry box emptied. Else the agent finishes. */
    fun whatsappSend(c: Context, intent: Intent, who: String, message: String) = Thread {
        val pkg = intent.`package` ?: "com.whatsapp"
        main.post { Launcher.start(c, intent, "WhatsApp: $who") }
        val svc = OmiAccess.instance
        if (svc == null) { announce(c, "WhatsApp is open with the message for $who, but app control is off, so they need to tap send."); return@Thread }
        val inChat = waitUntil(8000) { svc.rootInActiveWindow?.packageName == pkg && findSend(svc.rootInActiveWindow) != null }
        var sent = false
        if (inChat) {
            svc.settle(250, 1500)
            val btn = findSend(svc.rootInActiveWindow)
            val clicked = btn?.let { b -> (generateSequence(b) { it.parent }.firstOrNull { it.isClickable } ?: b).performAction(AccessibilityNodeInfo.ACTION_CLICK) } ?: false
            // verified = the compose box no longer holds our text
            sent = clicked && waitUntil(3000) { entryText(svc.rootInActiveWindow)?.contains(message.take(12)) != true }
        }
        OmiLog.log("whatsapp: inChat=$inChat sent=$sent")
        if (sent) announce(c, "The WhatsApp message to $who was sent. Confirm in a few words.")
        else {
            val r = AgentRunner.start(c, "WhatsApp", "Send the WhatsApp message \"$message\" to $who. If it's already typed in the chat, just tap Send. Done = the message bubble appears in the chat. The user already confirmed sending.")
            if (r.has("error")) announce(c, "WhatsApp is open with the message for $who but I couldn't press send: ${r.optString("fix", r.optString("error"))}")
        }
    }.start()

    private fun findSend(root: AccessibilityNodeInfo?): AccessibilityNodeInfo? {
        root ?: return null
        for (id in SEND_IDS) root.findAccessibilityNodeInfosByViewId(id)?.firstOrNull { it.isVisibleToUser }?.let { return it }
        return root.findAccessibilityNodeInfosByText("Send")?.firstOrNull { it.isVisibleToUser && (it.contentDescription?.toString()?.equals("Send", true) == true) }
    }

    private fun entryText(root: AccessibilityNodeInfo?): String? =
        (root?.findAccessibilityNodeInfosByViewId("com.whatsapp:id/entry")?.firstOrNull()
            ?: root?.findAccessibilityNodeInfosByViewId("com.whatsapp.w4b:id/entry")?.firstOrNull())?.text?.toString()
}
