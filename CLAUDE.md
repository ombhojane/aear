# aear

aear turns cheap Bluetooth earbuds (tested with boAt Airdopes) into a voice assistant that acts on the phone:
messages, calls, music, reminders, and a screen agent that operates other apps. Owner: omi. Formerly "Omi Ear";
the Android package `app.omisaur.ear` and the Cloud Run service `omi-ear` keep the old names on purpose
(changing the package makes Android treat it as a new app and drops every permission).

## Layout

| Path | What |
|---|---|
| `server/` | Bun server: `/turn` brain loop (`brain.ts`), tools, screen agent (`agent.ts`), learned habits (`habits.ts`), persona (`persona.txt`). Deployed to Cloud Run. Has its own `CLAUDE.md` (Bun conventions). |
| `android/` | Kotlin + Compose app (`app/src/main/java/app/omisaur/ear/`): earbud taps → speech → server → phone actions, accessibility service for the screen agent. |
| `lab/text/` | Level-1 text evals: `cases.ts` + `run.ts` (drives the production `turn()` with a fake phone). |
| `lab/stt/` | Speech-to-text bake-off on Indian clips. |
| `brand/` | Name + icon rounds. Locked icon: `brand/logos/r11/c-no-star-ring.png`. Board: https://claude.ai/artifact/Eik4GBcUxxwEvYSr6KfcDe. Generators `gen.ts` / `gen2.ts` (OpenAI images). |
| `server/site/` | Public landing page (aear.apk + index.html + a/ images), served by the server at `/`, `/a/*`, `/aear.apk` with no secret; everything else stays gated. Live: https://omi-ear-276030808627.asia-south1.run.app |
| `notes/` | Cost math, hackathon submissions (`wispr-*.md`). |
| `docs/` | Older HTML boards (feasibility, OSS landscape, original Omi Ear plan). |
| `client/`, `probe/` | Early macOS Swift prototypes (earbud tap probe, Live client). History. |
| `attic/` | Dead code kept for history. Never run `attic/mandi-probes`. |

## How a voice turn works (Nov 30 2026)

- Trigger: earbud long-press (Bluetooth HFP `AT+BVRA` → `VOICE_COMMAND` → `TriggerActivity`; the phone must route
  VOICE_COMMAND to aear, see onboarding), the assist gesture, the in-app button, or "Hey aear" (beta).
- `OmiService.VoiceSession`: `BluetoothHeadset.startVoiceRecognition` (closes the 5 s BVRA window) + SCO earbud mic →
  record 16 kHz PCM → end of speech on the phone (`Vad`, ported from Bolo: 1.2 s quiet; waits 10 s for you to start,
  15 s on follow-ups) → `Brain.voice` POSTs WAV to `/turn` (server: gpt-transcribe → brain) → phone tools →
  Android TTS over A2DP → listens again for 15 s unless the answer launched something (call/music/maps).
- Gemini Live is gone from the app; `/token` returns 410.
- First run = `Onboarding.kt` (one screen per permission group, auto-advances). The screen agent ("Control apps",
  accessibility) is opt-in from Settings because Google Pay blocks payments while it is on
  (see notes/prod-readiness-research.md).
- Activation cue: rising beep + the word "Listening" (pre-rendered with the phone's TTS, played on the earbud call
  channel; mic audio before the cue ends is discarded). Follow-ups get a short beep. Empty transcript → "Sorry, I
  didn't catch that" and one more listen.
- Server STT runs gpt-transcribe and gpt-4o-mini-transcribe in parallel; the second wins when the first is empty or
  cut off (it was, on omi's voice).
- Wake word (beta, OFF by default, NOT reliable): `WakeWord.kt` runs the Kroko streaming recognizer (sherpa-onnx AAR in
  android/app/libs, arm64 only; model ~70 MB downloaded from `/models/asr/*` in 8 MB ranges; Coqui licence =
  non-commercial) and matches "hello/hey + ear/air/here"; short utterances are double-checked at `/wake/verify`.
  On omi's voice it does not fire: see notes/prod-readiness-research.md before touching it. Needs a trained model.

## Run

```bash
cd server && bun install && bun server.ts          # local server on :8787 (PORT env overrides)
cd lab/text && bun run.ts                            # text evals (last known: 67/67)
cd android && ./gradlew assembleDebug                # APK → app/build/outputs/apk/debug/app-debug.apk
adb install -r android/app/build/outputs/apk/debug/app-debug.apk
cd android && ./gradlew assembleRelease              # signed APK (android/release.keystore + keystore.properties,
                                                     # both gitignored — BACK THE KEYSTORE UP; losing it breaks updates)
```

After an app release: copy `android/app/build/outputs/apk/release/app-release.apk` to `server/site/aear.apk`.

The site is live at https://aear.omisaur.app (Vercel project `aear`, static, deployed from `server/site`):

```bash
cd server/site && vercel deploy --prod --yes
```

`vercel link`/`env pull` writes a `.env.local` with a Vercel token into `server/site`; `.vercelignore` keeps it out of
the upload, but delete it if it appears. The same folder is also served by the Cloud Run server at `/`.

Deploy the server (gracelabsindia GCP; always pass project and account, never change the global gcloud config):

```bash
cd server && gcloud run deploy omi-ear --source . --region asia-south1 --project project-e2fb6f12-874b-46b0-b78 --account gracelabsindia@gmail.com --quiet
```

Point the phone at a server: `adb shell am start -n app.omisaur.ear/.MainActivity --es server <url> --es secret <secret>`.

## Secrets

- `.env` (repo root, chmod 600) holds `OPENAI_API_KEY`. Scripts read it via `import.meta.dir`; Cloud Run uses Secret Manager `omi-openai-key`.
- `.omi-device-secret` (chmod 600) = the device secret; set on the phone at runtime, never baked into the APK.
- Never print keys or secrets. Never read anything under `~/mandi/` — omi left Mandiplus; those keys are off-limits.

## Rules from omi

- Work level by level: L1 English text → L2 phone loop → L3 voice → L4 multilingual. Don't skip levels.
- The first command acts immediately; ask only on real ambiguity. Never auto-pay; banking/UPI apps are blocked from the agent.
- Don't send real messages or calls in tests without omi. Don't change the phone's default assistant role without asking.
- Accessibility toggles and app sign-ins on the phone belong to omi.
- Design: Apple-minimal, real product photos, no AI-slop defaults; agree on visual references before touching UI code.
- Brain model: OpenAI `gpt-6-luna` (Responses API, reasoning effort "none", strict tool schemas).
- Shell: `curl`, `node` and `rm` are blocked; use `bun` (e.g. `bun -e 'require("fs").unlinkSync(...)'`).
