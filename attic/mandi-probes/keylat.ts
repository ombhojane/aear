const H = process.env.HOME;
const dev = (await Bun.file(`${H}/mandi/mandiplus/.env`).text()).match(/^GEMINI_API_KEY=["']?([^"'\r\n]+)/m)![1];
const vtx = (await Bun.file(`${H}/mandi/mandipos-api/.env`).text()).match(/^GEMINI_VERTEX_API_KEY=["']?([^"'\r\n]+)/m)![1];
const body = JSON.stringify({ contents: [{ role: "user", parts: [{ text: "Reply with JSON {\"a\":1}" }] }], generationConfig: { responseMimeType: "application/json", maxOutputTokens: 30, thinkingConfig: { thinkingLevel: "minimal" } } });
for (const model of ["gemini-3.5-flash-lite", "gemini-3.6-flash"]) for (const [name, url, h] of [
  ["dev", `https://generativelanguage.googleapis.com/v1beta/models/${model}:generateContent`, { "x-goog-api-key": dev }],
  ["vtx", `https://aiplatform.googleapis.com/v1/publishers/google/models/${model}:generateContent?key=${vtx}`, {}]] as const) {
  for (let k = 0; k < 2; k++) {
    const t = performance.now();
    const r = await fetch(url, { method: "POST", headers: { "content-type": "application/json", ...h }, body, signal: AbortSignal.timeout(15000) }).catch(e => ({ status: "timeout" } as any));
    const j: any = r.json ? await r.json().catch(() => ({})) : {};
    console.log(model.padEnd(22), name, r.status, `${(performance.now() - t).toFixed(0)}ms`, (j.error?.message ?? "").slice(0, 60));
  }
}
