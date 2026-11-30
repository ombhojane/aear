const P = "project-e2fb6f12-874b-46b0-b78";
const tok = (await Bun.$`gcloud auth print-access-token --account=gracelabsindia@gmail.com`.text()).trim();
for (const [loc, m] of [["asia-south1", "gemini-3.8-live"]]) {
  const t0 = performance.now(); const ms = () => (performance.now() - t0).toFixed(0);
  const log: string[] = [];
  await new Promise<void>((resolve) => {
    const ws = new WebSocket(`wss://${loc}-aiplatform.googleapis.com/ws/google.cloud.aiplatform.v1beta1.LlmBidiService/BidiGenerateContent`, { headers: { authorization: `Bearer ${tok}` } } as any);
    const to = setTimeout(() => { log.push("timeout"); ws.close(); resolve(); }, 15000);
    ws.onopen = () => { log.push(`open@${ms()}`); ws.send(JSON.stringify({ setup: { model: `projects/${P}/locations/${loc}/publishers/google/models/${m}`, generationConfig: { responseModalities: ["AUDIO"] }, outputAudioTranscription: {} } })); };
    ws.onmessage = async (ev) => {
      const txt = typeof ev.data === "string" ? ev.data : await new Response(ev.data as any).text();
      const j = JSON.parse(txt);
      const k = Object.keys(j).join(",") + (j.serverContent ? ":" + Object.keys(j.serverContent).join("+") : "");
      if (log.at(-1) !== k) log.push(`${k}@${ms()}`);
      if (j.setupComplete) ws.send(JSON.stringify({ realtimeInput: { text: "Say hi in three words." } }));
      if (j.serverContent?.turnComplete) { clearTimeout(to); ws.close(); }
      if (j.error) log.push(JSON.stringify(j.error).slice(0, 120));
    };
    ws.onclose = (e) => { clearTimeout(to); log.push(`close ${e.code} ${String(e.reason).slice(0, 100)}`); resolve(); };
  });
  console.log(`${loc}/${m}:`, log.join(" → "));
}
process.exit(0);
