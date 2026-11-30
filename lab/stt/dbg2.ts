import { generate } from "../../server/vertex";
const data = Buffer.from(await Bun.file("audio/en-timer.wav").arrayBuffer()).toString("base64");
for (const [m, loc] of [["gemini-3.5-flash-lite", "global"], ["gemini-3.6-flash", "global"], ["gemini-3.6-flash", "asia-south1"], ["gemini-3.6-flash", "us-central1"]]) {
  const t = await generate(m, { contents: [{ role: "user", parts: [{ text: "Say hi" }] }], generationConfig: { maxOutputTokens: 10, thinkingConfig: { thinkingLevel: "minimal" } } }, { location: loc });
  const a = await generate(m, { contents: [{ role: "user", parts: [{ text: "Transcribe:" }, { inlineData: { mimeType: "audio/wav", data } }] }], generationConfig: { maxOutputTokens: 40, thinkingConfig: { thinkingLevel: "minimal" } } }, { location: loc });
  console.log(`${m} @${loc}`.padEnd(36), "text:", t.error ? `${t.error.code} ${t.error.message.slice(0, 50)}` : "OK", "| audio:", a.error ? `${a.error.code} ${a.error.message.slice(0, 50)}` : `OK "${a.candidates?.[0]?.content?.parts?.[0]?.text?.trim()}"`);
}
