// Habits: what Omi learns about how YOU do things — who "Sahil" means, which app you message them on,
// which music app you use. Learned from actions that actually succeeded + answers to clarifying
// questions + explicit statements. Injected into every turn as a short note. Stored in the bucket.
import { get, put } from "./storage";

type Ev = { n: number; last: number; explicit?: boolean };
type Profile = {
  aliases: Record<string, Record<string, Ev>>;      // "sahil" → { "Sahil Talande": ev }
  channel: Record<string, Record<string, Ev>>;      // contact name or "*" → { whatsapp: ev, sms: ev, call: ev }
  apps: Record<string, Record<string, Ev>>;         // "music" → { spotify: ev, youtube: ev }
  notes: Record<string, { value: string; at: number }>; // explicit free-form preferences
};

const HALF_LIFE_MS = 30 * 24 * 3600_000;   // habits fade over ~a month
let cache: Profile | null = null;
let testMode = false;
/** Evals: use an in-memory profile and never write it back. */
export function setProfileForTest(p: Partial<Profile> | null) {
  testMode = p !== null;
  cache = p ? { aliases: {}, channel: {}, apps: {}, notes: {}, ...p } as Profile : null;
}

async function load(): Promise<Profile> {
  if (cache) return cache;
  const raw = await get("profile.json").catch(() => null);
  cache = raw ? JSON.parse(raw) : { aliases: {}, channel: {}, apps: {}, notes: {} };
  return cache!;
}
const save = () => (cache && !testMode ? put("profile.json", JSON.stringify(cache, null, 1)) : Promise.resolve());

const score = (e: Ev) => (e.explicit ? 100 : e.n * Math.pow(0.5, (Date.now() - e.last) / HALF_LIFE_MS));
function bump(map: Record<string, Ev>, key: string, w = 1, explicit = false) {
  const e = (map[key] ??= { n: 0, last: 0 });
  e.n += w; e.last = Date.now();
  if (explicit) e.explicit = true;
}
/** The habit is applied only when it is clear: explicit, or score ≥ 2 and ≥ 70% of all evidence. */
function winner(map?: Record<string, Ev>): { key: string; share: number; n: number; explicit: boolean } | null {
  if (!map) return null;
  const rows = Object.entries(map).map(([k, e]) => ({ k, s: score(e), e })).sort((a, b) => b.s - a.s);
  if (!rows.length) return null;
  const total = rows.reduce((t, r) => t + r.s, 0);
  const top = rows[0], second = rows[1]?.s ?? 0;
  // evidence = real choices (n ≥ 2; an answer to Omi's question counts 2); decay only ranks + expires
  // (score < 0.5 ≈ unused for ~2 months). Comparing the decayed score to 2 made fresh habits never apply.
  if (top.e.explicit || (top.e.n >= 2 && top.s >= 0.5 && top.s / total >= 0.8 && top.s - second >= 0.5)) return { key: top.k, share: top.s / total, n: Math.round(top.e.n), explicit: !!top.e.explicit };
  return null;
}

const CHANNEL: Record<string, string> = { whatsapp_message: "WhatsApp", send_sms: "SMS", call_contact: "call" };

/**
 * Learn from a phone tool that succeeded. `userText` = what the user said this turn, used to find the
 * short name they used ("sahil") for the full contact we resolved ("Sahil Talande").
 * `afterQuestion` = this success came right after Omi asked a clarifying question → strong evidence.
 */
export async function learnFromAction(tool: string, args: any, result: any, userText: string, afterQuestion: boolean) {
  const p = await load();
  const w = afterQuestion ? 2 : 1;
  const ok = result && (result.ok || result.sent_to || result.sending_to || result.calling);
  if (!ok) return;
  if (tool in CHANNEL) {
    const who: string = result.sent_to ?? result.sending_to ?? result.calling ?? args.to ?? args.name;
    if (!who) return;
    bump((p.channel[who] ??= {}), CHANNEL[tool], w);
    if (tool !== "call_contact") bump((p.channel["*"] ??= {}), CHANNEL[tool], w);
    // aliases: every word of the contact's name that the user said without saying the full name
    const said = userText.toLowerCase();
    const parts = who.toLowerCase().split(/\s+/).filter((x) => x.length > 2);
    if (!said.includes(who.toLowerCase())) for (const part of parts) if (said.includes(part)) {
      const m = (p.aliases[part] ??= {});
      const before = winner(m)?.key;
      // a habit that merely got re-applied counts little (no snowballing on our own guesses)
      bump(m, who, before === who && !afterQuestion ? 0.3 : w);
    }
    // the user named a different contact than the current default for that first name → correction
    for (const part of parts) {
      const m = p.aliases[part]; const cur = winner(m)?.key;
      if (m && cur && cur !== who && said.includes(who.toLowerCase())) { m[cur].n = Math.max(0, m[cur].n - 1.5); bump(m, who, 1); }
    }
    bump((p.aliases[who.toLowerCase()] ??= {}), who, 1);
  }
  if (tool === "play_media") bump((p.apps.music ??= {}), String(result.on ?? args.app ?? "default").toLowerCase(), w);
  await save();
}

/** Explicit preference from the user ("always WhatsApp", "Sahil means Sahil Talande"). Wins over patterns. */
export async function setPreference(kind: string, key: string, value: string) {
  const p = await load();
  if (kind === "contact") { const m = (p.aliases[key.toLowerCase()] = {}); bump(m, value, 1, true); }
  else if (kind === "channel") { const m = (p.channel[key || "*"] = {}); bump(m, value.toLowerCase() === "sms" ? "SMS" : value.toLowerCase().includes("whats") ? "WhatsApp" : value, 1, true); }
  else if (kind === "music_app") { const m = (p.apps.music = {}); bump(m, value.toLowerCase(), 1, true); }
  else p.notes[key || value] = { value, at: Date.now() };
  await save();
  return { ok: true, saved: `${kind} ${key} → ${value}` };
}

export async function forget(kind: string, key: string) {
  const p = await load();
  if (kind === "contact") delete p.aliases[key.toLowerCase()];
  else if (kind === "channel") delete p.channel[key || "*"];
  else if (kind === "music_app") delete p.apps.music;
  else delete p.notes[key];
  await save();
  return { ok: true, forgot: `${kind} ${key}` };
}

/** Short note for the model: only clear habits, phrased as defaults that explicit words override. */
export async function habitsNote(appPrefs: Record<string, string> = {}): Promise<string> {
  const p = await load();
  const lines: string[] = [];
  for (const [alias, m] of Object.entries(p.aliases)) {
    const w = winner(m);
    if (w && w.key.toLowerCase() !== alias) lines.push(`- "${alias}" means ${w.key}${w.explicit ? " (user said so)" : ` (chosen ${w.n}×)`}`);
  }
  for (const [who, m] of Object.entries(p.channel)) {
    if (who === "*") continue;
    const w = winner(m);
    if (w && w.key !== "call") lines.push(`- messages to ${who} → ${w.key}${w.explicit ? " (user said so)" : ` (${Math.round(w.share * 100)}% of the time)`}`);
  }
  const g = winner(p.channel["*"]);
  if (appPrefs.messaging) lines.push(`- default messaging app → ${appPrefs.messaging} (set in Settings)`);
  else if (g) lines.push(`- default messaging app → ${g.key}${g.explicit ? " (user said so)" : ""}`);
  const music = winner(p.apps.music);
  if (appPrefs.music) lines.push(`- music app → ${appPrefs.music} (set in Settings)`);
  else if (music) lines.push(`- music app → ${music.key}${music.explicit ? " (user said so)" : ""}`);
  for (const [cat, app] of Object.entries(appPrefs)) if (cat !== "messaging" && cat !== "music") lines.push(`- ${cat} app → ${app} (set in Settings)`);
  for (const [k, n] of Object.entries(p.notes)) lines.push(`- ${k}: ${n.value}`);
  return lines.length
    ? `Learned habits (apply them silently; the user's explicit words this turn always win):\n${lines.join("\n")}`
    : "Learned habits: none yet — when a message's app or recipient is unclear, ask.";
}

/** Deterministic: "Sahil" → "Sahil Talande" when that habit is clear, unless the user's words name someone else. */
export async function resolveAlias(name: string, userText: string): Promise<string | null> {
  if (!name) return null;
  const p = await load();
  const key = name.trim().toLowerCase();
  if (key.includes(" ")) return null;                       // already a full name
  const w = winner(p.aliases[key]);
  if (!w) return null;
  const said = userText.toLowerCase();
  const other = Object.keys(p.channel).find((c) => c !== "*" && c.toLowerCase().startsWith(key + " ") && c !== w.key && said.includes(c.toLowerCase()));
  return other ? null : w.key;
}

/**
 * Message gate (deterministic): decide WhatsApp vs SMS before anything reaches the phone.
 * Precedence: said this turn → Settings default → used earlier this conversation → contact habit → global habit → ASK.
 */
export async function messageGate(tool: string, to: string, userText: string, appPrefs: Record<string, string>, sessionChannel?: string, recent = "")
  : Promise<{ action: "ok" } | { action: "reroute"; tool: string } | { action: "ask" }> {
  if (tool !== "send_sms" && tool !== "whatsapp_message") return { action: "ok" };
  const said = userText.toLowerCase(), before = recent.toLowerCase();
  const p = await load();
  // an app named in the text — but "WhatsApp or SMS?" (Omi's own question) names both, so it counts as neither
  const app = (t: string) => {
    const wa = /whats\s?app|\bwa\b/.test(t), sms = /\bsms\b|text message|\bmessages app\b/.test(t);
    return wa && !sms ? "WhatsApp" : sms && !wa ? "SMS" : undefined;
  };
  const pref = (appPrefs.messaging ?? "").toLowerCase();
  const settings = pref.includes("whats") ? "WhatsApp" : pref === "sms" ? "SMS" : undefined;
  let want: string | undefined = app(said);                     // 1. said this turn
  want ??= app(before);                                         // 2. this conversation ("SMS to Mom… send it?" → "yes")
  want ??= settings;                                            // 3. Settings → Preferred apps
  want ??= sessionChannel;                                      // 4. app used earlier in this conversation
  want ??= winner(p.channel[to])?.key;                          // 5. learned for this contact
  want ??= winner(p.channel["*"])?.key;                         // 6. learned overall
  if (want === "call") want = undefined;
  if (!want) return { action: "ask" };
  const target = want === "SMS" ? "send_sms" : "whatsapp_message";
  return target === tool ? { action: "ok" } : { action: "reroute", tool: target };
}
