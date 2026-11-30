// Experiment 2b: transcript (from a real STT model) → cheap OpenAI text model with our tools. Score tool+args.
import { DECLARATIONS } from "../../server/tools";
const key = (await Bun.file(`${import.meta.dir}/../../.env`).text()).match(/^OPENAI_API_KEY=["']?([^"'\r\n]+)/m)![1];
const cases: any[] = await Bun.file("cases.json").json();
const stt: any = await Bun.file("results-oai-stt.json").json();
const sttModel = process.env.STT ?? "gpt-transcribe";
const transcript = (id: string) => stt[sttModel].find((r: any) => r.id === id).text;
// Gemini-style schema → JSON Schema
const js = (s: any): any => Array.isArray(s) ? s.map(js) : s && typeof s === "object" ? Object.fromEntries(Object.entries(s).map(([k, v]) => [k, k === "type" ? String(v).toLowerCase() : js(v)])) : s;
const TOOLS = DECLARATIONS.map((d: any) => ({ type: "function", function: { name: d.name, description: d.description, parameters: js(d.parameters) } }));
const today = new Date().toLocaleString("en-IN", { timeZone: "Asia/Kolkata", dateStyle: "full", timeStyle: "short" });
const SYS = `You are Omi, a voice assistant in the user's earbuds (India, IST). It is ${today}. The user may speak English, Hindi or Hinglish; the text is a speech transcript and may contain recognition slips (e.g. a name split into words). Call exactly one tool that fulfils the request. Keep names in the user's script or romanize them sensibly.`;
function score(c: any, fc: any) {
  if (!fc) return "no tool call";
  const tools = Array.isArray(c.tool) ? c.tool : [c.tool];
  if (!tools.includes(fc.name)) return `tool=${fc.name}`;
  let a: any = {}; try { a = JSON.parse(fc.arguments); } catch {}
  for (const [k, v] of Object.entries(c.check)) {
    const got = String(a[k] ?? "").toLowerCase();
    const ok = Array.isArray(v) ? v.some((x) => got.includes(x.toLowerCase())) : typeof v === "string" ? got.includes(v) : a[k] === v;
    if (!ok) return `${k}=${JSON.stringify(a[k])}`;
  }
  return "";
}
const models = process.argv.slice(2);
for (const m of models) {
  const rows: any[] = [];
  for (const c of cases) {
    const body: any = { model: m, messages: [{ role: "system", content: SYS }, { role: "user", content: transcript(c.id) }], tools: TOOLS, tool_choice: "required" };
    if (/^gpt-5|^gpt-6|^o3/.test(m)) body.reasoning_effort = process.env.EFFORT ?? "minimal";
    const t = performance.now();
    let r = await fetch("https://api.openai.com/v1/chat/completions", { method: "POST", headers: { authorization: `Bearer ${key}`, "content-type": "application/json" }, body: JSON.stringify(body) });
    let j: any = await r.json();
    if (j.error && /reasoning_effort/.test(j.error.message)) { body.reasoning_effort = "low"; r = await fetch("https://api.openai.com/v1/chat/completions", { method: "POST", headers: { authorization: `Bearer ${key}`, "content-type": "application/json" }, body: JSON.stringify(body) }); j = await r.json(); }
    const fc = j.choices?.[0]?.message?.tool_calls?.[0]?.function;
    const why = j.error ? `ERR ${j.error.message.slice(0, 70)}` : score(c, fc);
    rows.push({ id: c.id, lang: c.lang, ok: !why, why, ms: Math.round(performance.now() - t), args: fc?.arguments, usage: j.usage });
  }
  const ok = rows.filter((r) => r.ok).length, ms = rows.map((r) => r.ms).sort((a, b) => a - b);
  const tin = rows.reduce((s, r) => s + (r.usage?.prompt_tokens ?? 0), 0) / rows.length, tout = rows.reduce((s, r) => s + (r.usage?.completion_tokens ?? 0), 0) / rows.length;
  console.log(`${m.padEnd(16)} ${ok}/16  en ${rows.filter((r) => r.lang === "en" && r.ok).length}/8  hi/hx ${rows.filter((r) => r.lang !== "en" && r.ok).length}/8  p50 ${ms[8]}ms  avg tok ${tin.toFixed(0)} in / ${tout.toFixed(0)} out`);
  for (const r of rows.filter((r) => !r.ok)) console.log(`     ✗ ${r.id}: ${r.why}  ${r.args ?? ""}`);
}
