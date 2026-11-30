// Logo round generator: OpenAI image generation (top tier, high quality). Usage: bun gen.ts r1
const key = (await Bun.file(`${import.meta.dir}/../.env`).text()).match(/^OPENAI_API_KEY=["']?([^"'\r\n]+)/m)![1];
const round = process.argv[2] ?? "r1";
const BASE = "Logo mark for a playful AI assistant that lives in your earbuds. Centered single icon, generous padding, no text, no letters, no watermark. Simple enough to read at 48px as an app icon. ";
const P: Record<string, string> = {
  "A-clean-doodle": BASE + "A single white stem-style wireless earbud drawn as a cute little character: two small black oval eyes on the bud head, a tiny rosy blush, and one small four-point sparkle floating just above it like a bright idea. Bold uniform black outline, flat white and soft grey fills, on a solid soft lavender (#DCD6FA) background. Friendly, curious, minimal doodle style like a modern sticker sheet.",
  "B-pencil": BASE + "Soft graphite pencil sketch on clean white paper: a cute stem-style earbud with two tiny dot eyes, a small periwinkle-blue crayon bow tied on its stem, and three little wobbly periwinkle sparkle doodles around its head like thoughts. Visible pencil grain and gentle hand-drawn wobble, imperfect lines, lots of white space. Charming, handmade, minimal.",
  "C-sticker": BASE + "Bold die-cut sticker: a chunky round earbud character (in-ear bean style) in hot pink with a thick dark outline, big shiny eyes, a happy open mouth, and a yellow lightning-spark antenna popping out of its top like an idea. Thick white sticker border with subtle drop shadow, punchy pink and lemon-yellow palette, playful energy, on a plain white background.",
  "D-flat-vector": BASE + "Modern flat vector illustration with no outlines: a lilac stem-style earbud character with a tiny simple face (two dot eyes, small smile), and a small lime-green thought bubble with three dots floating beside it, plus two tiny sparkles. Clean geometric shapes, soft lilac / lime / white palette, subtle flat shading only, on a solid off-white background. Cute, smart, minimal.",
  "E-peek-case": BASE + "A cute in-ear earbud character peeking out of its open charging case like a curious creature from a nest: only its round head and two big sparkly eyes visible over the case rim, one tiny star-sparkle above. Clean doodle line art, bold black outline, white case and buds with soft grey shading, on a pale sky-blue background. Curious, cozy, minimal.",
  "F-expressions": "Character sheet for a logo mascot: the SAME cute white stem-style earbud character shown in four small states in a 2x2 grid, clean doodle line style with bold black outline and flat white/grey fills on a soft lavender background: 1) listening — head tilted with two small curved sound-wave lines, 2) thinking — three small dots and a sparkle above, 3) happy done — closed smiling eyes and a tiny check-mark sparkle, 4) sleeping — eyes closed with a small 'z z'. Consistent proportions, minimal, cute, no other text.",
};
const run = async (name: string, prompt: string) => {
  const t = performance.now();
  const r = await fetch("https://api.openai.com/v1/images/generations", {
    method: "POST", headers: { authorization: `Bearer ${key}`, "content-type": "application/json" },
    body: JSON.stringify({ model: process.env.MODEL ?? "gpt-image-2.6-sunburst", prompt, size: "1024x1024", quality: "high", n: 1 }),
  });
  const j: any = await r.json();
  if (j.error) { console.log(name, "ERR", j.error.message.slice(0, 160)); return; }
  await Bun.write(`logos/${round}/${name}.png`, Buffer.from(j.data[0].b64_json, "base64"));
  console.log(name, "ok", Math.round((performance.now() - t) / 1000) + "s", JSON.stringify(j.usage ?? {}).slice(0, 120));
};
await Promise.all(Object.entries(P).map(([n, p]) => run(n, p)));
