const env2 = await Bun.file(`${process.env.HOME}/mandi/mandipos-api/.env`).text();
const vtx2 = env2.match(/^GEMINI_VERTEX_API_KEY=["']?([^"'\r\n]+)/m)?.[1];
if (vtx2) {
  const r = await fetch(`https://aiplatform.googleapis.com/v1/publishers/google/models/gemini-3.5-flash-lite:generateContent?key=${vtx2}`, { method: "POST", headers: { "content-type": "application/json" },
    body: JSON.stringify({ contents: [{ role: "user", parts: [{ text: "Top India news headline today, one sentence." }] }], tools: [{ googleSearch: {} }] }) });
  const j: any = await r.json(); console.log("mandipos vertex:", r.status, !!j.candidates?.[0]?.groundingMetadata?.webSearchQueries?.length ? "GROUNDED" : "", (j.error?.message ?? j.candidates?.[0]?.content?.parts?.[0]?.text ?? "").slice(0, 120));
}
const UA = { "user-agent": "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130 Safari/537.36" };
let t = performance.now();
const ddg = await (await fetch("https://html.duckduckgo.com/html/?q=" + encodeURIComponent("RCB next match date"), { headers: UA })).text();
const snippets = [...ddg.matchAll(/class="result__snippet"[^>]*>([\s\S]*?)<\/a>/g)].map(m => m[1].replace(/<[^>]+>/g, "").trim()).slice(0, 3);
console.log("ddg:", `${(performance.now()-t).toFixed(0)}ms`, snippets.length, "snippets |", snippets[0]?.slice(0, 120));
t = performance.now();
const rss = await (await fetch("https://news.google.com/rss?hl=en-IN&gl=IN&ceid=IN:en", { headers: UA })).text();
const titles = [...rss.matchAll(/<item><title>([\s\S]*?)<\/title>/g)].map(m => m[1]).slice(0, 3);
console.log("gnews:", `${(performance.now()-t).toFixed(0)}ms`, titles.length, "|", titles[0]?.slice(0, 120));
t = performance.now();
const w: any = await (await fetch("https://api.open-meteo.com/v1/forecast?latitude=12.97&longitude=77.59&current=temperature_2m,weather_code&timezone=Asia/Kolkata")).json();
console.log("open-meteo:", `${(performance.now()-t).toFixed(0)}ms`, JSON.stringify(w.current));
