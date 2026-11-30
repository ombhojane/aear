const UA = { "user-agent": "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130 Safari/537.36", "accept-language": "en-IN,en;q=0.9" };
for (const q of [process.argv[2]]) {
  const html = await (await fetch(`https://www.bing.com/images/search?q=${encodeURIComponent(q)}&qft=+filterui:photo-transparent&form=IRFLTR&first=1`, { headers: UA })).text();
  const urls = [...html.matchAll(/murl&quot;:&quot;(.*?)&quot;/g)].map(m => m[1].replace(/&amp;/g, "&")).slice(0, 10);
  for (const u of urls) {
    const b = await fetch(u, { headers: UA, signal: AbortSignal.timeout(6000) }).then(r => r.arrayBuffer()).then(a => new Uint8Array(a)).catch(() => null);
    const png = b && b[0] === 0x89 && b[1] === 0x50; const dv = b && new DataView(b.buffer);
    console.log(png ? `png ${dv!.getUint32(16)}x${dv!.getUint32(20)} ct=${b![25]}` : b ? `not png (${b[0].toString(16)})` : "fetch fail", u.slice(0, 110));
  }
}
