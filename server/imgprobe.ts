const UA = { "user-agent": "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130 Safari/537.36" };
async function images(q: string) {
  const page = await (await fetch(`https://duckduckgo.com/?q=${encodeURIComponent(q)}&iax=images&ia=images`, { headers: UA })).text();
  const vqd = page.match(/vqd=["']?([\d-]+)/)?.[1];
  if (!vqd) return { error: "no vqd" };
  const r = await fetch(`https://duckduckgo.com/i.js?l=in-en&o=json&q=${encodeURIComponent(q)}&vqd=${vqd}&f=,,,,,&p=1`, { headers: { ...UA, referer: "https://duckduckgo.com/" } });
  const j: any = await r.json().catch(() => ({}));
  return (j.results ?? []).slice(0, 6).map((x: any) => `${x.width}x${x.height} ${x.image}`);
}
for (const q of ["boAt Airdopes Prime Supreme earbuds png", "realme Buds T310 png"]) console.log(q, await images(q));
