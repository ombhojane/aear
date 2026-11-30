import { deviceArt } from "./tools";
for (const n of ["Airdopes Prime Supreme", "realme Buds T310", "OnePlus Nord Buds 3", "Galaxy Buds3 Pro", "Rockerz 551ANC"]) {
  const t = performance.now(); const a = await deviceArt(n);
  console.log(n.padEnd(24), a ? `${a.bytes.length} bytes alpha=${a.alpha}` : "none", `${(performance.now() - t).toFixed(0)}ms`);
}
