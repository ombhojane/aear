// Probe Vertex AI with gracelabsindia's gcloud token: text models + Live models.
const P = "project-e2fb6f12-874b-46b0-b78";
const tok = (await Bun.$`gcloud auth print-access-token --account=gracelabsindia@gmail.com`.text()).trim();
const H = { authorization: `Bearer ${tok}`, "content-type": "application/json" };
const body = JSON.stringify({ contents: [{ role: "user", parts: [{ text: "Say hi in 3 words" }] }], generationConfig: { maxOutputTokens: 20, thinkingConfig: { thinkingLevel: "minimal" } } });
for (const m of ["gemini-3.5-flash-lite", "gemini-3.6-flash", "gemini-3.8-flash"]) {
  const t = performance.now();
  const r = await fetch(`https://aiplatform.googleapis.com/v1/projects/${P}/locations/global/publishers/google/models/${m}:generateContent`, { method: "POST", headers: H, body });
  const j: any = await r.json();
  console.log(m.padEnd(22), r.status, `${(performance.now() - t).toFixed(0)}ms`, (j.error?.message ?? j.candidates?.[0]?.content?.parts?.[0]?.text ?? "").slice(0, 70).replace(/\n/g, " "));
}
for (const [loc, m] of [["us-central1", "gemini-3.8-live"], ["global", "gemini-3.8-live"], ["us-central1", "gemini-live-2.5-flash-native-audio"], ["us-central1", "gemini-3.1-flash-live-preview"]]) {
  const host = loc === "global" ? "aiplatform.googleapis.com" : `${loc}-aiplatform.googleapis.com`;
  const res = await new Promise<string>((resolve) => {
    const ws = new WebSocket(`wss://${host}/ws/google.cloud.aiplatform.v1beta1.LlmBidiService/BidiGenerateContent`, { headers: { authorization: `Bearer ${tok}` } } as any);
    const to = setTimeout(() => { ws.close(); resolve("timeout"); }, 12000);
    ws.onopen = () => ws.send(JSON.stringify({ setup: { model: `projects/${P}/locations/${loc}/publishers/google/models/${m}`, generationConfig: { responseModalities: ["AUDIO"] } } }));
    ws.onmessage = async (ev) => {
      const j = JSON.parse(typeof ev.data === "string" ? ev.data : await new Response(ev.data as any).text());
      if (j.setupComplete) ws.send(JSON.stringify({ clientContent: { turns: [{ role: "user", parts: [{ text: "Say hi." }] }], turnComplete: true } }));
      if (j.serverContent?.modelTurn) { clearTimeout(to); ws.close(); resolve("OK audio"); }
    };
    ws.onclose = (e) => { clearTimeout(to); resolve(`closed ${e.code} ${String(e.reason).slice(0, 90)}`); };
  });
  console.log(`live ${loc}/${m}`.padEnd(52), res);
}
process.exit(0);
