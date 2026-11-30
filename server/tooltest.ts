import { runTool } from "./tools";
for (const [n, a] of [["web_search", { query: "who won the last IPL final" }], ["news", { topic: "cricket" }], ["weather", {}], ["set_timer", { seconds: 60 }]] as const) {
  const t = performance.now(); const r = await runTool(n, a);
  console.log(n, `${(performance.now() - t).toFixed(0)}ms`, JSON.stringify(r).slice(0, 230));
}
