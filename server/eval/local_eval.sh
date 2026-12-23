#!/bin/sh
# Offline eval of a candidate on-device brain on THIS PC (llama.cpp official release binaries, localhost only).
# Starts llama-server on 127.0.0.1, runs BrainEvalRunner on the s3 fixtures, stops the server.
#
# Usage: server/eval/local_eval.sh <tag> <model.gguf> <mmproj.gguf> [configs] [profile] [think]
#   configs: comma list as in run_eval.sh (v512,v768,n …); profile: Contralto | sico; think: on | off | "" (template default)
# Env (or server/local.env): CONTRALTO_MODELS (required: dir with llama.cpp/bin and gguf/), NGL (999), CTX (8192), CONTRALTO_EVAL_EXTRA=1 (extra tasks),
#      CONTRALTO_EVAL_MAXNODES (80), CONTRALTO_EVAL_REPEAT (1), CONTRALTO_EVAL_SICONODES, CONTRALTO_FIXTURES (s3 fixtures dir).
# Results: prototype/runs/m1/eval-<tag>-<configs>.csv and .log (git-ignored).
. "$(dirname "$0")/../env.sh"; need CONTRALTO_MODELS   # server/local.env
cd "$(dirname "$0")/../.." || exit 1
TAG=$1; MODEL=$2; MMPROJ=$3; CONFIGS=${4:-v512}; PROFILE=${5:-contralto}; THINK=${6:-}
M=$CONTRALTO_MODELS
BIN="$M/llama.cpp/bin/llama-server.exe"
PORT=${PORT:-8095}
OUT="$PWD/prototype/runs/m1"; mkdir -p "$OUT"
FIX=${CONTRALTO_FIXTURES:-$PWD/prototype/runs/s3}; [ -d "$FIX" ] || FIX="$PWD/../contralto/prototype/runs/s3"
LOG="$OUT/server-$TAG.log"

"$BIN" -m "$M/gguf/$MODEL" --mmproj "$M/gguf/$MMPROJ" -ngl "${NGL:-999}" -c "${CTX:-8192}" -np 1 -fa on --jinja \
  --host 127.0.0.1 --port "$PORT" > "$LOG" 2>&1 &
PID=$!
for i in $(seq 1 120); do
  curl -s "http://127.0.0.1:$PORT/health" | grep -q '"ok"' && break
  sleep 1
done
# warm-up (the first CUDA request compiles kernels: ~60 s, not part of any step)
curl -s "http://127.0.0.1:$PORT/v1/chat/completions" -H 'Content-Type: application/json' \
  -d '{"messages":[{"role":"user","content":"hi"}],"max_tokens":4}' > /dev/null
grep -E "load time|model size|mmproj|CUDA0 model buffer" "$LOG" | head -5

CONTRALTO_EVAL_URL="http://127.0.0.1:$PORT/v1" CONTRALTO_EVAL_MODEL="$TAG" CONTRALTO_EVAL_CONFIGS="$CONFIGS" \
CONTRALTO_EVAL_MAXNODES=${CONTRALTO_EVAL_MAXNODES:-80} CONTRALTO_EVAL_REPEAT=${CONTRALTO_EVAL_REPEAT:-1} CONTRALTO_EVAL_COLD=${CONTRALTO_EVAL_COLD:-1} \
CONTRALTO_EVAL_PROFILE="$PROFILE" CONTRALTO_EVAL_THINK="$THINK" CONTRALTO_EVAL_DIR="$FIX" CONTRALTO_EVAL_OUT="$OUT/eval-$TAG-$CONFIGS.csv" \
./gradlew.bat :core:cleanTest :core:test --tests "dev.contralto.core.brain.BrainEvalRunner" -i 2>&1 \
  | grep --line-buffered -E "^ *(===|SUMMARY|ERR|v[0-9]+ |n  )|FAILED|error:" | tee "$OUT/eval-$TAG-$CONFIGS.log"

kill $PID 2>/dev/null; sleep 2
