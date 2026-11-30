const t0 = performance.now();
const r = await fetch("http://localhost:8787/token", { method: "POST" });
const j: any = await r.json();
console.log(r.status, `${(performance.now()-t0).toFixed(0)}ms`, j.error ?? `token ok (${String(j.token).slice(0,14)}…) model=${j.model}`);
