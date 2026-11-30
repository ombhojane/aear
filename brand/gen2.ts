// Round 2+: generations and edits. bun gen2.ts <round> <prompts.json>   (json: {name: {prompt, edit?: [paths]}})
const key = (await Bun.file(`${import.meta.dir}/../.env`).text()).match(/^OPENAI_API_KEY=["']?([^"'\r\n]+)/m)![1];
const [round, file] = process.argv.slice(2);
const jobs: Record<string, { prompt: string; edit?: string[] }> = await Bun.file(file).json();
const MODEL = process.env.MODEL ?? "gpt-image-2.6-sunburst";
const run = async (name: string, j: { prompt: string; edit?: string[] }) => {
  const t = performance.now();
  let r: Response;
  if (j.edit) {
    const fd = new FormData();
    fd.append("model", MODEL); fd.append("prompt", j.prompt); fd.append("quality", "high"); fd.append("size", j.size ?? "1024x1024");
    for (const p of j.edit) fd.append("image[]", Bun.file(p), p.split("/").pop());
    r = await fetch("https://api.openai.com/v1/images/edits", { method: "POST", headers: { authorization: `Bearer ${key}` }, body: fd });
  } else {
    r = await fetch("https://api.openai.com/v1/images/generations", {
      method: "POST", headers: { authorization: `Bearer ${key}`, "content-type": "application/json" },
      body: JSON.stringify({ model: MODEL, prompt: j.prompt, size: j.size ?? "1024x1024", quality: "high", n: 1 }),
    });
  }
  const o: any = await r.json();
  if (o.error) { console.log(name, "ERR", o.error.message.slice(0, 200)); return; }
  await Bun.write(`logos/${round}/${name}.png`, Buffer.from(o.data[0].b64_json, "base64"));
  console.log(name, "ok", Math.round((performance.now() - t) / 1000) + "s");
};
await Promise.all(Object.entries(jobs).map(([n, j]) => run(n, j)));
