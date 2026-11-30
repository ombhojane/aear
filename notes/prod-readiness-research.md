# aear production readiness: payments block, earbud trigger, in-app mic

Research + diagnosis, 30 Nov 2026. Phone was not connected, so the log-based parts are inferred from code.

## 1. The "risky app" alerts and Google Pay "Payments blocked"

### What happens, mechanically
- Google Pay India calls the **Play Integrity API** and reads `environmentDetails.appAccessRiskVerdict`. Values:
  `KNOWN_/UNKNOWN_` + `CAPTURING | CONTROLLING | OVERLAYS`. KNOWN = installed by Google Play or preloaded;
  UNKNOWN = everything else (our sideloaded debug APK). CONTROLLING = an enabled accessibility service that can
  act on the screen; CAPTURING = can read the screen / take screenshots; OVERLAYS = "draw over other apps".
  (developer.android.com/google/play/integrity/verdicts)
- aear's service declares `canPerformGestures`, `canRetrieveWindowContent`, `canTakeScreenshot` and the app holds
  `SYSTEM_ALERT_WINDOW` → GPay sees UNKNOWN_CONTROLLING + UNKNOWN_CAPTURING (+ OVERLAYS). Its help page says it
  blocks on "unknown or unauthorised app(s) with active accessibility permissions" and tells users to turn
  accessibility off and uninstall (support.google.com/pay/india/answer/17165523).
- Since GPay 356 (late Oct 2026, server-side rollout) the verdict **latches**: "Some apps have permission to make
  payments… Restart your phone to unblock." Only a real reboot clears it; force-stop does not
  (github.com/gdr1999/gpay-india-accessibility-fix, Pixel 11 / Android 17, Nov 2026). Paytm/PhonePe/BHIM read the
  same verdict but, per that author, do not currently block on it.
- The **only exemption** in the verdict is "verified accessibility services that have been through an enhanced
  Google Play accessibility review" — then the app does not produce CAPTURING/CONTROLLING/OVERLAYS at all, even
  when installed from outside Play. Route: publish on Play with `isAccessibilityTool="true"` (or request review).
  Being merely installed from Play is NOT enough: MacroDroid (on Play) still triggers the block (KNOWN_CONTROLLING).
- The "risky app" / "App scan recommended" / "Harmful app blocked" alerts are **Play Protect**: sideloaded apps
  with ACCESSIBILITY, NOTIFICATION_LISTENER or SMS permissions are classed high-risk and blocked/warned when
  installed from "internet sideloading sources" (developers.google.com/android/play-protect/warning-dev-guidance).
  adb installs get the lighter "scan recommended" prompt. Installing through Play (any track, internal testing
  included) removes this and the Android 13+ "restricted settings" dance.

### The policy wall (this is the real constraint)
Google Play "Use of the AccessibilityService API" (answer/10964491), current text:
- "Any use of the Accessibility API that enables an app to autonomously initiate, plan, and execute actions or
  decisions … is strictly prohibited." Deterministic rule-based automation is allowed.
- "Verified accessibility tools, identified by the isAccessibilityTool="true" flag, are exempt from this
  prohibition and may use the Accessibility API for autonomous functionality" for "the app's core purpose of
  assisting people with disabilities."
- Eligibility: only services "designed to help people with disabilities". The page says a voice assistant that
  happens to help motor-impaired users "would not qualify"; its non-tool list names "automation tools, assistants".
- Play Protect warns if `isAccessibilityTool` is declared by an app that is not one. Android 17 Advanced
  Protection mode (opt-in) cuts all non-verified services off entirely.

So for a **general consumer assistant**, an LLM-driven screen agent on the Accessibility API is not Play-shippable
at all in 2026 — independent of the GPay block. For an **assistive tool for blind / low-vision users** (the Wispr
positioning), it is the one sanctioned path, and it also makes GPay stop blocking.

### What others do
- AGI (com.agiinc.androidagent, on Play): sells itself as "phone use" for everyone, accessibility service, confirms
  before anything financial. Listing could not be read; its policy status is unknown and it is the obvious thing
  Google's Nov 2025 wording targets.
- OpenPhoneUse, PhoneGo, phone-agent (GitHub): APK sideload only, not on Play; README warns about Play Protect
  "Harmful app blocked"; refuse apps that block screen capture (banking) or ask before paying. PhoneGo avoids the
  accessibility service for actions by using **wireless debugging (UIAutomator via adb-over-wifi)** — re-pair after
  reboot, Developer options on, which the GPay-fix author says can itself trip checks.
- dedgram (GitHub, Oct 2026): hit the same GPay block; fix = bind the service only during an explicit, bounded
  session, `disableSelf()` after, drop global gestures and overlay. Re-enabling needs the user to flip the toggle
  in Settings each time (no API to re-enable without `WRITE_SECURE_SETTINGS`, which is adb-grant only).
- The Google-blessed future: **AppFunctions** (Android 16, "MCP for apps") + Android 17 **automation controls**
  (Settings → Permission manager → assistant → per-app Always/Ask/Don't allow; "direct app functions" or "screen
  automation"). Both are gated to system assistants / `EXECUTE_APP_FUNCTIONS` and Gemini private preview today.
  A third party holding ROLE_ASSISTANT may get this later; not usable now.
- `accessibilityDataSensitive` (Android 16): apps like Revolut mark views so non-tool services cannot see or act on
  them. Payment screens will go dark to a non-verified agent regardless of GPay's block.

### Options and trade-offs
| Option | GPay works? | Play-shippable? | UX | Cost |
|---|---|---|---|---|
| A. Verified accessibility tool (`isAccessibilityTool`, enhanced review) | yes, fully exempt | yes, and the only route for autonomous action | best: service stays on | aear's core purpose must truly be assisting blind/low-vision users; marketing, onboarding and the Play form must say so; review time unknown |
| B. Screen agent off by default, opt-in "Control apps" power mode; warn that GPay blocks while on; one-tap `disableSelf()` | yes while off; latch until reboot once it was on | only as "deterministic" automation, i.e. not the LLM agent | fine for the 90% that is intents/APIs; agent is a hassle | small |
| C. Session-bound service (dedgram) | same latch problem | same policy problem | user flips a Settings toggle per task: dead on arrival for earbuds | medium |
| D. Wireless-debugging automation (PhoneGo) | probably, untested; Developer options may trip | not a Play app pattern | re-pair after every reboot: non-dev hostile | medium |
| E. Wait for AppFunctions / Android 17 assistant automation | yes | yes | ideal | not available to third parties today |

Recommendation: **B now, A as the product decision.** Everything except `do_in_app` and the WhatsApp send-tap
works through public intents/APIs with no accessibility service. Ship that as the default aear. The screen agent
becomes the "Control apps" mode, off by default, with an honest switch ("Google Pay blocks payments while this is
on; turn it off and restart to pay"). In parallel, if aear is for blind users (the Wispr brief), build the
onboarding, listing and Play declaration around that and submit for the enhanced review: that is how TalkBack-class
tools get exempted from the GPay verdict. If aear is meant as a general assistant, the LLM screen agent cannot be
on Play on the Accessibility API, and the honest plan is intents + AppFunctions when they open.

WhatsApp without accessibility: the `whatsapp_message` intent opens the chat with text prefilled; the user taps
send (or we keep the send-tap only inside the opt-in mode). SMS, calls, music, navigation, calendar, torch,
notifications, reminders need nothing.

Immediate user-side fix for omi's phone: Settings → Accessibility → turn aear "control apps" off → restart the
phone → GPay works again.

## 2. Earbud long-press rarely starts aear

Two layers.

### Layer 1 (always fails today): the session dies on purpose
`TriggerActivity` → `OmiService.toggle` → `LiveSession.start()` → `fetchToken()` → server `/token` →
**HTTP 410 "Gemini Live is shelved; use /turn"** → `fail()` → oops tone → `finish()`. The mic opens for ~300 ms,
then the "listening" notification vanishes. From the user's side: "it turned on then shut down", or nothing.
`Brain.kt` (gpt-6-luna) is text-only; there is no speech path in the app. L3 (voice) was never rebuilt after
shelving Gemini Live. **This is also bug 3** (tap-to-talk inside the app).

### Layer 2 (intermittent): the trigger route
- A bud long-press is HFP `AT+BVRA`. `HeadsetService` fires `ACTION_VOICE_COMMAND` and waits ~5 s for the
  target app to call `BluetoothHeadset.startVoiceRecognition(device)`; presses in that window are dropped
  (KeyMapper #2275, Samsung). We never call it → every press costs a 5 s dead window → "sometimes works".
- `VOICE_COMMAND` resolution: the Bluetooth stack starts whichever activity is the preferred handler. On Pixel /
  Android 17 the Google app's `HandsFreeActivity` is the saved default (`mAlways=true`) and it now rejects
  third-party callers (home-assistant/android #7834, Everypods #121). ColorOS likely has its own preferred entry.
  Our `priority="1000"` filter does not beat a saved preference. Fix on the phone: Settings → Apps → Google →
  Open by default → Clear defaults, then pick aear in the chooser; or hold the ASSISTANT role, which makes the
  power-button/gesture path (`VoiceInteractionManager.showSessionForActiveService`) reliable even when HFP is not.
- `VoiceInteractionSession.onShow` → `startAssistantActivity(TriggerActivity)` → `hide()` is fine, but the
  session must `startVoiceRecognition` (needs runtime `BLUETOOTH_CONNECT`) to close the BVRA window at once.
- Our `MODE_IN_COMMUNICATION` + `setCommunicationDevice(SCO)` routing is correct for the bud mic.

## 3. Tap-to-talk in the app "shuts down as soon as I speak"
Same as 2.1: the token request fails ~300–800 ms after the chirp, exactly when the user starts speaking.

## 4. What Bolo (paytm-hackathon) does that aear should copy
`app/frontend/src/features/bolo/BoloScreen.tsx` + backend `portal-voice.service.ts`:
- Record 16 kHz mono AAC @32 kbps from `voice_recognition` source, metering every 50 ms.
- VAD tuned on a real OPPO: floor = 20th percentile of the last 2.5 s (learnt for 0.6 s, ignores the −160 dB
  mic wake-up), level smoothed 50/50, "spoke" = 2 strong slices (+15 dB over floor) and 5 voiced slices (+9 dB),
  done = 0.9 s below max(floor+9, own-voice median −8 dB), hard caps 15 s / 8 s if nothing said.
- Auto-submit on end of speech; one server round trip does STT + understanding; server TTS streamed as PCM with a
  6 s guard that falls back to the phone's TTS; speaks the answer, re-listens automatically when the server asked a
  question; `hush()` on any new input; warm call when the screen opens.
- Interruption: tapping the orb while speaking stops the voice and listens.

## 5. Build plan (voice loop first, then the switch)
1. **L3 voice loop in `OmiService`** (replace `LiveSession`'s Gemini WebSocket):
   chirp → record PCM/AAC from the bud mic → Bolo VAD → POST `/turn` with `audio` (server: gpt-transcribe with
   contact-name `keywords`, languages hi+en, then the existing brain) → `Brain.speak` → if reply ends in a
   question, re-listen; else close. Keep 180 s cap, barge-in by tap.
2. **Server `/turn` accepts `audio`** (base64 + mime) and returns `heard` + `reply` as `lab/stt` already proved.
3. **Trigger hardening:** call `BluetoothHeadset.startVoiceRecognition/stopVoiceRecognition` on trigger
   (runtime `BLUETOOTH_CONNECT`), keep ASSIST + VOICE_COMMAND filters, add a "Set aear as assistant" step in
   setup with the clear-Google-defaults instruction, log the resolved component on every trigger.
4. **Accessibility becomes opt-in** ("Control apps" off by default; warning copy about Google Pay; `disableSelf()`
   button; remove `SYSTEM_ALERT_WINDOW` unless the mode is on). WhatsApp send-tap only inside that mode.
5. **Play internal testing track** for omi's own phone: kills Play Protect warnings and restricted-settings.
6. Product decision on A (assistive tool + enhanced review) vs general assistant.

## Status 30 Nov 2026 (after the fix session)
- Fixed: voice loop (Bolo-style, server STT), crash on long-press without mic permission, follow-up listening,
  orphaned tool calls poisoning a conversation ("my brain hiccuped"), long-press routing (onboarding step), Settings
  redesign, screen agent opt-in.
- On omi's phone: Penny (com.zave.penny) holds an accessibility service, which alone can trigger the Google Pay block.
- Wake word: sherpa-onnx KWS gigaspeech 3.3M works on synthetic voices (17/24, 0 false triggers on 25 negatives) but
  barely fires on omi's real voice through the phone mic; Moonshine-tiny also garbles it; only cloud Whisper hears
  "Hey ear, hey ear, hey ear". Next: train a dedicated wake model (openWakeWord-style) on synthetic Indian voices +
  omi's recordings. Debug hook: `adb shell am start -n app.omisaur.ear/.TriggerActivity --ez dump_wake true` writes the
  last 20 s the listener heard to files/wake-dump.wav.
- gpt-transcribe returns "" for a bare repeated "hey ear"; whisper-1 does not.

### Wake word bake-off on omi's real phone-mic clip ("Hey ear ×3", 30 Nov 2026)
| Engine | Heard | Size | Licence |
|---|---|---|---|
| sherpa KWS gigaspeech 3.3M | nothing at usable thresholds | 5 MB | Apache-2.0 |
| Moonshine tiny (sherpa) | "He is he is he is…" | 30 MB | MIT |
| **Kroko streaming zipformer en** | **"Hey ear, hey, hey"** (20 s in 0.5 s on Mac) | 70 MB fp32 | Coqui Public (non-commercial; paid commercial) |
| NeMo fast-conformer CTC 80ms int8 | "eight e a e r a e" | 132 MB | CC-BY-4.0 |
| gpt-4o-mini-transcribe (cloud) | "Hey ear, hey ear, hey ear." | — | API |
| gpt-transcribe (cloud) | "" (empty!) | — | API |
Server STT now runs gpt-transcribe + gpt-4o-mini-transcribe in parallel and falls back when the first is empty/cut off.
Trainers: livekit-wakeword (Apache-2.0, needs LiveKit Cloud for TTS, ~1 h on Apple silicon, no Kotlin client);
openWakeWord (Colab T4 1.5–2 h, Android runtime exists: Re-MENTIA/openwakeword-android-kt). Real-voice positives
moved one project's recall 53% → 70%.

### Wake word, end of 30 Nov 2026: what was tried and why it still fails
1. sherpa KWS 3.3M (phone mic): fires on synthetic voices, never on omi.
2. Kroko streaming ASR + text match (phone mic): heard "Hey ear" in a recorded clip, but live the phone mic is far-field
   and Android silences a background mic unless listening began while the app was visible (re-armed on every app open).
3. Kroko on the earbud SCO mic (only while no music): local text is mostly "" or wrong ("higher", "hello here", "appear").
   The buds' AGC lifts room/TV speech to full scale, so loudness cannot isolate the wearer; 20+ s of "speech" per 30 s.
4. Two-stage (short utterance → cloud gpt-4o-mini-transcribe): single utterances come back "", "Here here.", "So er...",
   "Hello, here." — "aear" = "ear" is a short vowel-only word, ambiguous even for a cloud model.
5. Android on-device SpeechRecognizer via piped audio: en-GB installed, en-IN downloadable; returned no-match/empty even
   for clean synthetic speech → not usable as is.
Conclusion: no off-the-shelf model detects this phrase in omi's voice. Options: (a) train a dedicated model on omi's
recordings + synthetic Indian voices (openWakeWord / livekit-wakeword); (b) a longer, consonant-rich wake phrase
(guidance: 3+ syllables, ~8 phonemes), e.g. "Okay aear buddy"-style, which stock models can hear. Earbud long-press and
tap-to-talk are the reliable triggers.
