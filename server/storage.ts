// Durable storage: a Cloud Storage bucket on Cloud Run (its local disk is wiped on every restart),
// plain files when running on the Mac. Used for memory notes and the training-data logs.
import { mkdir } from "node:fs/promises";
import { dirname } from "node:path";

const BUCKET = process.env.OMI_BUCKET ?? "";
const LOCAL = `${import.meta.dir}/data`;

let tok = { v: "", exp: 0 };
async function token() {
  if (Date.now() < tok.exp) return tok.v;
  const r = await fetch("http://metadata.google.internal/computeMetadata/v1/instance/service-accounts/default/token", { headers: { "Metadata-Flavor": "Google" } });
  const j: any = await r.json();
  tok = { v: j.access_token, exp: Date.now() + (j.expires_in - 120) * 1000 };
  return tok.v;
}

export const durable = () => !!BUCKET;

export async function put(name: string, body: string | Uint8Array, type = "application/json") {
  if (!BUCKET) {
    const path = `${LOCAL}/${name}`;
    await mkdir(dirname(path), { recursive: true });
    await Bun.write(path, body);
    return;
  }
  await fetch(`https://storage.googleapis.com/upload/storage/v1/b/${BUCKET}/o?uploadType=media&name=${encodeURIComponent(name)}`, {
    method: "POST", headers: { authorization: `Bearer ${await token()}`, "content-type": type }, body,
  }).catch((e) => console.error("gcs put", name, e));
}

export async function get(name: string): Promise<string | null> {
  if (!BUCKET) {
    const f = Bun.file(`${LOCAL}/${name}`);
    return (await f.exists()) ? f.text() : null;
  }
  const r = await fetch(`https://storage.googleapis.com/storage/v1/b/${BUCKET}/o/${encodeURIComponent(name)}?alt=media`, {
    headers: { authorization: `Bearer ${await token()}` },
  }).catch(() => null);
  return r?.ok ? r.text() : null;
}

/** Append-style log: one object per record in the cloud (GCS can't append), JSONL locally. */
export async function logRecord(kind: string, rec: Record<string, unknown>) {
  const day = new Date().toISOString().slice(0, 10);
  const line = JSON.stringify({ ts: new Date().toISOString(), ...rec });
  if (!BUCKET) {
    await mkdir(`${LOCAL}/${kind}`, { recursive: true });
    const { appendFile } = await import("node:fs/promises");
    await appendFile(`${LOCAL}/${kind}/${day}.jsonl`, line + "\n").catch(() => {});
    return;
  }
  await put(`${kind}/${day}/${Date.now()}-${Math.random().toString(36).slice(2, 7)}.json`, line);
}
