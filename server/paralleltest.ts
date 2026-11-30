// Same question, tool results sent (a) one message per call, (b) batched in one message.
const mode = process.argv[2];
const { token, model } = await (await fetch("http://localhost:8787/token", { method: "POST" })).json() as any;
const ws = new WebSocket(`wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1alpha.GenerativeService.BidiGenerateContentConstrained?access_token=${token}`);
const t0 = performance.now(); const ms = () => (performance.now() - t0).toFixed(0);
let said = "", calls = 0;
ws.onopen = () => ws.send(JSON.stringify({ setup: { model: `models/${model}` } }));
ws.onmessage = async (ev) => {
  const j = JSON.parse(typeof ev.data === "string" ? ev.data : await new Response(ev.data as any).text());
  if (j.setupComplete) ws.send(JSON.stringify({ clientContent: { turns: [{ role: "user", parts: [{ text: "Omi, how is the weather right now, and give me one cricket headline" }] }], turnComplete: true } }));
  if (j.toolCall) {
    const fcs = j.toolCall.functionCalls; calls += fcs.length;
    console.log(ms(), "toolCall", fcs.map((f: any) => f.name).join(","));
    const results = await Promise.all(fcs.map(async (f: any) => ({ id: f.id, name: f.name, response: { result: await (await fetch(`http://localhost:8787/tools/${f.name}`, { method: "POST", body: JSON.stringify(f.args ?? {}) })).json() } })));
    if (mode === "batched") ws.send(JSON.stringify({ toolResponse: { functionResponses: results } }));
    else for (const r of results) ws.send(JSON.stringify({ toolResponse: { functionResponses: [r] } }));
  }
  if (j.serverContent?.outputTranscription?.text) said += j.serverContent.outputTranscription.text;
  if (j.serverContent?.turnComplete && said) { console.log(ms(), mode, "calls:", calls, "said:", said.trim()); process.exit(0); }
};
setTimeout(() => { console.log(mode, "TIMEOUT calls:", calls, "said:", said || "(nothing)"); process.exit(0); }, 25000);
