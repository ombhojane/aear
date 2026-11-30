// Resolve a search to a YouTube video id without an API key (ytInitialData scrape).
const q = process.argv[2] ?? "A Thousand Years Christina Perri";
const t0 = performance.now();
const html = await (await fetch(`https://www.youtube.com/results?search_query=${encodeURIComponent(q)}&sp=EgIQAQ%253D%253D`, { headers: { "user-agent": "Mozilla/5.0 (Macintosh; Intel Mac OS X 14_0) AppleWebKit/537.36 (KHTML, like Gecko) Chrome/130 Safari/537.36", "accept-language": "en-IN,en;q=0.9" } })).text();
const ids = [...html.matchAll(/"videoRenderer":\{"videoId":"([\w-]{11})"[\s\S]*?"title":\{"runs":\[\{"text":"(.*?)"\}/g)].slice(0, 3).map(m => `${m[1]}  ${m[2]}`);
console.log(`${(performance.now() - t0).toFixed(0)}ms`, ids);
