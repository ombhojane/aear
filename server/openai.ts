// OpenAI Responses API helpers shared by the server and the evals.
import { DECLARATIONS } from "./tools";

const envFile = Bun.file(`${import.meta.dir}/../.env`);
export const OPENAI_KEY = process.env.OPENAI_API_KEY ??
  ((await envFile.exists()) ? (await envFile.text()).match(/^OPENAI_API_KEY=["']?([^"'\r\n]+)/m)?.[1] : undefined);
if (!OPENAI_KEY) console.error("OPENAI_API_KEY missing");
export const BRAIN_MODEL = process.env.OMI_BRAIN_MODEL ?? "gpt-6-luna";

/** Gemini-style declaration → strict JSON Schema: every property required, optional ones nullable. */
function strictify(schema: any): any {
  if (Array.isArray(schema)) return schema.map(strictify);
  if (!schema || typeof schema !== "object") return schema;
  const out: any = {};
  for (const [k, v] of Object.entries(schema)) out[k] = k === "type" ? String(v).toLowerCase() : strictify(v);
  if (out.type === "object") {
    const props = out.properties ?? {};
    const req = new Set<string>(schema.required ?? []);
    for (const [name, p] of Object.entries<any>(props)) if (!req.has(name)) props[name] = { ...p, type: [p.type, "null"] };
    out.properties = props;
    out.required = Object.keys(props);
    out.additionalProperties = false;
  }
  return out;
}

export const TOOLS = DECLARATIONS.map((d: any) => ({ type: "function", name: d.name, description: d.description, parameters: strictify(d.parameters), strict: true }));

/** Strict mode sends nulls for unused optional fields; tool code treats missing and null the same. */
export function dropNulls(a: Record<string, unknown>) {
  return Object.fromEntries(Object.entries(a ?? {}).filter(([, v]) => v !== null && v !== ""));
}

export async function respond(body: Record<string, unknown>) {
  const r = await fetch("https://api.openai.com/v1/responses", {
    method: "POST",
    headers: { authorization: `Bearer ${OPENAI_KEY}`, "content-type": "application/json" },
    body: JSON.stringify(body),
    signal: AbortSignal.timeout(30_000),
  });
  return r.json() as Promise<any>;
}

export const STT_MODEL = process.env.OMI_STT_MODEL ?? "gpt-transcribe";
/** Second opinion. Nov 30 2026: gpt-transcribe returned "" for omi's real earbud/phone audio that this model got right
 *  ("Hey ear, hey ear, hey ear"), and cut sentences off after a pause ("अपने मान्य…"). Deprecated Feb 26 2027. */
export const STT_BACKUP = process.env.OMI_STT_BACKUP ?? "gpt-4o-mini-transcribe";

async function sttOnce(model: string, audio: Uint8Array, mime: string, prompt: string): Promise<{ text: string; error?: string }> {
  const ext = mime.includes("wav") ? "wav" : mime.includes("mp4") || mime.includes("m4a") || mime.includes("aac") ? "m4a" : mime.includes("ogg") ? "ogg" : "webm";
  const fd = new FormData();
  fd.append("file", new Blob([audio], { type: mime }), `speech.${ext}`);
  fd.append("model", model);
  fd.append("prompt", prompt);
  const r = await fetch("https://api.openai.com/v1/audio/transcriptions", { method: "POST", headers: { authorization: `Bearer ${OPENAI_KEY}` }, body: fd })
    .catch((e) => ({ ok: false, json: async () => ({ error: { message: String(e) } }) }) as any);
  const j: any = await r.json().catch(() => ({}));
  return r.ok ? { text: String(j.text ?? "").trim() } : { text: "", error: `${model}: ${j.error?.message ?? r.status}` };
}

/** One model, neutral prompt: used to double-check a possible wake word (no command context to bias it). */
export async function transcribeShort(audio: Uint8Array, mime: string): Promise<{ text: string; ms: number; error?: string }> {
  const t0 = performance.now();
  const r = await sttOnce(STT_BACKUP, audio, mime, "A short phrase spoken by an Indian English speaker. Write exactly what is said, in English letters. If there is no clear speech, return nothing.");
  return { ...r, ms: Math.round(performance.now() - t0) };
}

/** Speech → text. Indian voice commands, Hinglish common; `hints` = names/words likely in this utterance.
 *  Both models run in parallel (no extra wait); the primary wins unless it came back empty or cut off. */
export async function transcribe(audio: Uint8Array, mime: string, hints: string[] = []): Promise<{ text: string; ms: number; model?: string; error?: string }> {
  const t0 = performance.now();
  const names = hints.filter(Boolean).slice(0, 60).join(", ");
  const prompt = "An Indian user giving a short voice command to their phone assistant through earbuds. Mixed Hindi and English (Hinglish) is common: write Hindi words in Devanagari and English words in Latin script." + (names ? ` Names that may come up: ${names}.` : "");
  const [a, b] = await Promise.all([sttOnce(STT_MODEL, audio, mime, prompt), sttOnce(STT_BACKUP, audio, mime, prompt)]);
  const cut = (t: string) => /…$|\.\.\.$/.test(t);
  const words = (t: string) => t.split(/\s+/).filter(Boolean).length;
  const useB = b.text && (!a.text || (cut(a.text) && words(b.text) > words(a.text)));
  const pick = useB ? { ...b, model: STT_BACKUP } : { ...a, model: STT_MODEL };
  return { text: pick.text, ms: Math.round(performance.now() - t0), model: pick.model, error: pick.text ? undefined : a.error ?? b.error };
}
