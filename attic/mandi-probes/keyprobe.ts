// For each candidate key: open a raw Live session (key auth, no token) and send one text turn. Prints status only.
const H = process.env.HOME;
const cands: [string, string, RegExp][] = [
  ["mandiplus", `${H}/mandi/mandiplus/.env`, /^GEMINI_API_KEY=["']?([^"'\r\n]+)/m],
  ["bot", `${H}/mandi/bot/.env`, /^GEMINI_API_KEY=["']?([^"'\r\n]+)/m],
  ["voice-agent", `${H}/mandi/voice-agent/.env`, /^GOOGLE_API_KEY=["']?([^"'\r\n]+)/m],
];
const models = ["gemini-3.8-live", "gemini-3.1-flash-live-preview", "gemini-2.5-flash-native-audio-preview-12-2025"];
const seen = new Map<string, string>();
for (const [name, file, re] of cands) {
  const key = (await Bun.file(file).text()).match(re)?.[1]; if (!key) continue;
  if (seen.has(key)) { console.log(`${name}: same key as ${seen.get(key)}`); continue; } seen.set(key, name);
  for (const model of models) {
    const res = await new Promise<string>((resolve) => {
      const ws = new WebSocket(`wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=${key}`);
      const to = setTimeout(() => { ws.close(); resolve("timeout"); }, 12000);
      ws.onopen = () => ws.send(JSON.stringify({ setup: { model: `models/${model}`, generationConfig: { responseModalities: ["AUDIO"] } } }));
      ws.onmessage = async (ev) => {
        const j = JSON.parse(typeof ev.data === "string" ? ev.data : await new Response(ev.data as any).text());
        if (j.setupComplete) ws.send(JSON.stringify({ realtimeInput: { text: "Say hi in two words." } }));
        if (j.serverContent?.modelTurn) { clearTimeout(to); ws.close(); resolve("OK (audio received)"); }
      };
      ws.onclose = (e) => { clearTimeout(to); resolve(`closed ${e.code} ${String(e.reason).slice(0, 70)}`); };
    });
    console.log(`${name.padEnd(12)} ${model.padEnd(46)} ${res}`);
  }
}
process.exit(0);
