package app.omisaur.ear

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.graphics.Bitmap
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedVisibility
import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.LinearEasing
import androidx.compose.animation.core.RepeatMode
import androidx.compose.animation.core.animateFloat
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.infiniteRepeatable
import androidx.compose.animation.core.rememberInfiniteTransition
import androidx.compose.animation.core.tween
import androidx.compose.animation.fadeIn
import androidx.compose.foundation.Canvas
import androidx.compose.foundation.Image
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.interaction.MutableInteractionSource
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.systemBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.text.BasicText
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.asImageBitmap
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.lerp
import androidx.compose.ui.layout.ContentScale
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.drawText
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.withContext

// ============================================================ palette (iOS system colours)
data class Pal(val bg: Color, val card: Color, val label: Color, val secondary: Color, val separator: Color,
               val fill: Color, val green: Color, val blue: Color)
private val Light = Pal(Color(0xFFF2F2F7), Color.White, Color(0xFF1C1C1E), Color(0xFF8E8E93), Color(0xFFE5E5EA),
    Color(0xFFE9E9EE), Color(0xFF34C759), Color(0xFF007AFF))
private val Dark = Pal(Color.Black, Color(0xFF1C1C1E), Color.White, Color(0xFF8E8E93), Color(0xFF38383A),
    Color(0xFF2C2C2E), Color(0xFF30D158), Color(0xFF0A84FF))
internal val LocalPal = staticCompositionLocalOf { Light }

@Composable internal fun T(text: String, size: Int = 17, weight: FontWeight = FontWeight.Normal, color: Color = LocalPal.current.label,
                          align: TextAlign = TextAlign.Start, mono: Boolean = false, modifier: Modifier = Modifier) =
    BasicText(text, modifier, style = TextStyle(color = color, fontSize = size.sp, fontWeight = weight, textAlign = align,
        letterSpacing = if (size >= 28) (-0.6).sp else (-0.2).sp, fontFamily = if (mono) FontFamily.Monospace else FontFamily.Default,
        lineHeight = (size * 1.3).sp))

// ============================================================ activity
class MainActivity : ComponentActivity() {
    override fun onResume() {
        super.onResume()
        // Every time aear comes on screen, (re)arm "Hey aear": Android only lets the mic run in the background if
        // listening began while the app was visible.
        if (Prefs.wake(this) && !OmiService.active && WakeModel.ready(this) &&
            checkSelfPermission(Manifest.permission.RECORD_AUDIO) == PackageManager.PERMISSION_GRANTED) OmiService.wake(this, true)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        // dev hook: adb shell am start -n app.omisaur.ear/.MainActivity --es server http://192.168.1.20:8787
        intent?.getStringExtra("server")?.let { Prefs.set(this, it, Prefs.secret(this), Prefs.earbudMic(this)) }
        intent?.getStringExtra("secret")?.let { Prefs.set(this, Prefs.server(this), it, Prefs.earbudMic(this)) }
        OmiLog.file = OmiLog.file ?: java.io.File(filesDir, "omi.log")
        Brain.init(this)                // warm the voice and pre-render the "Listening" cue
        WakeModel.ensure(this)          // fetch the "Hey aear" model in the background if it's missing
        enableEdgeToEdge()
        setContent {
            val pal = if (isSystemInDarkTheme()) Dark else Light
            CompositionLocalProvider(LocalPal provides pal) {
                var screen by remember { mutableStateOf(if (Onboarding.done(this@MainActivity)) "home" else "onboarding") }
                BackHandler(enabled = screen == "settings") { screen = "home" }
                Box(Modifier.fillMaxSize().background(pal.bg).systemBarsPadding()) {
                    when (screen) {
                        "onboarding" -> OnboardingFlow { screen = "home" }
                        "home" -> Home { screen = "settings" }
                        else -> SettingsScreen { screen = "home" }
                    }
                }
            }
        }
    }
}

// ============================================================ live state, polled (cheap, and nothing to leak)
private data class Snapshot(
    val active: Boolean, val buds: Buds.Info?, val upcoming: List<Reminders.Item>,
    val recent: List<History.Turn>, val missing: List<Setup>,
)

private data class Setup(val title: String, val why: String, val action: (Context) -> Unit, val perms: Array<String> = emptyArray())

internal fun granted(c: Context, vararg p: String) = p.all { c.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED }

private fun missingSetup(c: Context): List<Setup> {
    val out = ArrayList<Setup>()
    fun perm(title: String, why: String, vararg p: String) { if (!granted(c, *p)) out += Setup(title, why, {}, arrayOf(*p)) }
    perm("Microphone", "So aear can hear you", Manifest.permission.RECORD_AUDIO)
    perm("Earbuds", "Use the earbud mic", Manifest.permission.BLUETOOTH_CONNECT)
    if (Build.VERSION.SDK_INT >= 33) perm("Notifications", "Show when aear is listening", Manifest.permission.POST_NOTIFICATIONS)
    perm("Calls & contacts", "“Call Soham”", Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE)
    perm("Messages", "“Text Mom I'm on my way”", Manifest.permission.SEND_SMS)
    perm("Calendar", "“What's on today?”", Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR)
    if (!NotifStore.enabled(c)) out += Setup("Notification access", "“What did I miss?”", {
        it.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) })
    // Earbud long-press and the assist gesture reach the default assistant; without the role they go to Google.
    val roles = c.getSystemService(android.app.role.RoleManager::class.java)
    if (roles?.isRoleHeld(android.app.role.RoleManager.ROLE_ASSISTANT) == false) out += Setup("Earbud long-press",
        "Set aear as the digital assistant app", { it.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) })
    // "Control apps" (the screen agent) is opt-in from Settings: Google Pay blocks payments while it is on.
    if (!Settings.canDrawOverlays(c)) out += Setup("Open other apps", "Maps, YouTube, WhatsApp", {
        it.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${it.packageName}"))) })
    if (!c.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(c.packageName)) out += Setup("Run in background",
        "Works with the screen off", { it.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${it.packageName}"))) })
    return out
}

@Composable private fun rememberSnapshot(): Snapshot {
    val c = LocalContext.current
    val s by produceState(initialValue = Snapshot(false, null, emptyList(), emptyList(), emptyList())) {
        while (true) {
            value = withContext(Dispatchers.Default) {
                Snapshot(OmiService.active, Buds.connected(c), Reminders.all(c).take(4),
                    History.all(c).takeLast(6), missingSetup(c))
            }
            delay(if (OmiService.active) 400 else 1200)
        }
    }
    return s
}

// ============================================================ home
@Composable private fun Home(openSettings: () -> Unit) {
    val c = LocalContext.current
    val p = LocalPal.current
    val snap = rememberSnapshot()
    val permLauncher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        Row(Modifier.fillMaxWidth().padding(top = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            T("aear", 34, FontWeight.Bold, modifier = Modifier.weight(1f))
            Box(Modifier.size(36.dp).clip(CircleShape).background(p.fill).clickable(onClick = openSettings), contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(16.dp)) { for (i in -1..1) drawCircle(p.label, 1.8.dp.toPx(), Offset(size.width / 2 + i * 5.5.dp.toPx(), size.height / 2)) }
            }
        }

        EarbudsStage(snap.buds, Modifier.fillMaxWidth().height(280.dp).padding(top = 8.dp))

        T(snap.buds?.name ?: "No earbuds connected", 22, FontWeight.SemiBold, align = TextAlign.Center, modifier = Modifier.fillMaxWidth())
        Spacer(Modifier.height(4.dp))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.Center, verticalAlignment = Alignment.CenterVertically) {
            if (snap.buds != null) {
                Box(Modifier.size(7.dp).clip(CircleShape).background(p.green)); Spacer(Modifier.width(6.dp))
                T("Connected" + (snap.buds.battery?.let { " · $it%" } ?: ""), 15, color = p.secondary)
            } else T("Pair them in Bluetooth settings", 15, color = p.secondary)
        }

        Spacer(Modifier.height(28.dp))
        TalkButton(snap.active) { OmiService.toggle(c, "button") }
        Spacer(Modifier.height(10.dp))
        T(when (if (snap.active) OmiService.phase else "idle") {
            "opening" -> "Connecting to your earbuds…"
            "listening" -> "Listening — just stop talking, or tap to send"
            "thinking" -> "Thinking…"
            "speaking" -> "Speaking — tap to interrupt"
            else -> "Long-press a bud, or tap to talk"
        }, 15, color = p.secondary,
            align = TextAlign.Center, modifier = Modifier.fillMaxWidth())

        Spacer(Modifier.height(18.dp))
        AskField { Brain.ask(c, it) }
        if (Brain.lastReply.isNotEmpty()) {
            Spacer(Modifier.height(10.dp))
            T(Brain.lastReply, 15, color = p.secondary, align = TextAlign.Center, modifier = Modifier.fillMaxWidth().padding(horizontal = 8.dp))
        }

        if (snap.missing.isNotEmpty()) {
            Section("Finish setup")
            Group {
                snap.missing.forEachIndexed { i, s ->
                    if (i > 0) Divider()
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 11.dp), verticalAlignment = Alignment.CenterVertically) {
                        Column(Modifier.weight(1f)) { T(s.title, 17); T(s.why, 13, color = p.secondary) }
                        Pill("Allow") { if (s.perms.isNotEmpty()) permLauncher.launch(s.perms) else s.action(c) }
                    }
                }
            }
        }

        if (snap.upcoming.isNotEmpty()) {
            Section("Up next")
            Group {
                snap.upcoming.forEachIndexed { i, r ->
                    if (i > 0) Divider()
                    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                        T(r.text.ifBlank { r.kind.replaceFirstChar { it.uppercase() } }.replaceFirstChar { it.uppercase() }, 17, modifier = Modifier.weight(1f))
                        T(Reminders.pretty(r.at).substringAfter(", "), 15, color = p.secondary)
                    }
                }
            }
        }

        if (snap.recent.isNotEmpty()) {
            Section("Recent")
            Group {
                Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
                    snap.recent.forEach { t ->
                        if (t.role == "user") T(t.text, 15, color = p.secondary) else T(t.text, 16)
                    }
                }
            }
        }
        Spacer(Modifier.height(40.dp))
    }
}

@Composable private fun AskField(send: (String) -> Unit) {
    val p = LocalPal.current
    var text by remember { mutableStateOf("") }
    Row(Modifier.fillMaxWidth().clip(RoundedCornerShape(22.dp)).background(p.card).padding(start = 16.dp, end = 6.dp, top = 6.dp, bottom = 6.dp),
        verticalAlignment = Alignment.CenterVertically) {
        Box(Modifier.weight(1f)) {
            if (text.isEmpty()) T("Ask aear…", 17, color = p.secondary)
            BasicTextField(text, { text = it }, singleLine = true, textStyle = TextStyle(color = p.label, fontSize = 17.sp),
                cursorBrush = SolidColor(p.blue), modifier = Modifier.fillMaxWidth())
        }
        Box(Modifier.size(34.dp).clip(CircleShape).background(if (text.isBlank()) p.fill else p.blue)
            .clickable(enabled = text.isNotBlank()) { send(text.trim()); text = "" }, contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(14.dp)) {
                val w = size.width; val col = if (text.isBlank()) p.secondary else Color.White
                drawLine(col, Offset(w / 2, w * 0.9f), Offset(w / 2, w * 0.1f), 2.2.dp.toPx(), StrokeCap.Round)
                drawLine(col, Offset(w / 2, w * 0.1f), Offset(w * 0.15f, w * 0.45f), 2.2.dp.toPx(), StrokeCap.Round)
                drawLine(col, Offset(w / 2, w * 0.1f), Offset(w * 0.85f, w * 0.45f), 2.2.dp.toPx(), StrokeCap.Round)
            }
        }
    }
}

@Composable private fun Section(title: String) {
    T(title.uppercase(), 13, color = LocalPal.current.secondary, modifier = Modifier.padding(start = 16.dp, top = 32.dp, bottom = 7.dp))
}

@Composable private fun Group(content: @Composable () -> Unit) {
    Column(Modifier.fillMaxWidth().clip(RoundedCornerShape(12.dp)).background(LocalPal.current.card)) { content() }
}

@Composable private fun Divider() {
    Box(Modifier.padding(start = 16.dp).fillMaxWidth().height(0.5.dp).background(LocalPal.current.separator))
}

@Composable private fun Pill(text: String, onClick: () -> Unit) {
    val p = LocalPal.current
    Box(Modifier.clip(RoundedCornerShape(50)).background(p.fill).clickable(onClick = onClick).padding(horizontal = 14.dp, vertical = 6.dp)) {
        T(text, 15, FontWeight.SemiBold, color = p.blue)
    }
}

// ============================================================ talk button
@Composable private fun TalkButton(active: Boolean, onClick: () -> Unit) {
    val p = LocalPal.current
    val pulse = rememberInfiniteTransition(label = "pulse")
    val ring by pulse.animateFloat(0f, 1f, infiniteRepeatable(tween(1400, easing = LinearEasing)), label = "ring")
    val fill by animateColorAsState(if (active) p.green else p.label, tween(250), label = "fill")
    Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
        Canvas(Modifier.size(132.dp)) {
            if (active) drawCircle(p.green.copy(alpha = 0.35f * (1 - ring)), radius = size.minDimension / 2 * (0.58f + 0.42f * ring))
        }
        Box(Modifier.size(76.dp).clip(CircleShape).background(fill)
            .clickable(interactionSource = remember { MutableInteractionSource() }, indication = null, onClick = onClick),
            contentAlignment = Alignment.Center) {
            Canvas(Modifier.size(30.dp)) { drawMic(if (active) Color.White else p.bg) }
        }
    }
}

private fun DrawScope.drawMic(color: Color) {
    val w = size.width; val h = size.height; val s = 2.2.dp.toPx()
    drawRoundRect(color, Offset(w * 0.34f, h * 0.04f), Size(w * 0.32f, h * 0.56f), CornerRadius(w * 0.16f))
    drawArc(color, 0f, 180f, false, Offset(w * 0.2f, h * 0.22f), Size(w * 0.6f, h * 0.5f), style = Stroke(s, cap = StrokeCap.Round))
    drawLine(color, Offset(w / 2, h * 0.72f), Offset(w / 2, h * 0.9f), s, StrokeCap.Round)
    drawLine(color, Offset(w * 0.36f, h * 0.92f), Offset(w * 0.64f, h * 0.92f), s, StrokeCap.Round)
}

// ============================================================ earbuds hero
@Composable internal fun EarbudsStage(buds: Buds.Info?, modifier: Modifier) {
    val c = LocalContext.current
    val art: Bitmap? by produceState<Bitmap?>(null, buds?.name) {
        value = buds?.name?.let { n -> withContext(Dispatchers.IO) { runCatching { Buds.art(c, n) }.getOrNull() } }
    }
    val float = rememberInfiniteTransition(label = "float")
    val t by float.animateFloat(0f, 1f, infiniteRepeatable(tween(3600, easing = FastOutSlowInEasing), RepeatMode.Reverse), label = "t")
    val presence by animateFloatAsState(if (buds != null) 1f else 0.35f, tween(600), label = "presence")
    val density = c.resources.displayMetrics.density

    Box(modifier, contentAlignment = Alignment.Center) {
        // contact shadow: tightens as the buds "rise"; in dark mode a faint spotlight so black buds don't vanish
        val dark = LocalPal.current.bg == Color.Black
        Canvas(Modifier.fillMaxSize()) {
            if (dark) drawCircle(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.10f), Color.Transparent),
                Offset(size.width / 2, size.height * 0.5f), size.width * 0.42f), size.width * 0.42f, Offset(size.width / 2, size.height * 0.5f))
            val cx = size.width / 2; val y = size.height * 0.9f; val rw = size.width * (0.30f - 0.02f * t)
            drawOval(Brush.radialGradient(listOf(Color.Black.copy(alpha = 0.16f * presence), Color.Transparent), Offset(cx, y), rw),
                Offset(cx - rw, y - rw * 0.16f), Size(rw * 2, rw * 0.32f))
        }
        val layer = Modifier.graphicsLayer {
            translationY = -t * 10 * density
            rotationY = (t - 0.5f) * 10f
            rotationX = 4f
            cameraDistance = 14 * density
            alpha = presence
        }
        val bmp = art
        if (bmp != null) {
            AnimatedVisibility(true, enter = fadeIn(tween(500))) {
                Image(bmp.asImageBitmap(), buds?.name, layer.fillMaxWidth(0.72f).height(230.dp), contentScale = ContentScale.Fit)
            }
        } else {
            BrandBuds(buds?.brand ?: Buds.brandFor(""), t, layer.fillMaxWidth(0.8f).height(230.dp))
        }
    }
}

/** Drawn stand-in when there's no product photo: a soft-lit case with the brand's wordmark, two buds hovering. */
@Composable private fun BrandBuds(b: Buds.Brand, t: Float, modifier: Modifier) {
    val tm = rememberTextMeasurer()
    val case = Color(b.case); val bud = Color(b.bud); val ink = Color(b.ink)
    Canvas(modifier) {
        val w = size.width; val h = size.height
        val cw = w * 0.56f; val ch = cw * 0.66f; val cx = (w - cw) / 2; val cy = h - ch - h * 0.04f
        val r = CornerRadius(ch * 0.42f)
        // case body
        drawRoundRect(Brush.verticalGradient(listOf(lerp(case, Color.White, 0.16f), case, lerp(case, Color.Black, 0.28f)), cy, cy + ch),
            Offset(cx, cy), Size(cw, ch), r)
        // key light
        drawRoundRect(Brush.radialGradient(listOf(Color.White.copy(alpha = 0.32f), Color.Transparent), Offset(cx + cw * 0.28f, cy + ch * 0.12f), cw * 0.55f),
            Offset(cx, cy), Size(cw, ch), r)
        // lid seam + rim light
        drawLine(lerp(case, Color.Black, 0.45f).copy(alpha = 0.55f), Offset(cx + ch * 0.1f, cy + ch * 0.34f), Offset(cx + cw - ch * 0.1f, cy + ch * 0.34f), 1.4.dp.toPx())
        drawLine(Color.White.copy(alpha = 0.18f), Offset(cx + ch * 0.1f, cy + ch * 0.34f + 1.6.dp.toPx()), Offset(cx + cw - ch * 0.1f, cy + ch * 0.34f + 1.6.dp.toPx()), 1.dp.toPx())
        // wordmark
        if (b.wordmark.isNotEmpty()) {
            val lay = tm.measure(b.wordmark, TextStyle(color = ink.copy(alpha = 0.92f), fontSize = (cw / 8.5f / density).sp,
                fontWeight = FontWeight.SemiBold, letterSpacing = 0.3.sp))
            drawText(lay, topLeft = Offset(w / 2 - lay.size.width / 2, cy + ch * 0.62f - lay.size.height / 2))
        }
        // status LED
        drawCircle(Color(0xFF34C759).copy(alpha = 0.9f), 2.dp.toPx(), Offset(w / 2, cy + ch * 0.86f))
        // buds, hovering above the case, slightly out of phase
        for (i in 0..1) {
            val dir = if (i == 0) -1f else 1f
            val bx = w / 2 + dir * cw * 0.2f
            val by = cy - ch * 0.62f - (if (i == 0) t else 1 - t) * 6.dp.toPx()
            val head = cw * 0.13f; val stemW = head * 0.62f; val stemH = head * 2.3f
            rotate(dir * 13f, Offset(bx, by)) {
                drawRoundRect(Brush.horizontalGradient(listOf(lerp(bud, Color.White, 0.18f), bud, lerp(bud, Color.Black, 0.3f)), bx - stemW / 2, bx + stemW / 2),
                    Offset(bx - stemW / 2, by), Size(stemW, stemH), CornerRadius(stemW / 2))
                drawCircle(Brush.radialGradient(listOf(lerp(bud, Color.White, 0.3f), bud, lerp(bud, Color.Black, 0.35f)), Offset(bx - dir * head * 0.25f, by - head * 0.3f), head * 1.25f),
                    head, Offset(bx - dir * head * 0.2f, by))
                drawCircle(lerp(bud, Color.Black, 0.5f), head * 0.42f, Offset(bx - dir * head * 0.95f, by + head * 0.05f))
                drawCircle(ink.copy(alpha = 0.85f), stemW * 0.12f, Offset(bx, by + stemH * 0.78f))
            }
        }
    }
}

// ============================================================ settings
/** Back chevron + title on one line, big readable section titles, one card per section, nothing technical. */
@Composable private fun SettingsScreen(back: () -> Unit) {
    val c = LocalContext.current
    val p = LocalPal.current
    var earbudMic by remember { mutableStateOf(Prefs.earbudMic(c)) }
    var tick by remember { mutableIntStateOf(0) }
    var showLog by remember { mutableStateOf(false) }
    LaunchedEffect(Unit) { while (true) { delay(1000); tick++ } }

    Column(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(horizontal = 20.dp)) {
        Row(Modifier.padding(top = 12.dp, bottom = 4.dp), verticalAlignment = Alignment.CenterVertically) {
            Box(Modifier.size(40.dp).clip(CircleShape).clickable(onClick = back), contentAlignment = Alignment.Center) {
                Canvas(Modifier.size(18.dp)) {
                    val w = size.width; val s = 2.4.dp.toPx()
                    drawLine(p.label, Offset(w * 0.68f, w * 0.1f), Offset(w * 0.28f, w * 0.5f), s, StrokeCap.Round)
                    drawLine(p.label, Offset(w * 0.28f, w * 0.5f), Offset(w * 0.68f, w * 0.9f), s, StrokeCap.Round)
                }
            }
            Spacer(Modifier.width(6.dp))
            T("Settings", 28, FontWeight.Bold)
        }

        Heading("Preferred apps", "Used when you don't name an app.")
        PreferredApps()

        Heading("Listening")
        Group {
            SwitchRow("Earbud microphone", "Music pauses while you talk", earbudMic) {
                earbudMic = it; Prefs.set(c, Prefs.server(c), Prefs.secret(c), it)
            }
            Divider()
            var wakeOn by remember { mutableStateOf(Prefs.wake(c)) }
            val model = remember(tick) { WakeModel.state to WakeModel.percent }
            val ready = model.first == WakeModel.State.READY || WakeModel.ready(c)
            val sub = when {
                model.first == WakeModel.State.DOWNLOADING -> "Downloading voice model · ${model.second}%"
                model.first == WakeModel.State.FAILED -> "Download failed · tap to retry"
                !ready -> "Voice model not downloaded · tap to get it"
                wakeOn -> "On · say “Hello aear”"
                else -> "Ready · works offline, nothing leaves the phone"
            }
            Box(Modifier.clickable(enabled = !ready && model.first != WakeModel.State.DOWNLOADING) { WakeModel.ensure(c) }) {
                SwitchRow("“Hello aear” (beta)", sub, wakeOn && ready) { on ->
                    if (!ready) WakeModel.ensure(c) else { wakeOn = on; OmiService.wake(c, on) }
                }
            }
        }

        Heading("Control apps", "Only for tasks inside other apps, like ordering food.")
        Group {
            val on = remember(tick) { OmiAccess.enabled(c) }
            SwitchRow("Let aear operate apps", if (on) "Google Pay blocks payments while on" else "Off", on) { want ->
                // Turning off works from here; turning on is yours to do in Android's Accessibility settings.
                if (!want && OmiAccess.instance != null) OmiAccess.instance?.disableSelf()
                else c.startActivity(Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS))
            }
        }

        Heading("Privacy")
        Group {
            Row(Modifier.fillMaxWidth().clickable { History.clear(c); Buds.forget(c) }.padding(horizontal = 16.dp, vertical = 16.dp)) {
                T("Forget recent conversation", 17, color = Color(0xFFFF3B30))
            }
        }

        if (BuildConfig.DEBUG) {
            Row(Modifier.fillMaxWidth().clickable { showLog = !showLog }.padding(start = 4.dp, top = 36.dp, bottom = 8.dp)) {
                T(if (showLog) "Hide log" else "Show log", 15, color = p.secondary)
            }
            if (showLog) Group {
                val lines = remember(tick) { OmiLog.lines.takeLast(40).joinToString("\n") }
                T(lines.ifEmpty { "Nothing yet." }, 11, color = p.secondary, mono = true, modifier = Modifier.padding(16.dp))
            }
        }
        Spacer(Modifier.height(48.dp))
    }
}

@Composable private fun Heading(title: String, sub: String? = null) {
    Column(Modifier.padding(start = 4.dp, top = 36.dp, bottom = 10.dp)) {
        T(title, 22, FontWeight.SemiBold)
        if (sub != null) T(sub, 15, color = LocalPal.current.secondary)
    }
}

@Composable private fun SwitchRow(title: String, sub: String, on: Boolean, onChange: (Boolean) -> Unit) {
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 14.dp), verticalAlignment = Alignment.CenterVertically) {
        Column(Modifier.weight(1f)) { T(title, 17); T(sub, 14, color = LocalPal.current.secondary) }
        IosSwitch(on, onChange)
    }
}

/** The app's real launcher icon (the phone's own SMS app for "SMS"). */
@Composable private fun AppIcon(pkg: String, size: Int = 32) {
    val c = LocalContext.current
    val bmp = remember(pkg) {
        runCatching {
            val real = if (pkg == "sms") android.provider.Telephony.Sms.getDefaultSmsPackage(c) ?: return@runCatching null else pkg
            val d = c.packageManager.getApplicationIcon(real)
            val b = Bitmap.createBitmap(144, 144, Bitmap.Config.ARGB_8888)
            d.setBounds(0, 0, 144, 144); d.draw(android.graphics.Canvas(b)); b.asImageBitmap()
        }.getOrNull()
    }
    if (bmp != null) Image(bmp, null, Modifier.size(size.dp).clip(RoundedCornerShape((size * 0.23).dp)))
    else Box(Modifier.size(size.dp).clip(RoundedCornerShape((size * 0.23).dp)).background(LocalPal.current.fill))
}

@Composable private fun PreferredApps() {
    val c = LocalContext.current
    val p = LocalPal.current
    val cats = remember { AppPrefs.CATEGORIES.map { it to AppPrefs.options(c, it) }.filter { it.second.isNotEmpty() } }
    var open by remember { mutableStateOf<String?>(null) }
    var version by remember { mutableIntStateOf(0) }
    Group {
        cats.forEachIndexed { i, (cat, opts) ->
            if (i > 0) Divider()
            val chosen = remember(version) { AppPrefs.chosen(c, cat) }
            Row(Modifier.fillMaxWidth().clickable(enabled = opts.size > 1) { open = if (open == cat.key) null else cat.key }
                .padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
                T(cat.title, 17, modifier = Modifier.weight(1f))
                if (chosen != null) { AppIcon(chosen.pkg, 28); Spacer(Modifier.width(10.dp)) }
                T(chosen?.label ?: "None", 17, color = p.secondary)
                if (opts.size > 1) T("  ›", 17, color = p.secondary)
            }
            if (open == cat.key) opts.forEach { o ->
                Row(Modifier.fillMaxWidth().clickable { AppPrefs.set(c, cat, o); version++; open = null }
                    .padding(start = 28.dp, end = 16.dp, top = 10.dp, bottom = 10.dp), verticalAlignment = Alignment.CenterVertically) {
                    AppIcon(o.pkg, 32); Spacer(Modifier.width(14.dp))
                    T(o.label, 17, modifier = Modifier.weight(1f))
                    if (chosen?.pkg == o.pkg) T("✓", 17, FontWeight.SemiBold, color = p.blue)
                }
            }
        }
    }
}

@Composable private fun Field(label: String, value: String, hidden: Boolean = false, onChange: (String) -> Unit) {
    val p = LocalPal.current
    Row(Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = 12.dp), verticalAlignment = Alignment.CenterVertically) {
        T(label, 17, modifier = Modifier.width(72.dp))
        BasicTextField(value, onChange, singleLine = true, textStyle = TextStyle(color = p.secondary, fontSize = 17.sp),
            cursorBrush = SolidColor(p.blue), modifier = Modifier.weight(1f),
            visualTransformation = if (hidden) androidx.compose.ui.text.input.PasswordVisualTransformation() else androidx.compose.ui.text.input.VisualTransformation.None)
    }
}

@Composable private fun IosSwitch(on: Boolean, onChange: (Boolean) -> Unit) {
    val p = LocalPal.current
    val x by animateFloatAsState(if (on) 1f else 0f, tween(180), label = "knob")
    val track by animateColorAsState(if (on) p.green else p.fill, tween(180), label = "track")
    Box(Modifier.size(51.dp, 31.dp).clip(RoundedCornerShape(50)).background(track).clickable { onChange(!on) }) {
        Box(Modifier.padding(start = (2 + 20 * x).dp, top = 2.dp).size(27.dp).clip(CircleShape).background(Color.White))
    }
}
