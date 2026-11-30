// Level-1/2 eval runner — drives the PRODUCTION brain (server/brain.ts turn(): persona, habits note, alias
// resolution, message gate, multi-hop loop) against a fake phone. Each case gets its own habits profile.
//   bun run.ts            ONLY=habits bun run.ts
import { CASES, type Case } from "./cases";
import { turn } from "../../server/brain";
import { setProfileForTest } from "../../server/habits";
import { PHONE_TOOLS } from "../../server/tools";

function fakePhone(name: string, args: any) {
  switch (name) {
    case "send_sms": return { ok: true, sent_to: args.to };
    case "whatsapp_message": return { ok: true, sending_to: args.to };
    case "call_contact": return { ok: true, calling: args.name };
    case "play_media": return { ok: true, playing: args.query, on: args.app ?? "Spotify" };
    case "set_timer": case "set_reminder": case "set_alarm": return { ok: true, status: "set", when: "soon" };
    case "find_contact": return { matches: [{ name: String(args.name), numbers: [{ number: "+91 98200 00000", label: "mobile" }] }] };
    case "do_in_app": return { ok: true, started: args.task };
    default: return { ok: true };
  }
}

async function runCase(c: Case) {
  setProfileForTest(c.profile ?? {});
  const session = `eval-${c.id}-${Math.random().toString(36).slice(2, 7)}`;
  const t = performance.now();
  const final: { name: string; args: any }[] = [];
  let r = await turn({ session, text: c.text, app_prefs: c.appPrefs ?? {}, seed_history: c.history });
  for (let hop = 0; hop < 5 && !r.done; hop++) {
    for (const k of r.trace ?? []) if (!PHONE_TOOLS.has(k.name)) final.push(k);
    for (const p of r.phone_calls ?? []) final.push({ name: p.name, args: p.args });
    r = await turn({ session, tool_results: (r.phone_calls ?? []).map((p) => ({ call_id: p.call_id, output: JSON.stringify(fakePhone(p.name, p.args)) })) });
  }
  for (const k of r.trace ?? []) if (!PHONE_TOOLS.has(k.name)) final.push(k);
  const text = r.reply ?? "";
  const byName: Record<string, any> = {};
  for (const k of final) byName[k.name] ??= k.args;
  let why = "";
  if (r.error) why = `ERR ${r.error.slice(0, 80)}`;
  else if (c.expect.length === 0) why = final.length ? `should not call ${final.map((k) => k.name)}` : "";
  else for (const e of c.expect) {
    const alts: string[] = Array.isArray(e) ? e : [e];
    if (!alts.some((a) => (a === "none" ? final.length === 0 : !!byName[a]))) { why = `missing ${alts.join("|")} (got ${final.map((k) => k.name).join(",") || "none"})`; break; }
  }
  if (!why && c.replyHas && !c.replyHas.some((w) => text.toLowerCase().includes(w))) why = `reply should mention ${c.replyHas.join("/")}: "${text.slice(0, 80)}"`;
  if (!why && c.check) { try { why = c.check(byName); } catch (e) { why = `check threw: ${e}`; } }
  return { ok: !why, why, ms: Math.round(performance.now() - t), final, text };
}

const only = process.env.ONLY;
const cases = CASES.filter((c) => !only || c.id.includes(only) || c.cat === only);
const res: any[] = [];
for (const c of cases) res.push({ c, ...(await runCase(c)) });   // sequential: the test profile is global
setProfileForTest(null);
const ok = res.filter((r) => r.ok).length, ms = res.map((r) => r.ms).sort((a, b) => a - b);
console.log(`\nproduction brain   ${ok}/${res.length} (${Math.round((100 * ok) / res.length)}%)  p50 ${ms[ms.length >> 1]}ms  p90 ${ms[Math.floor(ms.length * 0.9)]}ms`);
for (const r of res.filter((r) => !r.ok)) console.log(`   ✗ ${r.c.id.padEnd(18)} ${r.why}   ← "${r.c.text}"  ${r.final.map((k: any) => `${k.name}${JSON.stringify(k.args)}`).join(" ").slice(0, 150)}`);
await Bun.write(`${import.meta.dir}/results-${Date.now()}.json`, JSON.stringify(res.map((r) => ({ id: r.c.id, ok: r.ok, why: r.why, final: r.final, text: r.text })), null, 2));
process.exit(0);
