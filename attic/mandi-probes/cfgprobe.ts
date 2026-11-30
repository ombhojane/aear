const key = (await Bun.file(`${process.env.HOME}/mandi/mandiplus/.env`).text()).match(/^GEMINI_API_KEY=["']?([^"'\r\n]+)/m)![1];
const base = { model: "models/gemini-3.8-live", generationConfig: { responseModalities: ["AUDIO"] } };
const variants: Record<string, any> = {
  plain: base,
  googleSearch: { ...base, tools: [{ googleSearch: {} }] },
  functions: { ...base, tools: [{ functionDeclarations: [{ name: "remember", description: "save note", parameters: { type: "OBJECT", properties: { note: { type: "STRING" } } } }] }] },
  transcriptions: { ...base, inputAudioTranscription: {}, outputAudioTranscription: {} },
  resumption_compression: { ...base, sessionResumption: {}, contextWindowCompression: { slidingWindow: {} } },
};
for (const [name, setup] of Object.entries(variants)) {
  const r = await new Promise<string>((resolve) => {
    const ws = new WebSocket(`wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1alpha.GenerativeService.BidiGenerateContent?key=${key}`);
    const to = setTimeout(() => { ws.close(); resolve("timeout"); }, 12000);
    ws.onopen = () => ws.send(JSON.stringify({ setup }));
    ws.onmessage = async (ev) => {
      const j = JSON.parse(typeof ev.data === "string" ? ev.data : await new Response(ev.data as any).text());
      if (j.setupComplete) ws.send(JSON.stringify({ clientContent: { turns: [{ role: "user", parts: [{ text: "Say hi." }] }], turnComplete: true } }));
      if (j.serverContent?.turnComplete) { clearTimeout(to); ws.close(); resolve("OK"); }
    };
    ws.onclose = (e) => { clearTimeout(to); resolve(`closed ${e.code} ${String(e.reason).slice(0, 60)}`); };
  });
  console.log(name.padEnd(24), r);
}
process.exit(0);
