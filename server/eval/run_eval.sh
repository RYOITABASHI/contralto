#!/bin/sh
# Live eval of OpenAiBrain against llama-server using fixtures in prototype/runs/s3 (captured by capture.py).
# Usage: server/eval/run_eval.sh [configs] [maxnodes]   configs: comma list of v512,v768,v1024 (vision, long edge px) and n (nodes only)
. "$(dirname "$0")/../env.sh"; need CONTRALTO_EVAL_URL   # server/local.env
cd "$(dirname "$0")/../.." || exit 1
CONTRALTO_EVAL_URL=$CONTRALTO_EVAL_URL \
CONTRALTO_EVAL_CONFIGS=${1:-v768,n} CONTRALTO_EVAL_MAXNODES=${2:-120} \
CONTRALTO_EVAL_DIR="$PWD/prototype/runs/s3" CONTRALTO_EVAL_OUT="$PWD/prototype/runs/s3/eval-${1:-v768,n}.csv" \
./gradlew.bat :core:cleanTest :core:test --tests "dev.contralto.core.brain.BrainEvalRunner" -i 2>&1 | grep --line-buffered -E "^ *(===|SUMMARY|ERR|v[0-9]+ |n  )|FAILED|error:"
