package app.omisaur.ear

import android.accessibilityservice.AccessibilityService
import android.accessibilityservice.GestureDescription
import android.content.Context
import android.graphics.Path
import android.graphics.Rect
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.Request
import okhttp3.RequestBody.Companion.toRequestBody
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

/** The phone's hands: reads the screen as a numbered element list and taps/types/scrolls on request. */
class OmiAccess : AccessibilityService() {
    companion object {
        @Volatile var instance: OmiAccess? = null
        @Volatile var lastEventAt = 0L
        fun enabled(c: Context) = Settings.Secure.getString(c.contentResolver, Settings.Secure.ENABLED_ACCESSIBILITY_SERVICES)
            ?.contains("${c.packageName}/") == true
    }
    override fun onServiceConnected() { instance = this }
    override fun onUnbind(intent: android.content.Intent?): Boolean { instance = null; return super.onUnbind(intent) }
    override fun onAccessibilityEvent(e: AccessibilityEvent?) { lastEventAt = System.currentTimeMillis() }
    override fun onInterrupt() {}

    /** Wait until the screen stops changing (quietMs without events), at most maxMs. */
    fun settle(quietMs: Long = 300, maxMs: Long = 2500) {
        val t0 = System.currentTimeMillis()
        Thread.sleep(120)
        while (System.currentTimeMillis() - t0 < maxMs && System.currentTimeMillis() - lastEventAt < quietMs) Thread.sleep(40)
    }

    fun tap(x: Float, y: Float): Boolean {
        val g = GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(Path().apply { moveTo(x, y) }, 0, 60)).build()
        return dispatchGesture(g, null, null)
    }

    /** Screen size in real pixels (incl. system bars) — the coordinate space for taps. */
    fun screenSize(): Pair<Int, Int> = getSystemService(android.view.WindowManager::class.java).currentWindowMetrics.bounds.let { it.width() to it.height() }

    /** JPEG (≈540 px wide) of the current screen as base64, or null. Blocks up to 2 s. Android 11+. */
    fun screenshot(): String? {
        val latch = java.util.concurrent.CountDownLatch(1)
        var out: String? = null
        takeScreenshot(android.view.Display.DEFAULT_DISPLAY, mainExecutor, object : TakeScreenshotCallback {
            override fun onSuccess(r: ScreenshotResult) {
                runCatching {
                    val hb = r.hardwareBuffer
                    val full = android.graphics.Bitmap.wrapHardwareBuffer(hb, r.colorSpace)!!.copy(android.graphics.Bitmap.Config.ARGB_8888, false)
                    hb.close()
                    val w = 540; val h = full.height * w / full.width
                    val small = android.graphics.Bitmap.createScaledBitmap(full, w, h, true)
                    val bos = java.io.ByteArrayOutputStream()
                    small.compress(android.graphics.Bitmap.CompressFormat.JPEG, 70, bos)
                    out = android.util.Base64.encodeToString(bos.toByteArray(), android.util.Base64.NO_WRAP)
                }
                latch.countDown()
            }
            override fun onFailure(code: Int) { OmiLog.log("screenshot failed $code (secure screen?)"); latch.countDown() }
        })
        latch.await(2, java.util.concurrent.TimeUnit.SECONDS)
        return out
    }

    fun swipe(up: Boolean): Boolean {
        val m = resources.displayMetrics
        val x = m.widthPixels / 2f; val a = m.heightPixels * 0.72f; val b = m.heightPixels * 0.3f
        val p = Path().apply { moveTo(x, if (up) b else a); lineTo(x, if (up) a else b) }
        return dispatchGesture(GestureDescription.Builder().addStroke(GestureDescription.StrokeDescription(p, 0, 280)).build(), null, null)
    }
}

/** One screen, flattened: what the model sees + the live nodes it can point at. */
class Screen(val pkg: String, val text: String, val nodes: List<AccessibilityNodeInfo>)

object ScreenReader {
    private const val MAX = 160

    fun read(svc: OmiAccess): Screen? {
        val root = svc.rootInActiveWindow ?: return null
        val nodes = ArrayList<AccessibilityNodeInfo>()
        val sb = StringBuilder()
        fun walk(n: AccessibilityNodeInfo, depth: Int) {
            if (nodes.size >= MAX || depth > 40) return
            if (!n.isVisibleToUser) return
            val label = (n.text ?: n.contentDescription ?: (if (Build.VERSION.SDK_INT >= 26) n.hintText else null))?.toString()?.replace('\n', ' ')?.trim()
            val interactive = n.isClickable || n.isLongClickable || n.isEditable || n.isScrollable || n.isCheckable
            if (interactive || !label.isNullOrEmpty()) {
                val kind = when { n.isEditable -> "edit"; n.isCheckable -> "chk"; n.isScrollable -> "scroll"; n.isClickable -> "btn"
                    n.className?.contains("Image") == true -> "img"; else -> "txt" }
                val r = Rect(); n.getBoundsInScreen(r)
                if (r.width() > 2 && r.height() > 2) {
                    val id = n.viewIdResourceName?.substringAfter(":id/")?.let { " id=$it" } ?: ""
                    val chk = if (n.isCheckable) (if (n.isChecked) " on" else " off") else ""
                    sb.append("[${nodes.size}] $kind")
                    if (!label.isNullOrEmpty()) sb.append(" \"").append(label.take(70)).append('"')
                    sb.append(id).append(chk).append(" @${r.centerX()},${r.centerY()}\n")
                    nodes.add(n)
                }
            }
            for (i in 0 until n.childCount) n.getChild(i)?.let { walk(it, depth + 1) }
        }
        walk(root, 0)
        val keyboard = svc.windows.any { it.type == android.view.accessibility.AccessibilityWindowInfo.TYPE_INPUT_METHOD }
        val focused = root.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)?.let { "\"${(it.text ?: it.hintText ?: "").toString().take(60)}\"" } ?: "none"
        sb.insert(0, "• Keyboard: ${if (keyboard) "visible" else "hidden"} · Focused field: $focused\n")
        return Screen(root.packageName?.toString() ?: "?", sb.toString().ifEmpty { "(no readable elements — maybe a game, video or secure screen)" }, nodes)
    }
}

/**
 * Runs "do X in app Y" in the background: observe → ask the server (Gemini) → act → repeat.
 * Pauses on "ask" (orders, payments, sends) until continue_task delivers the user's answer.
 * Results come back to the user as Omi speaking an [EVENT].
 */
object AgentRunner {
    private val http = OkHttpClient.Builder().callTimeout(20, TimeUnit.SECONDS).build()
    private val main = Handler(Looper.getMainLooper())
    private val BLOCKED = setOf("com.phonepe.app", "com.google.android.apps.nbu.paisa.user", "net.one97.paytm", "in.org.npci.upiapp",
        "com.sbi.lotusintouch", "com.csam.icici.bank.imobile", "com.snapwork.hdfc", "com.axis.mobile", "com.msf.kbank.mobile")

    @Volatile var running = false; private set
    @Volatile private var goal = ""
    @Volatile private var app = ""
    @Volatile private var pendingAnswer: String? = null
    private val history = ArrayList<String>()
    private val recent = ArrayList<String>()
    private val lock = Object()

    @Volatile private var verify: (() -> Boolean)? = null

    /** [verify] = our own post-condition (e.g. media session PLAYING). "done" only counts if it passes. */
    fun start(c: Context, appName: String, task: String, verify: (() -> Boolean)? = null): JSONObject {
        val svc = OmiAccess.instance
            ?: return JSONObject().put("error", "permission_missing").put("permission", "Accessibility (aear controls apps)")
                .put("fix", "App control is off (it's optional, because Google Pay blocks payments while it's on). Tell the user they can do this part themselves, or turn on Control apps in aear Settings.")
        if (running) return JSONObject().put("error", "I'm already doing another task: $goal")
        goal = task; app = appName; pendingAnswer = null; history.clear(); recent.clear(); running = true; this.verify = verify
        Thread({ loop(c.applicationContext, svc) }, "omi-agent").start()
        return JSONObject().put("ok", true).put("started", task).put("say", "Say a two-word ack like 'On it'. You'll get an [EVENT] with the result.")
    }

    fun answer(text: String): JSONObject {
        if (!running) return JSONObject().put("error", "no task is waiting for an answer")
        synchronized(lock) { pendingAnswer = text; lock.notifyAll() }
        return JSONObject().put("ok", true).put("say", "Say 'Okay' and stop.")
    }

    private fun report(c: Context, text: String) = main.post { OmiService.announce(c, "[EVENT] Phone task update: $text", alarm = false) }

    private fun loop(c: Context, svc: OmiAccess) {
        val t0 = System.currentTimeMillis()
        var answer: String? = null
        if (Build.VERSION.SDK_INT >= 33) runCatching { svc.setAnimationScale(0f) }   // faster screens while we drive
        try {
            // open the app first (no model call needed for that)
            if (app.isNotBlank()) {
                val pm = c.packageManager
                val q = app.trim().lowercase()
                val hit = pm.queryIntentActivities(android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER), 0)
                    .map { it.loadLabel(pm).toString() to it.activityInfo.packageName }
                    .let { l -> l.firstOrNull { it.first.lowercase() == q } ?: l.firstOrNull { it.first.lowercase().contains(q) } }
                if (hit != null) {
                    if (hit.second in BLOCKED) { report(c, "I don't operate banking or UPI apps; please do that one yourself."); return }
                    pm.getLaunchIntentForPackage(hit.second)?.let { i -> main.post { Launcher.start(c, i, hit.first) } }
                    val until = System.currentTimeMillis() + 5000
                    while (System.currentTimeMillis() < until && svc.rootInActiveWindow?.packageName != hit.second) Thread.sleep(100)
                    history.add("opened ${hit.first}")
                } else history.add("couldn't find an app named '$app' — use open_app if needed")
            }
            for (step in 1..18) {
                svc.settle()
                val screen = ScreenReader.read(svc) ?: run { Thread.sleep(400); ScreenReader.read(svc) } ?: continue
                if (screen.pkg in BLOCKED) { report(c, "That reached a payment app, so I stopped. Please finish it yourself."); return }
                OmiLog.log("agent step $step on ${screen.pkg} (${screen.nodes.size} elements)")
                val (sw, sh) = svc.screenSize()
                val shot = svc.screenshot()   // the tree misses custom-drawn UIs (e.g. Spotify's result rows); vision covers them
                val body = JSONObject().put("goal", goal).put("app", app).put("step", step).put("history", JSONArray(history.takeLast(14)))
                    .put("screen", JSONObject().put("pkg", screen.pkg).put("elements", screen.text).put("w", sw).put("h", sh))
                shot?.let { body.put("image", it) }
                answer?.let { body.put("answer", it); answer = null }
                val req = Request.Builder().url("${Prefs.server(c)}/agent/step").header("x-omi-secret", Prefs.secret(c))
                    .post(body.toString().toRequestBody("application/json".toMediaType())).build()
                val out = runCatching { http.newCall(req).execute().use { JSONObject(it.body!!.string()) } }.getOrElse {
                    report(c, "I lost my connection while doing that."); return
                }
                val status = out.optString("status"); val say = out.optString("say")
                val acts = out.optJSONArray("actions") ?: JSONArray()
                OmiLog.log("   $status · ${out.optString("thought").take(80)} · $acts")
                for (i in 0 until acts.length()) {
                    val a = acts.getJSONObject(i)
                    val r = act(c, svc, screen, a)
                    history.add("${a.optString("type")} ${a.optInt("index", -1).takeIf { it >= 0 }?.let { "[$it] ${label(screen, it)}" } ?: ""}${if (a.has("x")) " (${a.optInt("x")},${a.optInt("y")})" else ""} ${a.optString("text")} → $r".trim())
                    if (r.startsWith("failed")) break
                    if (i < acts.length() - 1) svc.settle(200, 1500)
                }
                // our own post-condition, checked after every step: finish as soon as it's really done
                if (status == "continue" && verify?.invoke() == true) {
                    OmiLog.log("   verified done early")
                    report(c, "Done: ${goal.take(80)} (verified, took ${(System.currentTimeMillis() - t0) / 1000}s)"); return
                }
                // loop breaker: same screen + same actions three times = stuck
                val sig = screen.text.hashCode().toString() + acts.toString()
                recent.add(sig); if (recent.size > 3) recent.removeAt(0)
                if (recent.size == 3 && recent.distinct().size == 1) {
                    history.add("STUCK: repeated the same action on an unchanged screen 3 times — try something different (tap_xy on what you see, scroll, back)")
                    recent.clear()
                }
                when (status) {
                    "done" -> {
                        val ok = verify?.invoke() ?: true
                        if (!ok) { history.add("claimed done but VERIFICATION FAILED (not actually achieved) — keep going"); OmiLog.log("   done rejected by verification"); continue }
                        report(c, say.ifBlank { "Done." } + " (took ${(System.currentTimeMillis() - t0) / 1000}s)"); return
                    }
                    "fail" -> { report(c, "Couldn't finish: " + say.ifBlank { "I got stuck." }); return }
                    "ask" -> {
                        report(c, "QUESTION for the user (ask it, then call continue_task with their answer): $say")
                        val got = synchronized(lock) { if (pendingAnswer == null) lock.wait(90_000); pendingAnswer.also { pendingAnswer = null } }
                            ?: run { report(c, "No answer, so I left it as is."); return }
                        answer = got; history.add("asked: $say → user said: $got")
                    }
                }
            }
            report(c, "That took too many steps, so I stopped where it is.")
        } catch (e: Exception) {
            report(c, "Something broke while doing that: ${e.message}")
        } finally {
            if (Build.VERSION.SDK_INT >= 33) runCatching { svc.setAnimationScale(1f) }
            running = false
        }
    }

    private fun label(s: Screen, i: Int) = s.nodes.getOrNull(i)?.let { (it.text ?: it.contentDescription)?.toString()?.take(30) } ?: ""

    private fun clickable(n: AccessibilityNodeInfo): AccessibilityNodeInfo? {
        var x: AccessibilityNodeInfo? = n
        repeat(6) { if (x == null) return null; if (x!!.isClickable) return x; x = x!!.parent }
        return null
    }

    private fun act(c: Context, svc: OmiAccess, s: Screen, a: JSONObject): String {
        val node = a.optInt("index", -1).let { if (it >= 0) s.nodes.getOrNull(it) else null }
        return when (a.optString("type")) {
            "tap" -> {
                node ?: return "failed: no element ${a.optInt("index")}"
                node.refresh()
                if (clickable(node)?.performAction(AccessibilityNodeInfo.ACTION_CLICK) == true) "ok"
                else { val r = Rect(); node.getBoundsInScreen(r); if (svc.tap(r.exactCenterX(), r.exactCenterY())) "ok (gesture)" else "failed: tap" }
            }
            "tap_xy" -> {
                val (sw, sh) = svc.screenSize()
                val x = a.optDouble("x", -1.0); val y = a.optDouble("y", -1.0)
                if (x !in 0.0..1000.0 || y !in 0.0..1000.0) return "failed: tap_xy must be on the 0–1000 grid (got $x,$y)"
                if (svc.tap((x / 1000.0 * sw).toFloat(), (y / 1000.0 * sh).toFloat())) "ok (vision tap)" else "failed: gesture"
            }
            "type" -> {
                val target = node ?: svc.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT) ?: return "failed: no field"
                target.performAction(AccessibilityNodeInfo.ACTION_FOCUS)
                val ok = target.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, Bundle().apply {
                    putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, a.optString("text")) })
                if (ok) "ok" else "failed: couldn't type"
            }
            "enter" -> {
                val f = svc.rootInActiveWindow?.findFocus(AccessibilityNodeInfo.FOCUS_INPUT)
                val ime = AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id
                if (f != null && Build.VERSION.SDK_INT >= 30 && f.performAction(ime)) "ok" else "failed: no focused field to submit"
            }
            "scroll" -> {
                val down = a.optString("direction", "down") != "up"
                val target = node?.takeIf { it.isScrollable }
                if (target?.performAction(if (down) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD) == true) "ok"
                else if (svc.swipe(!down)) "ok (swipe)" else "failed: scroll"
            }
            "back" -> if (svc.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK)) "ok" else "failed"
            "wait" -> { Thread.sleep(1200); "ok" }
            "open_app" -> {
                val pm = c.packageManager; val q = a.optString("text").lowercase()
                val hit = pm.queryIntentActivities(android.content.Intent(android.content.Intent.ACTION_MAIN).addCategory(android.content.Intent.CATEGORY_LAUNCHER), 0)
                    .firstOrNull { it.loadLabel(pm).toString().lowercase().contains(q) } ?: return "failed: no such app"
                if (hit.activityInfo.packageName in BLOCKED) return "failed: payment apps are off-limits"
                pm.getLaunchIntentForPackage(hit.activityInfo.packageName)?.let { i -> main.post { Launcher.start(c, i, q) } }
                Thread.sleep(1500); "ok"
            }
            else -> "failed: unknown action"
        }
    }
}
