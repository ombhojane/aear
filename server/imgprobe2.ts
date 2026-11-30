const UA = { "user-agent": "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130 Safari/537.36", "accept-language": "en-IN,en;q=0.9" };
async function bing(q: string) {
  const html = await (await fetch(`https://www.bing.com/images/search?q=${encodeURIComponent(q)}&qft=+filterui:photo-transparent&form=IRFLTR&first=1`, { headers: UA })).text();
  return [...html.matchAll(/murl&quot;:&quot;(.*?)&quot;/g)].map(m => m[1]).slice(0, 5);
}
for (const q of ["boAt Airdopes Prime Supreme", "realme Buds T310", "OnePlus Nord Buds 3"]) console.log(q, await bing(q));
const s = await fetch("https://www.boat-lifestyle.com/products/boat-airdopes-prime-supreme.js", { headers: UA });
const sj: any = await s.json().catch(() => null);
console.log("shopify", s.status, sj?.title, sj?.images?.slice(0, 3));
