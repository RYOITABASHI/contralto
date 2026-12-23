# Sourced by the server scripts: loads server/local.env (git-ignored; copy server/local.env.example) without
# overriding variables already set, and provides need VAR (stops with a clear message when VAR is empty).
_contralto_env_file="$(cd "$(dirname "$0")" && pwd)/local.env"
[ -f "$_contralto_env_file" ] || _contralto_env_file="$(cd "$(dirname "$0")/.." && pwd)/local.env"
if [ -f "$_contralto_env_file" ]; then
  while IFS='=' read -r _k _v || [ -n "$_k" ]; do
    _k=$(printf '%s' "$_k" | tr -d ' \r')
    case "$_k" in ''|\#*) continue ;; esac
    _v=$(printf '%s' "$_v" | sed -e 's/\r$//' -e 's/^ *//' -e 's/ *$//' -e 's/^["'\'']//' -e 's/["'\'']$//')
    eval "_cur=\${$_k:-}"
    [ -n "$_cur" ] || export "$_k=$_v"
  done < "$_contralto_env_file"
fi
# Old names: KOE_X (environment or local.env) is used for CONTRALTO_X when that is not set.
for _k in $(export -p | sed -En 's/^(export|declare -x) KOE_([A-Za-z0-9_]*)=.*/\2/p'); do
  eval "_cur=\${CONTRALTO_$_k:-}"
  [ -n "$_cur" ] || eval "export CONTRALTO_$_k=\"\$KOE_$_k\""
done
need() {
  for _n in "$@"; do
    eval "_cur=\${$_n:-}"
    if [ -z "$_cur" ]; then echo "$_n is not set. Copy server/local.env.example to server/local.env and fill it in (or export $_n)." >&2; exit 2; fi
  done
}
