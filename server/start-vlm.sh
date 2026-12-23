#!/bin/sh
# Start/stop the Contralto VLM (Qwen3-VL-8B + mmproj) on the AI server, port 8091 (LAN / tailnet only).
# Usage: server/start-vlm.sh start|stop|status   (run from the PC; ssh to CONTRALTO_VLM_SSH)
# Machine-specific values come from server/local.env (git-ignored; copy server/local.env.example):
#   CONTRALTO_VLM_SSH (user@host), CONTRALTO_VLM_BIND (the address llama-server binds to), CONTRALTO_VLM_LLAMA (llama-server
#   binary on the server), CONTRALTO_VLM_MODELS (models directory on the server).
# Ad-hoc launcher for development. In production the systemd unit server/contralto-vlm.service runs the same
# command; don't run both (same port). Env overrides: NGL (default 999), CTX (12288 = 6144/slot), NP (2),
# PORT (8091), EXTRA (extra llama-server flags). The mmproj MUST stay on the GPU (never pass
# --no-mmproj-offload: CPU image encoding takes 20-40 s).
# Does NOT touch any other service.
. "$(dirname "$0")/env.sh"
need CONTRALTO_VLM_SSH CONTRALTO_VLM_BIND CONTRALTO_VLM_LLAMA CONTRALTO_VLM_MODELS
HOST=$CONTRALTO_VLM_SSH
PORT=${PORT:-8091}; NGL=${NGL:-999}; CTX=${CTX:-12288}; NP=${NP:-2}
MODEL=${MODEL:-Qwen3VL-8B-Instruct-Q4_K_M.gguf}
MMPROJ=${MMPROJ:-mmproj-Qwen3VL-8B-Instruct-F16.gguf}
case "${1:-status}" in
  start)
    if ssh "$HOST" "systemctl is-active --quiet contralto-vlm || systemctl is-active --quiet koe-vlm"; then echo "contralto-vlm.service is running; use: sudo systemctl stop|start contralto-vlm"; exit 1; fi
    ssh "$HOST" "mkdir -p ~/contralto; cd ~/contralto; setsid nohup $CONTRALTO_VLM_LLAMA \
      -m $CONTRALTO_VLM_MODELS/$MODEL --mmproj $CONTRALTO_VLM_MODELS/$MMPROJ ${EXTRA--ctk q8_0 -ctv q8_0} \
      -ngl $NGL -fa on -np $NP -c $CTX --jinja --host $CONTRALTO_VLM_BIND --port $PORT \
      > ~/contralto/vlm-$PORT.log 2>&1 < /dev/null & echo \$! > ~/contralto/vlm-$PORT.pid; echo started pid \$(cat ~/contralto/vlm-$PORT.pid)" > /dev/null 2>&1 < /dev/null; echo started ;;
  stop)
    ssh "$HOST" "pkill -f '[l]lama-server .*--port $PORT( |\$)' && echo stopped" ;;
  status)
    ssh "$HOST" "curl -s -m 5 http://$CONTRALTO_VLM_BIND:$PORT/health; echo; tail -3 ~/contralto/vlm-$PORT.log" ;;
esac
