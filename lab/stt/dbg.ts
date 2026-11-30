import { DECLARATIONS } from "../../server/tools";
import { generate } from "../../server/vertex";
const data = Buffer.from(await Bun.file("audio/en-timer.wav").arrayBuffer()).toString("base64");
const j = await generate("gemini-3.6-flash", { contents: [{ role: "user", parts: [{ inlineData: { mimeType: "audio/wav", data } }] }],
  tools: [{ functionDeclarations: DECLARATIONS }], toolConfig: { functionCallingConfig: { mode: "ANY" } }, generationConfig: { temperature: 0, thinkingConfig: { thinkingLevel: "minimal" } } });
console.log(JSON.stringify(j).slice(0, 700));
const j2 = await generate("gemini-3.6-flash", { contents: [{ role: "user", parts: [{ text: "Transcribe:" }, { inlineData: { mimeType: "audio/wav", data } }] }] });
console.log(JSON.stringify(j2).slice(0, 400));
