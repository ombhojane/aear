// Experiment 2a: OpenAI speech-to-text models on the 16-case Indian test set. Transcript + latency.
const key = (await Bun.file(`${import.meta.dir}/../../.env`).text()).match(/^OPENAI_API_KEY=["']?([^"'\r\n]+)/m)![1];
const cases: any[] = await Bun.file("cases.json").json();
const models = process.argv.slice(2).length ? process.argv.slice(2) : ["whisper-1", "gpt-4o-mini-transcribe", "gpt-4o-transcribe", "gpt-transcribe"];
const out: any = {};
for (const m of models) {
  const rows: any[] = [];
  for (const c of cases) {
    const fd = new FormData();
    fd.append("file", Bun.file(`audio/${c.id}.wav`), `${c.id}.wav`);
    fd.append("model", m);
    fd.append("prompt", "Indian user giving a voice command to a phone assistant. Mixed Hindi and English (Hinglish) is common: write Hindi words in Devanagari and English words in Latin script.");
    const t = performance.now();
    const r = await fetch("https://api.openai.com/v1/audio/transcriptions", { method: "POST", headers: { authorization: `Bearer ${key}` }, body: fd });
    const j: any = await r.json().catch(() => ({}));
    rows.push({ id: c.id, ref: c.text, text: j.text ?? `ERR ${r.status} ${j.error?.message?.slice(0, 60)}`, ms: Math.round(performance.now() - t) });
  }
  out[m] = rows;
  const ms = rows.map((r) => r.ms).sort((a, b) => a - b);
  console.log(`\n== ${m}  p50 ${ms[8]}ms  p90 ${ms[14]}ms`);
  for (const r of rows) console.log(`  ${r.id.padEnd(12)} ${r.text}`);
}
await Bun.write(`results-oai-stt.json`, JSON.stringify(out, null, 2));
