// Omi's tools. Declarations go into the locked Live token; server tools run here,
// phone tools are executed by the Android app (the Mac client gets a polite "phone only").

import { get, put } from "./storage";

const UA = { "user-agent": "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130 Safari/537.36" };
const DEFAULT_PLACE = process.env.OMI_HOME_CITY ?? "Mumbai";

const S = (description: string) => ({ type: "STRING", description });
const N = (description: string) => ({ type: "NUMBER", description });

export const DECLARATIONS = [
  // ---- server
  { name: "web_search", description: "Search the live web (Google) for anything current or factual you aren't sure about: scores, prices, people, places, events, opening hours. Returns a short answer plus sources.", parameters: { type: "OBJECT", properties: { query: S("What to look up, phrased as a search query.") }, required: ["query"] } },
  { name: "news", description: "Latest news headlines. Optional topic (e.g. 'cricket', 'AI', 'Mumbai', 'stock market').", parameters: { type: "OBJECT", properties: { topic: S("Topic to filter by; empty for top India headlines.") } } },
  { name: "weather", description: `Current weather and today's forecast. Defaults to ${DEFAULT_PLACE}.`, parameters: { type: "OBJECT", properties: { place: S("City or area name.") } } },
  { name: "remember", description: "Save a short note the user wants Omi to remember later.", parameters: { type: "OBJECT", properties: { note: S("The note.") }, required: ["note"] } },
  { name: "recall", description: "Look up things the user told Omi to remember (parking spot, birthdays, where they kept something, preferences). Use it to ANSWER QUESTIONS about saved facts (\"where did I park?\", \"when is X's birthday?\"). Not for actions like calling or messaging someone — for \"call him\" just resolve who from the conversation and call.", parameters: { type: "OBJECT", properties: { query: S("Words to look for.") } } },
  { name: "set_preference", description: "Save a LASTING preference the user states (\"always use WhatsApp\", \"Sahil means Sahil Talande\", \"use Spotify for music\", \"text Mom on SMS\"). Not for one-off choices — those are learned automatically.", parameters: { type: "OBJECT", properties: { kind: { type: "STRING", enum: ["contact", "channel", "music_app", "other"], description: "contact: key=short name, value=full contact name · channel: key=contact name or '*' for everyone, value=WhatsApp|SMS · music_app: value=spotify|youtube|youtube_music · other: free-form" }, key: S("What it's about (short name, contact, or '*')."), value: S("The preferred value.") }, required: ["kind", "key", "value"] } },
  { name: "forget_preference", description: "Forget a learned habit or saved preference when the user asks (\"stop assuming Sahil is Sahil Talande\").", parameters: { type: "OBJECT", properties: { kind: { type: "STRING", enum: ["contact", "channel", "music_app", "other"] }, key: S("Short name, contact, or '*'.") }, required: ["kind", "key"] } },
  // ---- phone (executed on the Android app)
  { name: "set_timer", description: "Start a countdown timer. Omi will speak in the user's ear when it ends.", parameters: { type: "OBJECT", properties: { seconds: N("Duration in seconds."), label: S("What it's for, e.g. 'pasta'.") }, required: ["seconds"] } },
  { name: "set_reminder", description: "Remind the user about something later; Omi says it in their ear at that time. For a clock time ('at 7:30 pm', 'tomorrow 9 am') fill at (+ date if not today/next occurrence) and leave in_minutes null. Only for relative delays ('in 20 minutes') fill in_minutes and leave at null.", parameters: { type: "OBJECT", properties: { text: S("What to remind them about."), in_minutes: N("Minutes from now — relative delays only."), at: S("Clock time HH:MM, 24-hour IST."), date: S("YYYY-MM-DD, only when the user named a day.") }, required: ["text"] } },
  { name: "set_alarm", description: "Wake-up style alarm: loud chimes, then Omi speaks. Use for 'wake me up' or 'alarm'. Time is local 24h HH:MM.", parameters: { type: "OBJECT", properties: { at: S("HH:MM 24-hour local time."), date: S("YYYY-MM-DD, optional."), label: S("Optional label.") }, required: ["at"] } },
  { name: "daily_brief", description: "Schedule (or cancel) a spoken daily brief at a time each day: weather + top headlines + today's reminders.", parameters: { type: "OBJECT", properties: { at: S("HH:MM 24-hour local time; 'off' to cancel.") }, required: ["at"] } },
  { name: "list_reminders", description: "List upcoming timers, reminders, alarms and the daily brief.", parameters: { type: "OBJECT", properties: {} } },
  { name: "cancel_reminder", description: "Cancel a timer/reminder/alarm by id, or all of them with id 'all'.", parameters: { type: "OBJECT", properties: { id: S("Id from list_reminders, or 'all'.") }, required: ["id"] } },
  { name: "device_status", description: "Phone battery, charging state, and which earbuds are connected (with their battery if known).", parameters: { type: "OBJECT", properties: {} } },
  // ---- phone actions
  { name: "find_contact", description: "Only when the user asks for someone's NUMBER or details. To call or message someone, do NOT use this — call_contact / send_sms / whatsapp_message resolve names themselves.", parameters: { type: "OBJECT", properties: { name: S("Name as the user said it.") }, required: ["name"] } },
  { name: "call_contact", description: "Phone call by name (it looks the contact up itself — no need for find_contact first). If it returns several matches, ask which one, then call again with that number. The call starts right after your short confirmation.", parameters: { type: "OBJECT", properties: { name: S("Contact name."), number: S("Exact number when already disambiguated.") }, required: ["name"] } },
  { name: "send_sms", description: "Send an SMS. If the user gave the recipient and the message, send immediately with confirmed=true — do not ask for permission. Use confirmed=false only when the message is unclear and you must check it first.", parameters: { type: "OBJECT", properties: { to: S("Contact name or number."), number: S("Exact number when disambiguated."), message: S("Message text."), confirmed: { type: "BOOLEAN", description: "true = send now (the normal case)." } }, required: ["to", "message", "confirmed"] } },
  { name: "whatsapp_message", description: "Send a WhatsApp message to a contact; the phone opens the chat and presses Send itself. If the user gave the recipient and the message, send immediately with confirmed=true — do not ask for permission. Use confirmed=false only when the message is unclear.", parameters: { type: "OBJECT", properties: { to: S("Contact name."), number: S("Exact number when disambiguated."), message: S("Message text."), confirmed: { type: "BOOLEAN", description: "true = send now (the normal case)." } }, required: ["to", "message", "confirmed"] } },
  { name: "media_control", description: "Control whatever music/podcast app is playing: play, pause, next, previous. Runs right after you finish speaking.", parameters: { type: "OBJECT", properties: { action: S("play | pause | next | previous") }, required: ["action"] } },
  { name: "set_volume", description: "Media volume: a level 0-100, or change up/down. Use for complaints like 'too loud' / 'can't hear'.", parameters: { type: "OBJECT", properties: { level: N("0-100"), change: S("up | down") } } },
  { name: "torch", description: "Turn the phone flashlight on or off.", parameters: { type: "OBJECT", properties: { on: { type: "BOOLEAN" } }, required: ["on"] } },
  { name: "calendar_events", description: "The user's calendar events for a day (default today).", parameters: { type: "OBJECT", properties: { date: S("YYYY-MM-DD; omit for today.") } } },
  { name: "add_calendar_event", description: "Add an event to the user's calendar. Confirm title and time in a few words after.", parameters: { type: "OBJECT", properties: { title: S("Event title."), date: S("YYYY-MM-DD"), time: S("HH:MM 24h"), duration_minutes: N("Default 30.") }, required: ["title", "date", "time"] } },
  { name: "read_notifications", description: "Recent phone notifications (messages, WhatsApp, calls, apps) for 'what did I miss' / 'any messages from X'. Optional app or person filter.", parameters: { type: "OBJECT", properties: { filter: S("App or person name to filter by; empty for everything."), hours: N("Look back this many hours, default 3.") } } },
  { name: "play_media", description: "Play a song, video, podcast or artist right now. Use this (not open_app) for any 'play X' request. app: youtube (default for videos/songs if the user says YouTube), youtube_music, spotify, or empty to pick the user's music app.", parameters: { type: "OBJECT", properties: { query: S("What to play, e.g. 'A Thousand Years Christina Perri'."), app: S("youtube | youtube_music | spotify | empty") }, required: ["query"] } },
  { name: "do_in_app", description: "Do a multi-step task inside any app by operating its screen for the user, in the background: shopping searches, adding to cart, booking rides, ordering food, changing phone settings (dark mode, wifi…), filling forms. Use whenever no other tool fits an in-app task. NEVER for sending money, payments, UPI, banking or wallets — refuse those in words instead. Results are announced later by voice; it pauses and asks before placing orders or sending.", parameters: { type: "OBJECT", properties: { app: S("App name, e.g. Swiggy, Amazon, WhatsApp, Settings."), task: S("The full goal in the user's words plus any details they gave.") }, required: ["app", "task"] } },
  { name: "continue_task", description: "Answer the phone agent's pending question (e.g. 'yes, place the order', 'no, cancel', 'pick the second one').", parameters: { type: "OBJECT", properties: { answer: S("The user's answer.") }, required: ["answer"] } },
  { name: "open_app", description: "Open an app on the phone by name (YouTube, Spotify, Camera, PhonePe…).", parameters: { type: "OBJECT", properties: { name: S("App name.") }, required: ["name"] } },
  { name: "navigate", description: "Start Google Maps navigation to a place.", parameters: { type: "OBJECT", properties: { destination: S("Place or address."), mode: S("driving | walking | two_wheeler | transit") }, required: ["destination"] } },
];

export const PHONE_TOOLS = new Set(["set_timer", "set_reminder", "set_alarm", "daily_brief", "list_reminders", "cancel_reminder", "device_status",
  "find_contact", "call_contact", "send_sms", "whatsapp_message", "media_control", "set_volume", "torch", "calendar_events", "add_calendar_event",
  "read_notifications", "open_app", "navigate", "play_media", "do_in_app", "continue_task"]);

// ---- earbud product art: a transparent PNG of the connected model, cached on disk
const ART_DIR = `${import.meta.dir}/device-art`;
const slug = (s: string) => s.toLowerCase().replace(/[^a-z0-9]+/g, "-").replace(/^-|-$/g, "");

function pngInfo(b: Uint8Array) {
  const isPng = b[0] === 0x89 && b[1] === 0x50 && b[2] === 0x4e && b[3] === 0x47;
  if (!isPng) return null;
  const dv = new DataView(b.buffer, b.byteOffset);
  return { w: dv.getUint32(16), h: dv.getUint32(20), alpha: b[25] === 6 || b[25] === 4 };
}

// Phones report the model name only ("Airdopes Prime Supreme"); the brand makes image search far better.
function brandPrefix(name: string): string {
  const n = name.toLowerCase();
  const pairs: [RegExp, string][] = [[/airdopes|rockerz|nirvana|immortal/, "boAt"], [/galaxy buds/, "Samsung"], [/enco/, "OPPO"],
    [/nord buds/, "OnePlus"], [/^buds|redmi buds/, ""], [/airpods/, "Apple"], [/pixel buds/, "Google"], [/^wf-|^wh-|linkbuds/, "Sony"]];
  for (const [re, b] of pairs) if (re.test(n) && b && !n.includes(b.toLowerCase())) return b + " ";
  return "";
}

type Candidate = { url: string; official: boolean };

async function candidates(name: string): Promise<Candidate[]> {
  const out: Candidate[] = [];
  // 1) the brand's own store: guaranteed right model (white background; the phone knocks it out)
  if (/airdopes|rockerz|nirvana|immortal|\bboat\b/i.test(name)) {
    const handle = "boat-" + slug(name.replace(/^boat\s+/i, ""));
    const sj: any = await fetch(`https://www.boat-lifestyle.com/products/${handle}.js`, { headers: UA, signal: AbortSignal.timeout(5000) }).then((r) => r.json()).catch(() => null);
    const first = sj?.images?.[0];
    if (first) out.push({ url: first.startsWith("//") ? "https:" + first : first, official: true });
  }
  // 2) Bing transparent images, ranked by how many words of the model name appear in the URL
  const html = await fetch(`https://www.bing.com/images/search?q=${encodeURIComponent(brandPrefix(name) + name + " earbuds")}&qft=+filterui:photo-transparent&form=IRFLTR&first=1`, { headers: { ...UA, "accept-language": "en-IN,en;q=0.9" }, signal: AbortSignal.timeout(6000) }).then((r) => r.text()).catch(() => "");
  const words = name.toLowerCase().split(/[^a-z0-9]+/).filter((w) => w.length > 2 && !["buds", "earbuds", "boat", "true", "wireless"].includes(w));
  const score = (u: string) => { const l = u.toLowerCase().replace(/[^a-z0-9]+/g, " "); return words.filter((w) => l.includes(w)).length; };
  const bing = [...html.matchAll(/murl&quot;:&quot;(.*?)&quot;/g)].map((m) => m[1].replace(/&amp;/g, "&"))
    .filter((u) => !/ytimg|msn\.com|youtube/i.test(u)).slice(0, 12)
    .map((url, i) => ({ url, s: score(url), i })).sort((a, b) => b.s - a.s || a.i - b.i);
  for (const c of bing) out.push({ url: c.url, official: false });
  return out;
}

const isJpeg = (b: Uint8Array) => b[0] === 0xff && b[1] === 0xd8;

/** Best product image for an earbud model: { bytes, alpha } or null. alpha=false → phone removes the white backdrop. */
export async function deviceArt(name: string): Promise<{ bytes: Uint8Array; alpha: boolean } | null> {
  for (const ext of ["png", "jpg"] as const) {
    const f = Bun.file(`${ART_DIR}/${slug(name)}.${ext}`);
    if (await f.exists()) return { bytes: new Uint8Array(await f.arrayBuffer()), alpha: ext === "png" && !!pngInfo(new Uint8Array(await f.arrayBuffer()))?.alpha };
  }
  const miss = Bun.file(`${ART_DIR}/${slug(name)}.miss-v3`);
  if (await miss.exists() && Date.now() - (await miss.stat()).mtimeMs < 86_400_000) return null;
  for (const c of await candidates(name)) {
    const b = await fetch(c.url, { headers: UA, signal: AbortSignal.timeout(6000) }).then((r) => r.arrayBuffer()).then((a) => new Uint8Array(a)).catch(() => null);
    if (!b || b.length > 4_000_000) continue;
    const info = pngInfo(b);
    const okTransparent = info?.alpha && info.w >= 300 && info.h >= 300;
    const okOfficial = c.official && (info || isJpeg(b));
    if (okTransparent || okOfficial) {
      await Bun.write(`${ART_DIR}/${slug(name)}.${info ? "png" : "jpg"}`, b);
      console.log(`device art for "${name}": ${c.url} (${info ? `${info.w}x${info.h} alpha=${info.alpha}` : "jpeg"})`);
      return { bytes: b, alpha: !!okTransparent };
    }
  }
  await Bun.write(miss, "");
  return null;
}

const todayIST = () => new Date().toLocaleString("en-IN", { timeZone: "Asia/Kolkata", dateStyle: "full", timeStyle: "short" });

async function webSearch(query: string) {
  // OpenAI's built-in web search on the cheap brain model (~$0.01/search). DuckDuckGo blocks many cloud IPs.
  try {
    const { respond } = await import("./openai");   // lazy: openai.ts builds its tool list from this file
    const j = await respond({ model: "gpt-6-luna", store: false, reasoning: { effort: "none" },
      tools: [{ type: "web_search", search_context_size: "low", user_location: { type: "approximate", country: "IN", timezone: "Asia/Kolkata" } }],
      tool_choice: "required",
      input: [{ role: "developer", content: `It is ${todayIST()} in India. Answer for a voice assistant: at most two short spoken sentences, concrete numbers/dates/names, no markdown, no URLs. If results conflict, say so briefly.` },
              { role: "user", content: query }] });
    const answer = (j.output ?? []).filter((o: any) => o.type === "message").flatMap((o: any) => o.content.map((c: any) => c.text ?? "")).join(" ").trim();
    const spoken = answer.replace(/\s*\(\[[^\]]*\]\([^)]*\)\)/g, "").replace(/\[([^\]]+)\]\([^)]+\)/g, "$1").trim();   // citations are for screens, not ears
    if (spoken) {
      const sources = (j.output ?? []).flatMap((o: any) => o.content ?? []).flatMap((c: any) => c.annotations ?? []).map((a: any) => a.title).filter(Boolean).slice(0, 3);
      return { answer: spoken, sources, via: "openai-web" };
    }
  } catch {}
  // free fallback: DuckDuckGo result snippets
  const html = await (await fetch("https://html.duckduckgo.com/html/?q=" + encodeURIComponent(query), { headers: UA, signal: AbortSignal.timeout(6000) })).text();
  const results = [...html.matchAll(/class="result__a"[^>]*>([\s\S]*?)<\/a>[\s\S]*?class="result__snippet"[^>]*>([\s\S]*?)<\/a>/g)]
    .slice(0, 5).map((m) => ({ title: strip(m[1]), snippet: strip(m[2]) }));
  return { results, via: "duckduckgo" };
}

const strip = (s: string) => s.replace(/<[^>]+>/g, "").replace(/&amp;/g, "&").replace(/&#x27;|&#39;/g, "'").replace(/&quot;/g, '"').trim();

async function news(topic?: string) {
  const url = topic?.trim()
    ? `https://news.google.com/rss/search?q=${encodeURIComponent(topic + " when:2d")}&hl=en-IN&gl=IN&ceid=IN:en`
    : "https://news.google.com/rss?hl=en-IN&gl=IN&ceid=IN:en";
  const rss = await (await fetch(url, { headers: UA, signal: AbortSignal.timeout(6000) })).text();
  const items = [...rss.matchAll(/<item>[\s\S]*?<title>([\s\S]*?)<\/title>[\s\S]*?<pubDate>([\s\S]*?)<\/pubDate>/g)].slice(0, 6).map((m) => {
    const [headline, source] = strip(m[1]).split(/ - (?=[^-]+$)/);
    return { headline, source, published: m[2] };
  });
  return { headlines: items, note: "Pick the 2-3 most interesting; say them conversationally, not as a list." };
}

const WMO: Record<number, string> = { 0: "clear sky", 1: "mostly clear", 2: "partly cloudy", 3: "overcast", 45: "fog", 48: "fog", 51: "light drizzle", 53: "drizzle", 55: "heavy drizzle", 61: "light rain", 63: "rain", 65: "heavy rain", 80: "rain showers", 81: "heavy showers", 82: "violent showers", 95: "thunderstorm", 96: "thunderstorm with hail", 99: "thunderstorm with hail" };

async function weather(place?: string) {
  const name = place?.trim() || DEFAULT_PLACE;
  const g: any = await (await fetch(`https://geocoding-api.open-meteo.com/v1/search?count=1&name=${encodeURIComponent(name)}`)).json();
  const loc = g.results?.[0];
  if (!loc) return { error: `Couldn't find a place called ${name}.` };
  const w: any = await (await fetch(`https://api.open-meteo.com/v1/forecast?latitude=${loc.latitude}&longitude=${loc.longitude}&current=temperature_2m,apparent_temperature,relative_humidity_2m,weather_code&daily=temperature_2m_max,temperature_2m_min,precipitation_probability_max&forecast_days=1&timezone=auto`)).json();
  return {
    place: `${loc.name}${loc.admin1 ? ", " + loc.admin1 : ""}`,
    now: `${Math.round(w.current.temperature_2m)}°C, feels like ${Math.round(w.current.apparent_temperature)}°C, ${WMO[w.current.weather_code] ?? "mixed"}, humidity ${w.current.relative_humidity_2m}%`,
    today: `high ${Math.round(w.daily.temperature_2m_max[0])}°C, low ${Math.round(w.daily.temperature_2m_min[0])}°C, rain chance ${w.daily.precipitation_probability_max[0]}%`,
  };
}

type Note = { at: string; note: string };
async function readNotes(): Promise<Note[]> {
  const raw = await get("memory.json");
  return raw ? JSON.parse(raw) : [];
}

export async function runTool(name: string, args: any): Promise<unknown> {
  switch (name) {
    case "web_search": return webSearch(String(args?.query ?? ""));
    case "news": return news(args?.topic);
    case "weather": return weather(args?.place);
    case "remember": {
      const notes = await readNotes();
      notes.push({ at: new Date().toISOString(), note: String(args?.note ?? "") });
      await put("memory.json", JSON.stringify(notes, null, 2));
      return { saved: true, total: notes.length };
    }
    case "set_preference": { const { setPreference } = await import("./habits"); return setPreference(String(args?.kind), String(args?.key ?? ""), String(args?.value ?? "")); }
    case "forget_preference": { const { forget } = await import("./habits"); return forget(String(args?.kind), String(args?.key ?? "")); }
    case "recall": {
      const words = String(args?.query ?? "").toLowerCase().split(/\s+/).filter((w) => w.length > 2);
      const notes = await readNotes();
      const hits = words.length ? notes.filter((n) => words.some((w) => n.note.toLowerCase().includes(w))) : notes;
      return { notes: hits.slice(-8) };
    }
    default:
      if (PHONE_TOOLS.has(name)) return { error: "That one only works from the phone app, not the Mac." };
      return { error: `unknown tool ${name}` };
  }
}
