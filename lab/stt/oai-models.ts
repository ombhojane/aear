// List every model the omisaur OpenAI key can reach (key never printed)
const key = (await Bun.file(`${import.meta.dir}/../../.env`).text()).match(/^OPENAI_API_KEY=["']?([^"'\r\n]+)/m)![1];
const r = await fetch("https://api.openai.com/v1/models", { headers: { authorization: `Bearer ${key}` } });
const j: any = await r.json();
if (j.error) { console.log(r.status, j.error.message); process.exit(1); }
const ids: string[] = j.data.map((m: any) => m.id).sort();
const groups: Record<string, string[]> = {};
for (const id of ids) {
  const g = /transcri|whisper|stt/.test(id) ? "speech-to-text" : /tts|speech|voice/.test(id) ? "text-to-speech" : /realtime|audio/.test(id) ? "realtime/audio" :
    /embed/.test(id) ? "embeddings" : /image|dall|sora/.test(id) ? "image/video" : /moderation/.test(id) ? "moderation" : "text/chat";
  (groups[g] ??= []).push(id);
}
for (const [g, l] of Object.entries(groups)) console.log(`\n${g} (${l.length}):\n  ${l.join("\n  ")}`);
