const msgs = process.argv.slice(2);
const { token, model } = await (await fetch("http://localhost:8787/token", { method: "POST" })).json() as any;
const ws = new WebSocket(`wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1alpha.GenerativeService.BidiGenerateContentConstrained?access_token=${token}`);
let said = "", i = 0; const t0 = performance.now();
const next = () => { const m = msgs[i++]; if (!m) { console.log("DONE"); process.exit(0); } console.log(">>", m); ws.send(JSON.stringify({ clientContent: { turns: [{ role: "user", parts: [{ text: m }] }], turnComplete: true } })); };
ws.onopen = () => ws.send(JSON.stringify({ setup: { model: `models/${model}` } }));
ws.onmessage = async (ev) => {
  const j = JSON.parse(typeof ev.data === "string" ? ev.data : await new Response(ev.data as any).text());
  if (j.setupComplete) next();
  if (j.toolCall) ws.send(JSON.stringify({ toolResponse: { functionResponses: j.toolCall.functionCalls.map((f: any) => ({ id: f.id, name: f.name, response: { result: { ok: true } } })) } }));
  if (j.serverContent?.outputTranscription?.text) said += j.serverContent.outputTranscription.text;
  if (j.serverContent?.turnComplete) { console.log(`   omi (${((performance.now()-t0)/1000).toFixed(1)}s):`, said.trim() || "(SILENT)"); said = ""; setTimeout(next, 300); }
};
setTimeout(() => { console.log("TIMEOUT"); process.exit(0); }, 40000);
