// Headless E2E: spoken question (PCM16 16k) → Gemini Live via ephemeral token → reply audio saved as wav.
const pcmPath = process.argv[2], outPath = process.argv[3] ?? "reply.wav";
const pcm = new Uint8Array(await Bun.file(pcmPath).arrayBuffer());
const t0 = performance.now(); const ms = () => (performance.now() - t0).toFixed(0).padStart(5) + "ms";
const { token, model } = await (await fetch("http://localhost:8787/token", { method: "POST" })).json() as any;
console.log(ms(), "token");
const ws = new WebSocket(`wss://generativelanguage.googleapis.com/ws/google.ai.generativelanguage.v1alpha.GenerativeService.BidiGenerateContentConstrained?access_token=${token}`);
const out: Uint8Array[] = []; let tEnd = 0, firstAudio = 0, said = "", heard = "";
ws.onopen = () => { console.log(ms(), "ws open"); ws.send(JSON.stringify({ setup: { model: `models/${model}` } })); };
ws.onmessage = async (ev) => {
  const txt = typeof ev.data === "string" ? ev.data : await new Response(ev.data as any).text();
  const j = JSON.parse(txt);
  if (j.setupComplete) {
    console.log(ms(), "setupComplete — streaming question in real time");
    const chunk = 16000 * 2 * 0.04; // 40 ms
    for (let i = 0; i < pcm.length; i += chunk) {
      ws.send(JSON.stringify({ realtimeInput: { audio: { data: Buffer.from(pcm.subarray(i, i + chunk)).toString("base64"), mimeType: "audio/pcm;rate=16000" } } }));
      await Bun.sleep(40);
    }
    // trailing silence so server VAD can end the turn (what a real mic would send)
    const sil = Buffer.alloc(chunk).toString("base64");
    tEnd = performance.now(); console.log(ms(), "question finished (user stops talking)");
    for (let k = 0; k < 50 && !firstAudio; k++) { ws.send(JSON.stringify({ realtimeInput: { audio: { data: sil, mimeType: "audio/pcm;rate=16000" } } })); await Bun.sleep(40); }
  }
  const sc = j.serverContent;
  if (sc?.inputTranscription?.text) heard += sc.inputTranscription.text;
  if (sc?.outputTranscription?.text) said += sc.outputTranscription.text;
  for (const p of sc?.modelTurn?.parts ?? []) if (p.inlineData?.data) {
    if (!firstAudio) { firstAudio = performance.now(); console.log(ms(), `FIRST AUDIO — ${(firstAudio - tEnd).toFixed(0)} ms after user stopped`); }
    out.push(Buffer.from(p.inlineData.data, "base64"));
  }
  if (j.toolCall) console.log(ms(), "toolCall", JSON.stringify(j.toolCall).slice(0, 200));
  if (sc?.turnComplete) {
    console.log(ms(), "turnComplete"); console.log("heard:", heard.trim()); console.log("said :", said.trim());
    const data = Buffer.concat(out); const h = Buffer.alloc(44);
    h.write("RIFF", 0); h.writeUInt32LE(36 + data.length, 4); h.write("WAVEfmt ", 8); h.writeUInt32LE(16, 16); h.writeUInt16LE(1, 20); h.writeUInt16LE(1, 22);
    h.writeUInt32LE(24000, 24); h.writeUInt32LE(48000, 28); h.writeUInt16LE(2, 32); h.writeUInt16LE(16, 34); h.write("data", 36); h.writeUInt32LE(data.length, 40);
    await Bun.write(outPath, Buffer.concat([h, data])); console.log("saved", outPath, (data.length / 48000).toFixed(1) + "s");
    ws.close(); process.exit(0);
  }
  if (j.error || j.goAway) console.log(ms(), JSON.stringify(j).slice(0, 300));
};
ws.onclose = (e) => { console.log(ms(), "closed", e.code, e.reason); process.exit(0); };
setTimeout(() => { console.log("timeout"); process.exit(1); }, 30000);
