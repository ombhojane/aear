// All Gemini access goes through Vertex AI on omi's own GCP project (gracelabsindia@gmail.com).
// Auth: short-lived OAuth tokens — from the GCP metadata server when deployed (Cloud Run / GCE),
// otherwise from the local gcloud login. No API keys anywhere.

export const PROJECT = process.env.OMI_GCP_PROJECT ?? "project-e2fb6f12-874b-46b0-b78";
export const ACCOUNT = process.env.OMI_GCP_ACCOUNT ?? "gracelabsindia@gmail.com";
// Mumbai: Live setup ~0.3 s from India vs 2+ s for US regions (measured Nov 21 2026)
export const LIVE_LOCATION = process.env.OMI_LIVE_LOCATION ?? "asia-south1";

let cached = { token: "", exp: 0 };

export async function accessToken(): Promise<string> {
  if (process.env.OMI_ACCESS_TOKEN) return process.env.OMI_ACCESS_TOKEN;
  if (Date.now() < cached.exp) return cached.token;
  if (process.env.K_SERVICE || process.env.GCE_METADATA_HOST) {
    const r = await fetch("http://metadata.google.internal/computeMetadata/v1/instance/service-accounts/default/token", {
      headers: { "Metadata-Flavor": "Google" },
    });
    const j: any = await r.json();
    cached = { token: j.access_token, exp: Date.now() + (j.expires_in - 120) * 1000 };
  } else {
    const t = (await Bun.$`gcloud auth print-access-token --account=${ACCOUNT}`.quiet().text()).trim();
    cached = { token: t, exp: Date.now() + 40 * 60_000 };   // gcloud tokens live ~60 min
  }
  return cached.token;
}

const host = (loc: string) => (loc === "global" ? "aiplatform.googleapis.com" : `${loc}-aiplatform.googleapis.com`);

export const modelPath = (model: string, loc: string) =>
  `projects/${PROJECT}/locations/${loc}/publishers/google/models/${model}`;

/** generateContent on Vertex. Returns the parsed JSON (check .error / .candidates). */
export async function generate(model: string, body: unknown, opts: { location?: string; timeoutMs?: number } = {}) {
  const loc = opts.location ?? "global";
  const r = await fetch(`https://${host(loc)}/v1/${modelPath(model, loc)}:generateContent`, {
    method: "POST",
    headers: { authorization: `Bearer ${await accessToken()}`, "content-type": "application/json" },
    body: JSON.stringify(body),
    signal: AbortSignal.timeout(opts.timeoutMs ?? 10_000),
  });
  const j: any = await r.json().catch(() => ({}));
  if (!r.ok && !j.error) j.error = { code: r.status, message: r.statusText };
  return j;
}

export const textOf = (j: any): string =>
  j?.candidates?.[0]?.content?.parts?.map((p: any) => p.text ?? "").join("").trim() ?? "";

export const liveUrl = () =>
  `wss://${host(LIVE_LOCATION)}/ws/google.cloud.aiplatform.v1beta1.LlmBidiService/BidiGenerateContent`;
