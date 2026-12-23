# Contralto server (AI server VLM)

## Running service
- Machine-specific values (ssh destination, bind address, paths on the server, eval URL, adb serial) live in the
  git-ignored `server/local.env`; copy `server/local.env.example` and fill it in. Scripts stop with a message naming
  any missing value.
- Endpoint: `http://<CONTRALTO_VLM_BIND>:8091/v1` on a LAN or tailnet address (no API key by default). Set the same URL in
  the Contralto app (settings: AI server URL).
- Model: Qwen3-VL-8B-Instruct Q4_K_M + mmproj F16, llama.cpp (Vulkan), binary `CONTRALTO_VLM_LLAMA`, models in `CONTRALTO_VLM_MODELS`.
- Log: `~/contralto/vlm-8091.log` on the AI server.
- Start (from the PC): `server/start-vlm.sh start`  — Stop: `server/start-vlm.sh stop`  — Status: `server/start-vlm.sh status`.
- Effective command (defaults of the script):
  `llama-server -m $CONTRALTO_VLM_MODELS/Qwen3VL-8B-Instruct-Q4_K_M.gguf --mmproj $CONTRALTO_VLM_MODELS/mmproj-Qwen3VL-8B-Instruct-F16.gguf -ctk q8_0 -ctv q8_0 -ngl 999 -fa on -np 2 -c 12288 --jinja --host $CONTRALTO_VLM_BIND --port 8091`

## VRAM budget
If the GPU is shared, tune the offloaded layers and context to fit the remaining memory. The historical benchmarks below used 12 offloaded layers on a shared 16 GB GPU.

## Image latency finding (the ">30 s with a screenshot" problem)
Cause: the first setup used `--no-mmproj-offload` (vision encoder on CPU): 20-40 s per new image. With the mmproj on the GPU (current config), cold image requests
(`server/eval/bench_image.py`, prompt includes image, nothing cached):

| long edge | image tokens (approx) | PNG KB | cold request | same image, new question |
|---|---|---|---|---|
| 512 | 245 | 70 | 3.6 s | 1.4 s |
| 768 | 525 | 118 | 4.2 s | 1.6 s |
| 1024 | 885 | 170 | 6.8 s | 1.6 s |
| 1400 | 1693 | 252 | 11.9 s | 1.7 s |

Remaining cold time is mostly image encode + prefill on a GPU shared with the resident MiniCPM and 12 CPU-side layers.

## Prefix cache
User message order is now: system (fixed) -> [screen header + nodes] -> [screenshot] -> [command + history]. Measured (768 px, same screen, different question):
old order (command first): 329 of 852 prompt tokens reused, 4.6 s (image re-encoded); new order: 838 of 852 reused, 1.9 s.
With `-np 2` and `slotId = null` the server picks the slot by prompt similarity, so several clients can share it without queuing behind one pinned slot.

## Eval (14 tasks on 7 real screens: Settings connections page, Settings display, Calculator, Chrome x2, Play Store, custom home; Japanese commands)
`server/eval/run_eval.sh v512,v768,v1024,n 80` (Kotlin runner `core/.../brain/BrainEvalRunner.kt`; fixtures from `server/eval/capture.py`, stored in git-ignored `prototype/runs/s3/`).
Click tasks pass if the chosen node/tap lies in the expected row; answer tasks pass on a keyword. maxNodes=80, qwen3vl at ngl 12 (latencies include a busy shared GPU, so treat as upper bounds).

| config | accuracy | first-call p50 / max | repeat (identical request) p50 / max | avg prompt tokens | image KB |
|---|---|---|---|---|---|
| vision 512 + nodes | 14/14 | 5.2 s / 10.2 s | 2.3 s / 6.2 s | 1833 | 67 |
| vision 768 + nodes | 14/14 | 9.7 s / 20.5 s | 2.4 s / 6.8 s | 2113 | 112 |
| vision 1024 + nodes | 13/14 | 8.4 s / 14.4 s | 2.5 s / 6.9 s | 2473 | 184 |
| nodes only (no image) | 12/14 | 4.2 s / 7.6 s | 2.2 s / 6.6 s | 1611 | 0 |

Notes: first-call numbers mix cold and partly-warm prefixes (earlier runs left KV in the slots), so use the cold table above for image cost. Repeated identical requests
reuse ~100% of the prompt (cached tokens ~= prompt tokens) and cost ~2.3 s, which is the decode + minimal prefill floor on this config.
Nodes-only fails the two "read what the page says" tasks (they need the picture); 1024 px missed one "ダークモードにして" case (model answered "already on").

## Recommended defaults
`BrainConfig(baseUrl="http://<ai-server>:8091/v1", model="qwen3vl", slotId=null, maxNodes=80, useVision=true, timeoutMs=60000)`, screenshot long edge 512-768 (512 if latency matters; both 14/14 here).
Server: `-np 2` is enough for one phone; keep `slotId=null`.

## Production: systemd unit

`contralto-vlm.service` (this directory) is the template. Its machine-specific values come from `/etc/contralto/contralto-vlm.env`
(see the comment at the top of the unit; the unit does not start without it), and `User=` / `Group=` must be set
to the account that owns the models. `systemctl start` returns after `/health` answers. To free the GPU for
something else, stop the unit and start it again afterwards (the unit comment shows how).

`start-vlm.sh` is for development only and refuses to start while the unit is active.

## Where a brain step's time goes (B1, Fold6, 2026-12-17)

Contralto now logs llama-server `timings` per step (`promptN`, `promptMs`, `cacheN`, `predictedN`, `predictedMs` in the
`brain` metrics line). On this unit (Qwen3-VL-8B Q4_K_M, -ngl 999, Vulkan, 512 px screenshots):

- Prefill of uncached tokens is about **2.3 ms per token** (≈430 tok/s), and every new screen is cold after the system
  prompt: the node list and the image change together. A cold step with ~250 new tokens (image + command) costs
  ~1.25 s; the image encode is roughly half of that.
- Decode is ~16 ms per token; a one-action reply (12-20 tokens) costs 0.2-0.35 s.
- Client overhead (upload, JSON, Tailscale) is ~0.2 s. One outlier of 7 s with a normal 2 s server time was seen.

So prompt tokens decide the latency. The compact node list (Contralto `BrainPrompt`) cut the median uncached prompt from
878 to ~450-620 tokens per step and the per-step p50 from 2.9 s to 2.3 s (max 9.2 s → 2.9 s).
Cold s3 eval at 384 px: 14/14, p50 1.8 s vs 2.3 s at 512 px (not the default: small page text is harder to read).

Server flags measured by the AI server's operator (1280x720 test PNG, first
request after start, no cache, shared GPU):

| Setting | VRAM total | prompt_n | prompt_ms | wall |
|---|---|---|---|---|
| baseline (`-np 2`, default ubatch 512) | 15.97 GiB | 901 | 7528 | 10.13 s |
| `-np 1` | 15.92 GiB | 902 | 7393 | 9.85 s |
| `-np 1 -ub 1024` | 15.48 GiB | 902 | 5082 | 7.41 s |
| `-np 1 -ub 2048` | 15.83 GiB | 902 | 5043 | 7.38 s |
| **`-np 2 -ub 1024` (adopted)** | 15.46 GiB | 902 | 5054 | 7.37 s |
| baseline + `--image-max-tokens 160` | 15.94 GiB | 166 | 664 | 2.87 s |

- `-ub 1024` cuts prefill by ~33% on that 900-token test prompt; 2048 adds nothing. On Contralto's real cold prompts
  (250-650 tokens, i.e. at or below the old ubatch of 512) the device remeasure showed no measurable gain (step p50
  2.27 s -> 2.33 s, within noise). Kept: it is harmless, uses slightly less VRAM and helps longer prompts. `-b` already defaults to 2048. Decode speed is unchanged.
- `-np` does not change KV size (`-c` does); `-np 2` stays so the planner's text-only calls and the screen calls keep
  separate prefix caches.
- `--image-max-tokens` is not used: the server warns Qwen-VL needs >= 1024 image tokens for grounding, and Contralto taps by
  coordinates. Contralto's 512 px screenshots are ~200 image tokens anyway.

## Remote TTS (reading voice)

API contract for the AI server's TTS: [docs/tts-server.md](../docs/tts-server.md). A stdlib-only mock for testing
the app without the server: `python server/tts-mock/tts_mock.py --port 8092` (sine tone; `--first-delay`, `--fail`,
`--reject-lang`, `--stall-after` reproduce the fallback cases).
