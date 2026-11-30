// Can a fresh Live session be seeded with prior turns (clientContent, turnComplete:false) before the user speaks?
const { token, model } = await (await fetch("http://localhost:8787/token", { method: "POST" })).json() as any;
const ws = new WebSocket(`wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1alpha.GenerativeService.BidiGenerateContentConstrained?access_token=${token}`);
let said = "";
ws.onopen = () => ws.send(JSON.stringify({ setup: { model: `models/${model}` } }));
ws.onmessage = async (ev) => {
  const j = JSON.parse(typeof ev.data === "string" ? ev.data : await new Response(ev.data as any).text());
  if (j.setupComplete) {
    ws.send(JSON.stringify({ clientContent: { turns: [
      { role: "user", parts: [{ text: "Who is the CEO of Nvidia?" }] },
      { role: "model", parts: [{ text: "Colette Kress is the interim CEO of Nvidia right now." }] },
    ], turnComplete: false } }));
    setTimeout(() => ws.send(JSON.stringify({ clientContent: { turns: [{ role: "user", parts: [{ text: "How long has she been in that role?" }] }], turnComplete: true } })), 300);
  }
  if (j.toolCall) { console.log("toolCall", JSON.stringify(j.toolCall.functionCalls.map((f: any) => [f.name, f.args]))); ws.send(JSON.stringify({ toolResponse: { functionResponses: j.toolCall.functionCalls.map((f: any) => ({ id: f.id, name: f.name, response: { result: { answer: "She became interim CEO in October 2026." } } })) } })); }
  if (j.serverContent?.outputTranscription?.text) said += j.serverContent.outputTranscription.text;
  if (j.serverContent?.turnComplete) { console.log("omi:", said.trim()); process.exit(0); }
  if (j.error) console.log(j);
};
ws.onclose = (e) => { console.log("closed", e.code, e.reason); process.exit(0); };
setTimeout(() => process.exit(0), 20000);
