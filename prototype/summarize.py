"""Summarize prototype/runs/results.jsonl (last record per command id) into a markdown table."""
import json, os, statistics as st, sys
HERE = os.path.dirname(os.path.abspath(__file__))
def load(name):
    d = {}
    for l in open(os.path.join(HERE, "runs", name), encoding="utf-8"):
        r = json.loads(l); d[r["id"]] = r
    return d
R = load(sys.argv[1] if len(sys.argv) > 1 else "results.jsonl")
rows = sorted(R.values(), key=lambda r: r["id"])
need = [r for r in rows if not r["expect"].get("brain")]
brain = [r for r in rows if r["expect"].get("brain")]
res = [r for r in need if r["tier0"]]
ok = [r for r in need if r["tier0"] and r["correct"]]
print(f"solvable commands: {len(need)}; tier0 resolved: {len(res)} ({len(res)/len(need):.0%}); resolved & correct: {len(ok)} ({len(ok)/len(need):.0%}); accuracy among resolved: {len(ok)}/{len(res)}")
print(f"must-fall-through: {len(brain)}; correctly fell through: {sum(1 for r in brain if r['correct'])}")
bl = [r for r in need if r.get("baseline_ok")]
print(f"baseline (no alias tables) resolved&correct: {len(bl)}/{len(need)}")
print("\n| id | command | category | tier0 | correct | dump ms | resolve ms | action ms | note |\n|---|---|---|---|---|---|---|---|---|")
for r in rows:
    print(f"| {r['id']} | {r['cmd']} | {r['cat']} | {'yes' if r['tier0'] else 'no'} | {'yes' if r['correct'] else 'NO'} | {r.get('dump_ms')} | {r.get('resolve_ms')} | {r.get('action_ms')} | {(r.get('note') or r.get('dump_failed') or '')[:70]} |")
def med(k, rs):
    v = [r[k] for r in rs if r.get(k) is not None]; return (round(st.median(v), 2), min(v), max(v)) if v else None
print("dump ms (median,min,max):", med("dump_ms", rows)); print("resolve ms:", med("resolve_ms", rows))
print("action ms launch/tap/back/home:", med("action_ms", [r for r in rows if r.get("result", {}).get("kind") in ("launch", "tap", "back", "home")]))
print("action ms scroll:", med("action_ms", [r for r in rows if r.get("result", {}).get("kind") == "scroll"]))
print("baseline ok ids:", [r["id"] for r in bl])
