// omi-ear backend (Nov 21 2026): text brain on OpenAI (gpt-6-luna) + server-side tools + phone agent.
// Run: bun server.ts    (OPENAI_API_KEY from env or ~/products/aear/.env; Gemini Live is shelved)
import { deviceArt, runTool } from "./tools";
import { agentOutcome, agentStep } from "./agent";
import { turn } from "./brain";
import { BRAIN_MODEL, OPENAI_KEY, transcribe, transcribeShort } from "./openai";

const PORT = Number(process.env.PORT ?? 8787);
const DEVICE_SECRET = process.env.OMI_DEVICE_SECRET ?? ""; // set in prod; empty = local dev

Bun.serve({
  port: PORT,
  hostname: "0.0.0.0",
  async fetch(req) {
    const url = new URL(req.url);
    // The landing site and the APK are public; everything else needs the device secret.
    if (url.pathname === "/" || url.pathname === "/index.html") {
      return new Response(Bun.file(`${import.meta.dir}/site/index.html`), { headers: { "content-type": "text/html; charset=utf-8", "cache-control": "no-cache" } });
    }
    const asset = url.pathname.match(/^\/a\/([\w.-]+)$/);
    if (asset) {
      const f = Bun.file(`${import.meta.dir}/site/a/${asset[1]}`);
      if (!(await f.exists())) return new Response("none", { status: 404 });
      const ct = asset[1].endsWith(".png") ? "image/png" : asset[1].endsWith(".jpg") ? "image/jpeg" : "application/octet-stream";
      return new Response(f, { headers: { "content-type": ct, "cache-control": "max-age=86400" } });
    }
    if (url.pathname === "/aear.apk") {
      const f = Bun.file(`${import.meta.dir}/site/aear.apk`);
      if (!(await f.exists())) return new Response("none", { status: 404 });
      return new Response(f, { headers: { "content-type": "application/vnd.android.package-archive",
        "content-disposition": "attachment; filename=aear.apk", "content-length": String(f.size), "cache-control": "no-cache" } });
    }
    if (DEVICE_SECRET && req.headers.get("x-omi-secret") !== DEVICE_SECRET)
      return new Response("nope", { status: 401 });
    try {
      if (url.pathname === "/health") return Response.json({ ok: true, brain: BRAIN_MODEL });
      if (!OPENAI_KEY && (url.pathname === "/turn" || url.pathname === "/wake/verify"))
        return Response.json({ reply: "OpenAI key not set. Add OPENAI_API_KEY to .env to turn on voice.", done: true, error: "key not set" });
      if (url.pathname === "/turn" && req.method === "POST") {
        const body: any = await req.json();
        // Voice: the phone sends what it recorded; we transcribe it here and run the same turn.
        let heard: string | undefined, sttMs: number | undefined;
        if (body.audio) {
          const st = await transcribe(Buffer.from(String(body.audio), "base64"), String(body.mime ?? "audio/wav"), body.hints ?? []);
          heard = st.text.replace(/^[\s.,!?।]+$/, ""); sttMs = st.ms;
          console.log(`stt ${st.ms}ms [${st.model}] "${heard}"${st.error ? " ERR " + st.error : ""}`);
          if (!heard) return Response.json({ heard: "", reply: "", done: true, empty: true, stt_ms: sttMs, error: st.error });
          body.text = heard; delete body.audio;
        }
        const out: any = await turn(body);
        if (heard !== undefined) { out.heard = heard; out.stt_ms = sttMs; }
        console.log(`turn ${body.session?.slice(0, 6)} ${body.text ? `"${String(body.text).slice(0, 60)}"` : `${body.tool_results?.length ?? 0} results`} → ${out.phone_calls ? "phone: " + out.phone_calls.map((c) => c.name).join(",") : `"${(out.reply ?? "").slice(0, 80)}"`} ${out.ms ?? ""}ms`);
        return Response.json(out);
      }
      if (url.pathname === "/agent/outcome" && req.method === "POST") { await agentOutcome(await req.json()); return Response.json({ ok: true }); }
      if (url.pathname === "/agent/step" && req.method === "POST") {
        return Response.json(await agentStep(await req.json()));
      }
      if (url.pathname === "/youtube") {
        // search → first real video id (no API key; ytInitialData scrape), for "play X on YouTube"
        const q = (url.searchParams.get("q") ?? "").slice(0, 120);
        const t0 = performance.now();
        const html = await fetch(`https://www.youtube.com/results?search_query=${encodeURIComponent(q)}&sp=EgIQAQ%253D%253D`, {
          headers: { "user-agent": "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130 Safari/537.36", "accept-language": "en-IN,en;q=0.9" },
          signal: AbortSignal.timeout(5000),
        }).then((r) => r.text()).catch(() => "");
        const m = html.match(/"videoRenderer":\{"videoId":"([\w-]{11})"[\s\S]*?"title":\{"runs":\[\{"text":"(.*?)"\}/);
        console.log(`youtube "${q}" -> ${m?.[1] ?? "none"} ${(performance.now() - t0).toFixed(0)}ms`);
        return m ? Response.json({ id: m[1], title: m[2] }) : new Response("none", { status: 404 });
      }
      if (url.pathname === "/device-art") {
        const name = (url.searchParams.get("name") ?? "").trim().slice(0, 80);
        const art = name ? await deviceArt(name) : null;
        return art ? new Response(art.bytes, { headers: { "content-type": "application/octet-stream", "x-art-alpha": art.alpha ? "1" : "0", "cache-control": "max-age=604800" } })
                   : new Response("none", { status: 404 });
      }
      // Wake-word second stage: the phone's local recognizer flagged a short clip that might be "Hey aear"; confirm it with
      // the cloud transcriber (it heard omi's earbud audio as "Hello, Air" where the local model heard "hello here").
      if (url.pathname === "/wake/verify" && req.method === "POST") {
        const body: any = await req.json();
        const st = await transcribeShort(Buffer.from(String(body.audio ?? ""), "base64"), "audio/wav");
        // "aear" is said like "ear": short and vowel-only, so even good transcribers write omi's "Hey aear" as "hello here",
        // "he ear he", "so air", "yeah here here". Rule: a SHORT utterance made only of greeting words + ear-like words,
        // with at least one of each. "Hey, here is the year" or "is it here?" contain other words → not a wake.
        const toks = st.text.toLowerCase().replace(/[^a-z ]/g, " ").split(/\s+/).filter(Boolean);
        const G = new Set(["hey", "hi", "hello", "hallo", "he", "hay", "heya", "yeah", "ok", "okay", "so", "a", "high"]);
        const N = new Set(["ear", "air", "aear", "aer", "here", "hear", "year", "ere", "eyre", "er", "ayer", "eer", "ir"]);
        const wake = (toks.length >= 2 && toks.length <= 8 && toks.every((w) => G.has(w) || N.has(w)) && toks.some((w) => G.has(w)) && toks.some((w) => N.has(w)))
          || /(हे|हाय|हेलो|हैलो|ओके)\s*[,.]?\s*(एअर|एयर|ईयर|इयर|आयर|ईअर)/.test(st.text);
        console.log(`wake verify ${st.ms}ms "${st.text}" local="${String(body.local ?? "")}" → ${wake}`);
        return Response.json({ wake, heard: st.text, ms: st.ms });
      }
      // On-device models the app downloads on first run (wake word). Files ship in the image under models/.
      const mm = url.pathname.match(/^\/models\/(kws|asr)\/([\w.-]+)$/);
      if (mm) {
        const f = Bun.file(`${import.meta.dir}/models/${mm[1]}/${mm[2]}`);
        if (!(await f.exists())) return new Response("none", { status: 404 });
        // Cloud Run caps one response at 32 MB, so big files go out in byte ranges (the app asks for 8 MB at a time).
        const range = req.headers.get("range")?.match(/^bytes=(\d+)-(\d*)$/);
        if (range) {
          const start = Number(range[1]), end = Math.min(range[2] ? Number(range[2]) : f.size - 1, f.size - 1, start + 16 * 1024 * 1024 - 1);
          if (start >= f.size) return new Response("range", { status: 416, headers: { "content-range": `bytes */${f.size}` } });
          return new Response(f.slice(start, end + 1), { status: 206, headers: { "content-type": "application/octet-stream",
            "content-range": `bytes ${start}-${end}/${f.size}`, "content-length": String(end - start + 1), "accept-ranges": "bytes" } });
        }
        if (f.size > 30 * 1024 * 1024) return new Response("use a Range request", { status: 413 });
        return new Response(f, { headers: { "content-type": "application/octet-stream", "content-length": String(f.size), "accept-ranges": "bytes", "cache-control": "max-age=604800" } });
      }
      if (url.pathname === "/token") return Response.json({ error: "Gemini Live is shelved; use /turn" }, { status: 410 });
      const m = url.pathname.match(/^\/tools\/(\w+)$/);
      if (m && req.method === "POST") {
        const args = await req.json().catch(() => ({}));
        const t0 = performance.now();
        const result = await runTool(m[1], args).catch((e) => ({ error: String(e?.message ?? e) }));
        console.log(`tool ${m[1]} ${JSON.stringify(args)} ${(performance.now() - t0).toFixed(0)}ms -> ${JSON.stringify(result).slice(0, 140)}`);
        return Response.json(result);
      }
      return new Response("not found", { status: 404 });
    } catch (e: any) {
      console.error(e);
      return Response.json({ error: String(e?.message ?? e) }, { status: 500 });
    }
  },
});
console.log(`omi-ear server on :${PORT} (brain ${BRAIN_MODEL})`);
