# aear

Bringing intelligence to every earbud. aear turns the Bluetooth earbuds you already own into a voice assistant
that gets things done on your Android phone, in Hindi, English, or both.

Hold an earbud, say what you want, and aear does it: WhatsApp and SMS, calls, music, reminders, notifications.

## Run

```bash
docker compose up
```

Open http://localhost:3000 for the website and the Android app download.
No keys are needed to start. To turn on voice, copy `.env.example` to `.env` and add an OpenAI key.

## What's here

- `android/` the Android app (Kotlin): earbud trigger, voice loop, phone actions
- `server/` the server (Bun): understands the request, picks the action, serves the website
- `lab/` tests and speech-to-text experiments

Live: https://aear.omisaur.app
