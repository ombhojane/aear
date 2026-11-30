// Which path gives us Google Search grounding? (keys never printed)
const env = await Bun.file(`${process.env.HOME}/mandi/mandiplus/.env`).text();
const dev = env.match(/^GEMINI_API_KEY=["']?([^"'\r\n]+)/m)?.[1]!;
const vtx = env.match(/^GEMINI_VERTEX_API_KEY=["']?([^"'\r\n]+)/m)?.[1]!;
const body = JSON.stringify({
  contents: [{ role: "user", parts: [{ text: "What is the top news headline in India today? One sentence." }] }],
  tools: [{ googleSearch: {} }],
  generationConfig: { maxOutputTokens: 200, thinkingConfig: { thinkingLevel: "minimal" } },
});
const tries: [string, string, Record<string, string>][] = [
  ["dev  3.5-flash-lite", "https://generativelanguage.googleapis.com/v1beta/models/gemini-3.5-flash-lite:generateContent", { "x-goog-api-key": dev }],
  ["vtx  3.5-flash-lite", `https://aiplatform.googleapis.com/v1/publishers/google/models/gemini-3.5-flash-lite:generateContent?key=${vtx}`, {}],
  ["vtx  3.6-flash", `https://aiplatform.googleapis.com/v1/publishers/google/models/gemini-3.6-flash:generateContent?key=${vtx}`, {}],
];
for (const [name, url, h] of tries) {
  const t0 = performance.now();
  const r = await fetch(url, { method: "POST", headers: { "content-type": "application/json", ...h }, body });
  const j: any = await r.json().catch(() => ({}));
  const text = j.candidates?.[0]?.content?.parts?.map((p: any) => p.text).join("") ?? "";
  const grounded = !!j.candidates?.[0]?.groundingMetadata?.webSearchQueries?.length;
  console.log(name, r.status, `${(performance.now() - t0).toFixed(0)}ms`, grounded ? "GROUNDED" : "", (j.error?.message ?? text).slice(0, 140).replace(/\n/g, " "));
}
