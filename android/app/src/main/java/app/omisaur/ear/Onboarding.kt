package app.omisaur.ear

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.PowerManager
import android.provider.Settings
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.animation.AnimatedContent
import androidx.compose.animation.fadeIn
import androidx.compose.animation.fadeOut
import androidx.compose.animation.togetherWith
import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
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
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay

/**
 * First run, one screen at a time. Each screen says why in one line, then ONE tap: runtime permissions are asked as
 * one batch (Android shows its dialogs back to back), special ones open the exact Settings page and the flow moves
 * on by itself when you come back with it done. Only the microphone is required; everything else has "Not now"
 * and stays reachable from Settings. Ends with a live first try.
 */
object Onboarding {
    private fun sp(c: Context) = c.getSharedPreferences("onboarding", Context.MODE_PRIVATE)
    fun done(c: Context) = sp(c).getBoolean("done", false) && granted(c, Manifest.permission.RECORD_AUDIO)
    fun finish(c: Context) = sp(c).edit().putBoolean("done", true).apply()
    fun skipped(c: Context, id: String) = sp(c).getBoolean("skip_$id", false)
    fun skip(c: Context, id: String) = sp(c).edit().putBoolean("skip_$id", true).apply()

    class Step(
        val id: String, val title: String, val body: String, val cta: String, val optional: Boolean,
        val perms: Array<String> = emptyArray(),
        val isDone: (Context) -> Boolean,
        val open: ((Context) -> Unit)? = null,
    )

    /** Where an earbud long-press (Bluetooth VOICE_COMMAND) lands today: our package, "android" (a chooser), or another app. */
    fun voiceCommandTarget(c: Context): String? =
        c.packageManager.resolveActivity(Intent(Intent.ACTION_VOICE_COMMAND), PackageManager.MATCH_DEFAULT_ONLY)?.activityInfo?.packageName

    fun steps(c: Context): List<Step> = buildList {
        add(Step("hear", "Let aear hear you",
            "aear listens through your earbud's mic, only after you long-press a bud or tap the button, and stops when you stop talking.",
            "Continue", optional = false,
            perms = buildList {
                add(Manifest.permission.RECORD_AUDIO); add(Manifest.permission.BLUETOOTH_CONNECT)
                if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
            }.toTypedArray(),
            isDone = { granted(it, Manifest.permission.RECORD_AUDIO, Manifest.permission.BLUETOOTH_CONNECT) }))
        add(Step("act", "Let aear call and text for you",
            "“Call Soham”, “Text Mom I'm on my way”, “What's on today?”. It only reaches people when you ask it to.",
            "Continue", optional = true,
            perms = arrayOf(Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE, Manifest.permission.SEND_SMS,
                Manifest.permission.READ_CALENDAR, Manifest.permission.WRITE_CALENDAR),
            isDone = { granted(it, Manifest.permission.READ_CONTACTS, Manifest.permission.CALL_PHONE, Manifest.permission.SEND_SMS) }))
        add(Step("assistant", "Make the earbud button open aear",
            "On the next screen, choose aear as your digital assistant app, then come back here.",
            "Open settings", optional = true,
            isDone = { ctx -> ctx.getSystemService(android.app.role.RoleManager::class.java)?.isRoleHeld(android.app.role.RoleManager.ROLE_ASSISTANT) == true },
            open = { ctx -> ctx.startActivity(Intent(Settings.ACTION_VOICE_INPUT_SETTINGS)) }))
        add(Step("longpress", "Send the long-press to aear",
            "Your phone sends an earbud long-press to Google first. Tap “Open by default”, then “Clear defaults”, and come back. " +
                "Then pick aear and “Always”.",
            "Fix it", optional = true,
            isDone = { voiceCommandTarget(it) == it.packageName },
            open = { ctx ->
                val target = voiceCommandTarget(ctx)
                if (target == null || target == "android") {
                    // No saved default any more: show Android's chooser now so "aear · Always" can be picked.
                    ctx.startActivity(Intent(Intent.ACTION_VOICE_COMMAND).putExtra("aear_setup", true).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                } else ctx.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$target")))
            }))
        add(Step("battery", "Keep aear ready in your pocket",
            "So a long-press works with the screen off. One tap on the next dialog.",
            "Allow", optional = true,
            isDone = { ctx -> ctx.getSystemService(PowerManager::class.java).isIgnoringBatteryOptimizations(ctx.packageName) },
            open = { ctx -> ctx.startActivity(Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS, Uri.parse("package:${ctx.packageName}"))) }))
        add(Step("apps", "Let aear open apps",
            "So “Navigate home” or “Play Arijit on YouTube” can open the app while your phone stays in your pocket. Turn on aear on the next screen.",
            "Open settings", optional = true,
            isDone = { Settings.canDrawOverlays(it) },
            open = { ctx -> ctx.startActivity(Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:${ctx.packageName}"))) }))
        add(Step("notifs", "Catch up on what you missed",
            "“What did I miss?” reads out your latest notifications. Turn on aear on the next screen.",
            "Open settings", optional = true,
            isDone = { NotifStore.enabled(it) },
            open = { ctx -> ctx.startActivity(Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)) }))
    }

    /** The step to show now: the first one that is neither done nor skipped (null = all through). */
    fun current(c: Context): Step? = steps(c).firstOrNull { !it.isDone(c) && !skipped(c, it.id) }
}

@Composable fun OnboardingFlow(onFinished: () -> Unit) {
    val c = LocalContext.current
    val p = LocalPal.current
    var tick by remember { mutableIntStateOf(0) }
    var welcomed by remember { mutableStateOf(false) }
    var asked by remember { mutableStateOf(setOf<String>()) }      // runtime groups already shown once
    // Coming back from Settings or a system dialog: re-check every half second and move on by itself.
    LaunchedEffect(Unit) { while (true) { delay(500); tick++ } }
    val launcher = rememberLauncherForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) { tick++ }
    val all = remember { Onboarding.steps(c) }
    val step = remember(tick) { Onboarding.current(c) }
    val index = step?.let { s -> all.indexOfFirst { it.id == s.id } } ?: all.size

    Column(Modifier.fillMaxSize().padding(horizontal = 28.dp)) {
        // progress: thin segments, Apple-style
        Row(Modifier.fillMaxWidth().padding(top = 18.dp), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
            all.indices.forEach { i ->
                Box(Modifier.weight(1f).height(3.dp).clip(RoundedCornerShape(2.dp))
                    .background(if (welcomed && i < index) p.label else p.fill))
            }
        }
        AnimatedContent(targetState = if (!welcomed) "welcome" else step?.id ?: "done", label = "step",
            transitionSpec = { fadeIn() togetherWith fadeOut() }, modifier = Modifier.weight(1f)) { id ->
            Column(Modifier.fillMaxSize()) {
                when (id) {
                    "welcome" -> {
                        EarbudsStage(Buds.connected(c), Modifier.fillMaxWidth().height(300.dp).padding(top = 24.dp))
                        T("aear", 44, FontWeight.Bold)
                        Spacer(Modifier.height(8.dp))
                        T("Your earbuds, now an assistant that gets things done. Long-press a bud, say it, done.", 19, color = p.secondary)
                    }
                    "done" -> {
                        Spacer(Modifier.height(120.dp))
                        T("You're set.", 40, FontWeight.Bold)
                        Spacer(Modifier.height(12.dp))
                        T("Long-press a bud, or tap below, and say “What's the weather?”. Stop talking and aear answers.", 19, color = p.secondary)
                    }
                    else -> {
                        val s = Onboarding.steps(c).first { it.id == id }
                        Spacer(Modifier.height(120.dp))
                        T("${index + 1} of ${all.size}", 15, FontWeight.SemiBold, color = p.secondary)
                        Spacer(Modifier.height(10.dp))
                        T(s.title, 34, FontWeight.Bold)
                        Spacer(Modifier.height(14.dp))
                        T(s.body, 19, color = p.secondary)
                        val blocked = s.perms.isNotEmpty() && s.id in asked && !s.isDone(c)
                        if (blocked) {
                            Spacer(Modifier.height(14.dp))
                            T("Android didn't show the prompt again. Allow it in Settings → Permissions.", 15, color = p.secondary)
                        }
                    }
                }
            }
        }
        // one primary action under the thumb, a quiet escape below it
        val label = when {
            !welcomed -> "Get started"
            step == null -> "Try it now"
            step.perms.isNotEmpty() && step.id in asked && !step.isDone(c) -> "Open settings"
            else -> step.cta
        }
        Box(Modifier.fillMaxWidth().height(56.dp).clip(RoundedCornerShape(16.dp)).background(p.blue).clickable {
            when {
                !welcomed -> welcomed = true
                step == null -> { Onboarding.finish(c); onFinished(); OmiService.toggle(c, "onboarding") }
                step.perms.isNotEmpty() && step.id in asked ->
                    c.startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:${c.packageName}")))
                step.perms.isNotEmpty() -> { asked = asked + step.id; launcher.launch(step.perms) }
                else -> runCatching { step.open?.invoke(c) }.onFailure { Onboarding.skip(c, step.id); tick++ }
            }
        }, contentAlignment = Alignment.Center) {
            T(label, 17, FontWeight.SemiBold, color = Color.White)
        }
        val quiet = when {
            !welcomed -> null
            step == null -> "Go to the app"
            step.optional -> "Not now"
            else -> null
        }
        Box(Modifier.fillMaxWidth().height(52.dp).clickable(enabled = quiet != null) {
            if (step == null) { Onboarding.finish(c); onFinished() } else { Onboarding.skip(c, step.id); tick++ }
        }, contentAlignment = Alignment.Center) {
            if (quiet != null) T(quiet, 17, color = p.blue, align = TextAlign.Center)
        }
        Spacer(Modifier.height(12.dp))
    }
}
