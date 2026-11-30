const key = (await Bun.file(`${process.env.HOME}/mandi/mandiplus/.env`).text()).match(/^GEMINI_API_KEY=["']?([^"'\r\n]+)/m)![1];
for (const model of ["gemini-3.8-live", "gemini-3.1-flash-live-preview"]) {
  await new Promise<void>((resolve) => {
    const ws = new WebSocket(`wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1beta.GenerativeService.BidiGenerateContent?key=${key}`);
    const to = setTimeout(() => { console.log(model, "timeout"); ws.close(); resolve(); }, 12000);
    ws.onopen = () => ws.send(JSON.stringify({ setup: { model: `models/${model}`, generationConfig: { responseModalities: ["AUDIO"] } } }));
    ws.onmessage = async (ev) => {
      const t = typeof ev.data === "string" ? ev.data : await new Response(ev.data as any).text();
      const j = JSON.parse(t);
      console.log(model, "msg:", Object.keys(j).join(","), j.serverContent ? Object.keys(j.serverContent).join(",") : "");
      if (j.setupComplete) ws.send(JSON.stringify({ clientContent: { turns: [{ role: "user", parts: [{ text: "Say hi in two words." }] }], turnComplete: true } }));
      if (j.serverContent?.turnComplete) { clearTimeout(to); ws.close(); }
    };
    ws.onclose = (e) => { clearTimeout(to); console.log(model, "closed", e.code, String(e.reason).slice(0, 160)); resolve(); };
  });
}
process.exit(0);
