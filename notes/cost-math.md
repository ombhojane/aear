# Omi Ear cost math (from our measured sessions, Nov 2026 prices)

Prices (per 1M tokens, audio ≈ 25 tokens/s):
- gemini-3.8-live: audio in $3.00 (→ $0.0045/min of open mic), audio out $12 (→ $0.018/min of Omi speaking)
- gemini-3.5-flash-lite (text): in $0.30, out $2.50
- gemini-3.5-transcribe-live (STT): $3.50 audio in (→ $0.00525/min)

Measured command session (our OPPO logs): mic open ~20 s, Omi speaks ~8 s, 1–2 tool calls.

## Per typical command
| Path | Cost/command | ₹ | Notes |
|---|---|---|---|
| Native audio Live (today) | ≈ $0.0040 | ₹0.33 | 20s in ($0.0015) + 8s out ($0.0024) |
| Half-cascade: Live STT + flash-lite + cloud TTS | ≈ $0.0025 | ₹0.21 | TTS dominates |
| Full cascade: local ASR + flash-lite + local TTS | ≈ $0.00065 | ₹0.054 | 1.5k tok in / 80 out; caching cuts more |
| Agent step (flash-lite, ~2k in/100 out) | ≈ $0.00085/step | — | 5-step task ≈ $0.004 |
| Fully local SLM | $0 | ₹0 | quality TBD |

## Per heavy user (20 commands + 5 min chat/day, 30 days)
- All native-audio Live: ≈ $5.9/mo ≈ ₹490 → infeasible free
- Commands on full cascade + chat on Live: ≈ $0.39 + $3.45 = $3.84/mo → still chat-dominated
- Commands cascade + chat capped 1 min/day on Live: ≈ $1.1/mo ≈ ₹92
- Commands local-first (70% local hit) + chat capped: ≈ $0.5–0.7/mo ≈ ₹40–60

Conclusion: native audio is the money hole. Feasibility = route commands away from Live
(local → cascade), keep Live as a premium "conversation mode". ₹99–199/mo hosted tier has
healthy margin if free tier = local+cascade unlimited commands, capped Live minutes.
