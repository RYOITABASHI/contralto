"""Machine-specific settings of the dev scripts (adb, device serial, tool paths, AI server URL).

They live in a git-ignored KEY=VALUE file: prototype/local.env (copy prototype/local.env.example) or, for the
server scripts, server/local.env. An environment variable of the same name wins over the file. The old names (KOE_X for CONTRALTO_X) are still read,
after the new ones, so existing local.env files keep working. Nothing
machine-specific is committed; a missing value stops the script with a message naming it.
"""
import os

HERE = os.path.dirname(os.path.abspath(__file__))
ROOT = os.path.dirname(HERE)


def load(path):
    vals = {}
    if os.path.exists(path):
        with open(path, encoding="utf-8") as f:
            for line in f:
                line = line.strip()
                if not line or line.startswith("#") or "=" not in line:
                    continue
                k, v = line.split("=", 1)
                vals[k.strip()] = v.strip().strip('"').strip("'")
    return vals


class Env:
    def __init__(self, path):
        self.path = path
        self._vals = None

    def get(self, name, default=None):
        if self._vals is None:
            self._vals = load(self.path)
        names = [name] + ([legacy(name)] if legacy(name) else [])
        for src in (os.environ, self._vals):
            for n in names:
                if src.get(n):
                    return src.get(n)
        return default

    def need(self, name):
        v = self.get(name)
        if not v:
            rel = os.path.relpath(self.path, ROOT).replace(os.sep, "/")
            raise SystemExit(f"{name} is not set. Copy {rel}.example to {rel} and fill it in (or export {name}).")
        return v


def legacy(name):
    """CONTRALTO_X -> KOE_X (the name before the rename), else None."""
    return "KOE_" + name[len("CONTRALTO_"):] if name.startswith("CONTRALTO_") else None


def getenv(name, default=None):
    """os.environ only (no file), with the old name as fallback."""
    return os.environ.get(name) or (os.environ.get(legacy(name)) if legacy(name) else None) or default


PROTOTYPE = Env(os.path.join(HERE, "local.env"))
SERVER = Env(os.path.join(ROOT, "server", "local.env"))


def adb_cmd(env=PROTOTYPE):
    """[adb, -s, serial]: CONTRALTO_ADB (default: adb on PATH) and ANDROID_SERIAL (adb's own variable; required)."""
    return [env.get("CONTRALTO_ADB", "adb"), "-s", env.need("ANDROID_SERIAL")]
