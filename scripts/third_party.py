"""Regenerate the dependency table of THIRD_PARTY_NOTICES.md from Gradle.

Usage: python scripts/third_party.py   (prints the Markdown table; paste it into THIRD_PARTY_NOTICES.md)
Reads `:app:dependencies --configuration releaseRuntimeClasspath` and each artifact's POM (license name, project
URL) from the local Gradle cache (~/.gradle, or GRADLE_USER_HOME). Run a build first so the POMs are cached.
"""
import glob, os, re, subprocess, sys
import xml.etree.ElementTree as ET

ROOT = os.path.dirname(os.path.dirname(os.path.abspath(__file__)))
CACHE = os.path.join(os.environ.get("GRADLE_USER_HOME") or os.path.expanduser("~/.gradle"), "caches", "modules-2", "files-2.1")


def deps():
    gradlew = os.path.join(ROOT, "gradlew.bat" if os.name == "nt" else "gradlew")
    r = subprocess.run([gradlew, "-q", ":app:dependencies", "--configuration", "releaseRuntimeClasspath"],
                       cwd=ROOT, capture_output=True, text=True)
    if r.returncode != 0:
        raise SystemExit("gradle failed (ANDROID_HOME set?):\n" + r.stderr[-2000:])
    out = r.stdout
    found = set()
    for m in re.finditer(r"([\w.-]+):([\w.-]+):(\d[^\s()]*)(?: -> (\d[^\s()]*))?", out):
        found.add((m.group(1), m.group(2), m.group(4) or m.group(3)))
    return sorted(found)


def license_of(g, a, v, depth=0):
    poms = glob.glob(os.path.join(CACHE, g, a, v, "*", "*.pom"))
    if not poms:
        return None, None
    text = re.sub(r'xmlns="[^"]+"', "", open(poms[0], encoding="utf-8", errors="replace").read(), count=1)
    root = ET.fromstring(text)
    url = (root.findtext("./url") or root.findtext("./scm/url") or "").strip()
    names = [(l.findtext("name") or "").strip() for l in root.findall("./licenses/license")]
    if names:
        return "; ".join(names), url
    parent = root.find("./parent")
    if parent is not None and depth < 4:
        n, u = license_of(parent.findtext("groupId"), parent.findtext("artifactId"), parent.findtext("version"), depth + 1)
        return n, url or u
    return None, url


def main():
    print("| Artifact | Version | License (from its POM) | Project |")
    print("|---|---|---|---|")
    for g, a, v in deps():
        if a.endswith("-bom"):
            continue  # version alignment only, no code
        n, u = license_of(g, a, v)
        print(f"| `{g}:{a}` | {v} | {n or 'UNKNOWN: check'} | {u} |")


if __name__ == "__main__":
    sys.exit(main())
