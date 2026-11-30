// Lists Live-capable Gemini models for the key in ~/mandi/mandiplus/.env (key never printed)
const env = await Bun.file(`${process.env.HOME}/mandi/mandiplus/.env`).text();
const key = env.match(/^GEMINI_API_KEY=["']?([^"'\r\n]+)/m)?.[1];
if (!key) throw new Error("no GEMINI_API_KEY");
const r = await fetch("https://generativelanguage.googleapis.com/v1beta/models?pageSize=300", { headers: { "x-goog-api-key": key } });
const d: any = await r.json();
if (d.error) { console.log(d.error.status, d.error.message?.slice(0, 200)); process.exit(1); }
for (const m of d.models) {
  const meth: string[] = m.supportedGenerationMethods ?? [];
  if (meth.includes("bidiGenerateContent")) console.log(m.name, "|", m.displayName);
}
