// Experiment 1: cloud cascade designs on Vertex. Score = right tool + key args, plus latency.
import { DECLARATIONS } from "../../server/tools";
import { generate, textOf } from "../../server/vertex";
const cases: any[] = await Bun.file("cases.json").json();
const today = new Date().toLocaleString("en-IN", { timeZone: "Asia/Kolkata", dateStyle: "full", timeStyle: "short" });
const SYS = `You are Omi, a voice assistant in the user's earbuds (India, IST). It is ${today}. The user may speak English, Hindi or Hinglish. Call exactly one tool that fulfils the request.`;
const TOOLS = [{ functionDeclarations: DECLARATIONS }];
const think = (m: string) => ({ thinkingConfig: { thinkingLevel: m.includes("3.8") ? "low" : "minimal" } });

function score(c: any, fc: any) {
  if (!fc) return { ok: false, why: "no tool call" };
  const tools = Array.isArray(c.tool) ? c.tool : [c.tool];
  if (!tools.includes(fc.name)) return { ok: false, why: `tool=${fc.name}` };
  const a = fc.args ?? {};
  for (const [k, v] of Object.entries(c.check)) {
    const got = a[k];
    if (typeof v === "string" ? !String(got ?? "").toLowerCase().includes(v) : got !== v) return { ok: false, why: `${k}=${JSON.stringify(got)}` };
  }
  return { ok: true, why: "" };
}
const call = (j: any) => j?.candidates?.[0]?.content?.parts?.find((p: any) => p.functionCall)?.functionCall;
const audio = async (c: any) => ({ inlineData: { mimeType: "audio/wav", data: Buffer.from(await Bun.file(`audio/${c.id}.wav`).arrayBuffer()).toString("base64") } });

async function pipeA(model: string, c: any) {
  const t = performance.now();
  const j = await generate(model, { systemInstruction: { parts: [{ text: SYS }] }, contents: [{ role: "user", parts: [await audio(c)] }],
    tools: TOOLS, toolConfig: { functionCallingConfig: { mode: "ANY" } }, generationConfig: { temperature: 0, ...think(model) } }, { timeoutMs: 20000 });
  return { ms: performance.now() - t, fc: call(j), err: j.error?.message };
}
async function pipeB(asrModel: string, nluModel: string, c: any) {
  const t = performance.now();
  const tj = await generate(asrModel, { contents: [{ role: "user", parts: [{ text: "Transcribe this speech exactly. Hindi words in Devanagari, English words in Latin script. Output only the transcript." }, await audio(c)] }],
    generationConfig: { temperature: 0, maxOutputTokens: 120, ...think(asrModel) } }, { timeoutMs: 20000 });
  const text = textOf(tj); const asrMs = performance.now() - t;
  const j = await generate(nluModel, { systemInstruction: { parts: [{ text: SYS }] }, contents: [{ role: "user", parts: [{ text }] }],
    tools: TOOLS, toolConfig: { functionCallingConfig: { mode: "ANY" } }, generationConfig: { temperature: 0, ...think(nluModel) } }, { timeoutMs: 20000 });
  return { ms: performance.now() - t, asrMs, text, fc: call(j), err: j.error?.message ?? tj.error?.message };
}

const designs: [string, (c: any) => Promise<any>][] = [
  ["A audio→flash-lite", (c) => pipeA("gemini-3.5-flash-lite", c)],
  ["A audio→3.6-flash", (c) => pipeA("gemini-3.6-flash", c)],
  ["A audio→3.8-flash", (c) => pipeA("gemini-3.8-flash", c)],
  ["B lite-ASR→3.6-flash", (c) => pipeB("gemini-3.5-flash-lite", "gemini-3.6-flash", c)],
];
const out: any = {};
for (const [name, fn] of designs) {
  const rows: any[] = [];
  for (const c of cases) {
    const r = await fn(c).catch((e) => ({ ms: 0, err: String(e) }));
    const s = score(c, r.fc);
    rows.push({ id: c.id, lang: c.lang, ok: s.ok, why: s.why || r.err || "", ms: Math.round(r.ms), text: r.text, args: r.fc?.args });
  }
  out[name] = rows;
  const ok = rows.filter((r) => r.ok).length, ms = rows.map((r) => r.ms).sort((a, b) => a - b);
  const byLang = (l: string) => `${rows.filter((r) => r.lang.startsWith(l) && r.ok).length}/${rows.filter((r) => r.lang.startsWith(l)).length}`;
  console.log(`${name.padEnd(24)} ${ok}/${rows.length}  en ${byLang("en")}  hi/hx ${rows.filter((r) => r.lang !== "en" && r.ok).length}/${rows.filter((r) => r.lang !== "en").length}  p50 ${ms[ms.length >> 1]}ms  p90 ${ms[Math.floor(ms.length * 0.9)]}ms`);
  for (const r of rows.filter((r) => !r.ok)) console.log(`     ✗ ${r.id}: ${r.why} ${r.text ? `"${r.text}"` : ""}`);
}
await Bun.write("results-exp1.json", JSON.stringify(out, null, 2));
