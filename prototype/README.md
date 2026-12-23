# prototype (P0)

PC-side ADB prototype: how far does a no-model "tier 0" (app-name dictionary + accessibility-tree text match)
get on everyday Japanese voice commands on the Galaxy Z Fold6? Results: [RESULTS.md](RESULTS.md).
ADB timing is not representative of on-device speed (uiautomator dump is slow); hit rate and failure modes are the point.

| file | what |
|---|---|
| `contralto_p0.py` | stdlib-only: adb wrapper, `uiautomator dump` -> UiNode-shaped JSON, app list with ja labels, rule resolver (`resolve()`), executor |
| `commands.py` | the 29-command set (expected outcomes, setup steps, checks) and the runner |
| `summarize.py` | markdown tables from `runs/results.jsonl` |
| `make_fixtures.py` | scrubs `runs/raw_*.json` into `fixtures/*.json` (+ audit that refuses to write if a forbidden pattern survives) |
| `fixtures/` | scrubbed ScreenSnapshot JSON + `apps.json` (AppEntry) for other squads; committed |
| `runs/` | raw device data, git-ignored (contains personal data, never commit) |

Usage (Git Bash, `PYTHONIOENCODING=utf-8`): `python contralto_p0.py apps | dump | resolve "設定を開いて" | run --ids 1-12`.
`run` takes the shared `.device.lock` (mkdir) and always ends on Home. Machine-specific values (adb path, device serial, aapt2, AI server URL) go in the git-ignored `prototype/local.env` (copy `prototype/local.env.example`); scripts stop with a message naming a missing one.
