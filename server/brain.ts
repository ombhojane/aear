// The text brain: one conversation loop on OpenAI (gpt-6-luna by default) with our tools.
// Server tools run here; phone tools are handed to the phone, which runs them and posts results back.
//   POST /turn {session, text}                 → {reply, done} | {phone_calls, done:false}
//   POST /turn {session, tool_results:[{call_id, output}]}   → continues the same loop
import { logRecord } from "./storage";
import { BRAIN_MODEL, TOOLS, dropNulls, respond } from "./openai";
import { PHONE_TOOLS, runTool } from "./tools";
import { habitsNote, learnFromAction, messageGate, resolveAlias } from "./habits";

const PERSONA = await Bun.file(`${import.meta.dir}/persona.txt`).text();
const IDLE_MS = 30 * 60_000;       // conversation memory window, same as the old replay
const MAX_ITEMS = 60;

type Session = {
  items: any[]; last: number;
  userText: string;                                   // what the user said this turn (for alias learning)
  askedQuestion: boolean;                             // Omi's last reply was a clarifying question
  calls: Record<string, { name: string; args: any }>; // phone calls awaiting results
  appPrefs: Record<string, string>;                   // Settings → Preferred apps, from the phone
  channel?: string;                                   // messaging app used earlier this conversation
  retried?: boolean;                                  // already retried once from a clean context
};
const sessions = new Map<string, Session>();

const nowNote = () => `Now: ${new Date().toLocaleString("en-IN", { timeZone: "Asia/Kolkata", dateStyle: "full", timeStyle: "short" })} IST.`;

/** Stable prefix (persona) first so the prompt cache hits; time goes in a tiny note right before the user. */
export function buildInput(history: any[], text: string, habits = "Learned habits: none yet — when a message's app or recipient is unclear, ask.") {
  return [{ role: "developer", content: PERSONA }, ...history, { role: "developer", content: habits }, { role: "developer", content: nowNote() }, { role: "user", content: text }];
}

// Replayed items must not carry server ids when store=false.
const clean = (o: any) => {
  if (o.type === "function_call") return { type: "function_call", call_id: o.call_id, name: o.name, arguments: o.arguments };
  if (o.type === "message") return { role: o.role, content: o.content.map((c: any) => ({ type: c.type === "output_text" ? "output_text" : c.type, text: c.text })) };
  return null;
};

function trim(s: Session) {
  if (s.items.length <= MAX_ITEMS) return;
  // cut at a user message boundary so call/output pairs are never split
  let cut = s.items.length - MAX_ITEMS;
  while (cut < s.items.length && !(s.items[cut].role === "user")) cut++;
  s.items = [s.items[0], ...s.items.slice(cut)];
}

export type TurnIn = { session: string; text?: string; app_prefs?: Record<string, string>; tool_results?: { call_id: string; output: string }[];
  seed_history?: { role: "user" | "assistant"; content: string }[] };   // evals only
export type TurnOut = { reply?: string; phone_calls?: { call_id: string; name: string; args: any }[]; done: boolean; ms?: number; error?: string;
  trace?: { name: string; args: any }[] };                              // every tool the model called this request

export async function turn(req: TurnIn): Promise<TurnOut> {
  const t0 = performance.now();
  let s = sessions.get(req.session);
  if (!s || Date.now() - s.last > IDLE_MS) { s = { items: [{ role: "developer", content: PERSONA }], last: Date.now(), userText: "", askedQuestion: false, calls: {}, appPrefs: {} }; sessions.set(req.session, s); }
  s.last = Date.now();
  if (req.app_prefs) s.appPrefs = req.app_prefs;
  if (req.seed_history) for (const h of req.seed_history) s.items.push(h.role === "assistant"
    ? { role: "assistant", content: [{ type: "output_text", text: h.content }] } : { role: "user", content: h.content });
  const trace: { name: string; args: any }[] = [];
  // A phone turn that never came back (app killed, network dropped) leaves function calls without outputs, and then
  // EVERY later request in this conversation is rejected by the model API. Close them out before anything new.
  if (req.text) for (const id of Object.keys(s.calls)) {
    s.items.push({ type: "function_call_output", call_id: id, output: JSON.stringify({ error: "interrupted: the phone never reported back" }) });
    delete s.calls[id];
    log({ kind: "orphan_call_closed", session: req.session, call_id: id });
  }
  if (req.text) {
    s.userText = req.text;
    s.items.push({ role: "developer", content: await habitsNote(req.app_prefs ?? {}) }, { role: "developer", content: nowNote() }, { role: "user", content: req.text });
    log({ kind: "user", session: req.session, text: req.text });
  }
  for (const r of req.tool_results ?? []) {
    s.items.push({ type: "function_call_output", call_id: r.call_id, output: r.output });
    const call = s.calls[r.call_id]; delete s.calls[r.call_id];
    if (call) { let res: any = {}; try { res = JSON.parse(r.output); } catch {}
      learnFromAction(call.name, call.args, res, s.userText, s.askedQuestion).catch(() => {}); }
  }

  for (let hop = 0; hop < 6; hop++) {
    const j = await respond({ model: BRAIN_MODEL, input: s.items, tools: TOOLS, tool_choice: "auto", parallel_tool_calls: true,
      reasoning: { effort: "none" }, store: false });
    if (j.error) {
      console.error(`brain error ${req.session}: ${j.error.message}`);
      log({ kind: "error", session: req.session, error: j.error.message });
      // A broken history must not poison the whole conversation: retry once from a clean context with the user's words.
      if (hop === 0 && req.text && !s.retried) {
        s.retried = true;
        s.items = [{ role: "developer", content: PERSONA }, { role: "developer", content: await habitsNote(req.app_prefs ?? {}) },
          { role: "developer", content: nowNote() }, { role: "user", content: req.text }];
        s.calls = {};
        hop = -1; continue;
      }
      return { reply: "Sorry, my brain hiccuped. Try again?", done: true, error: j.error.message };
    }
    s.retried = false;
    const out = (j.output ?? []).map(clean).filter(Boolean);
    s.items.push(...out);
    const calls = (j.output ?? []).filter((o: any) => o.type === "function_call");
    const text = (j.output ?? []).filter((o: any) => o.type === "message").flatMap((o: any) => o.content.map((c: any) => c.text ?? "")).join(" ").trim();
    log({ kind: "model", session: req.session, hop, calls: calls.map((c: any) => ({ name: c.name, args: c.arguments })), text,
      usage: { in: j.usage?.input_tokens, cached: j.usage?.input_tokens_details?.cached_tokens, out: j.usage?.output_tokens } });
    for (const c of calls) trace.push({ name: c.name, args: JSON.parse(c.arguments || "{}") });
    if (!calls.length) { s.askedQuestion = text.trim().endsWith("?"); trim(s); return { reply: text, done: true, ms: Math.round(performance.now() - t0), trace }; }

    const phone: TurnOut["phone_calls"] = [];
    await Promise.all(calls.map(async (c: any) => {
      const args = dropNulls(JSON.parse(c.arguments || "{}"));
      if (PHONE_TOOLS.has(c.name)) {
        // learned "Sahil" → "Sahil Talande", applied in code (models drift from prompt preferences)
        for (const k of ["to", "name"]) if (typeof args[k] === "string" && !args.number) {
          const full = await resolveAlias(args[k], s!.userText);
          if (full && full !== args[k]) { log({ kind: "alias", from: args[k], to: full }); args[k] = full; }
        }
        // which messaging app: decided in code, not left to the model's guess
        const recent = s!.items.slice(-8).filter((i: any) => i.role === "user" || i.role === "assistant")
          .map((i: any) => typeof i.content === "string" ? i.content : (i.content ?? []).map((x: any) => x.text ?? "").join(" ")).join(" ");
        const gate = await messageGate(c.name, String(args.to ?? ""), s!.userText, s!.appPrefs, s!.channel, recent);
        if (gate.action === "ask") {
          log({ kind: "gate", decision: "ask", tool: c.name });
          s!.items.push({ type: "function_call_output", call_id: c.call_id, output: JSON.stringify({ not_sent: true, needs_choice: "app",
            say: "The user hasn't said WhatsApp or SMS and has no default yet. Ask in a few words: WhatsApp or SMS? Then send right away." }) });
          return;
        }
        const name = gate.action === "reroute" ? gate.tool : c.name;
        if (name !== c.name) log({ kind: "gate", decision: "reroute", from: c.name, to: name });
        if (name === "whatsapp_message" || name === "send_sms") s!.channel = name === "send_sms" ? "SMS" : "WhatsApp";
        phone.push({ call_id: c.call_id, name, args }); s!.calls[c.call_id] = { name, args }; return;
      }
      const result = await runTool(c.name, args).catch((e) => ({ error: String(e?.message ?? e) }));
      s!.items.push({ type: "function_call_output", call_id: c.call_id, output: JSON.stringify(result) });
    }));
    if (phone.length) return { phone_calls: phone, reply: text || undefined, done: false, ms: Math.round(performance.now() - t0), trace };
  }
  return { reply: "That took too many steps — let's try again.", done: true };
}

function log(rec: Record<string, unknown>) {
  logRecord("turns", rec).catch(() => {});
}
