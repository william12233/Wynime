#!/usr/bin/env python3
"""Lightweight repo guards (phase 5/6).

1. Brand links: no upstream community links / bot identity anywhere in the
   tree (allowlist: .github/guards-allowlist.txt, one `path:pattern` per line).
2. Hardcoded Chinese in Compose Text("...") under commonMain: only *added*
   lines in the PR/push diff are checked, so existing stock does not turn CI
   red on day one. New UI strings belong in app-lang resources.
"""
import os, re, subprocess, sys

BRAND_PATTERNS = [r"t\.me/", r"qm\.qq\.com", r"jq\.qq\.com", r"openanibot"]
SKIP_DIRS = {".git", "build", ".gradle", "node_modules"}
TEXT_ZH = re.compile(r'Text\(\s*"[^"]*[\u4e00-\u9fff]')

def allowlist():
    p = ".github/guards-allowlist.txt"
    if not os.path.exists(p):
        return set()
    return {l.strip() for l in open(p, encoding="utf-8") if l.strip() and not l.startswith("#")}

def brand_check():
    allow, bad = allowlist(), []
    for root, dirs, files in os.walk("."):
        dirs[:] = [d for d in dirs if d not in SKIP_DIRS]
        for f in files:
            path = os.path.join(root, f)[2:]
            if path in (".github/scripts/guards.py", ".github/guards-allowlist.txt"):
                continue
            try:
                text = open(path, encoding="utf-8", errors="strict").read()
            except (UnicodeDecodeError, OSError):
                continue
            for pat in BRAND_PATTERNS:
                if re.search(pat, text) and f"{path}:{pat}" not in allow:
                    bad.append(f"{path}: matches /{pat}/")
    return bad

def diff_base():
    base = os.environ.get("GUARD_DIFF_BASE", "")
    if base and subprocess.run(["git", "rev-parse", "--verify", base],
                               capture_output=True).returncode == 0:
        return base
    return "HEAD^" if subprocess.run(["git", "rev-parse", "--verify", "HEAD^"],
                                     capture_output=True).returncode == 0 else None

def chinese_check():
    base = diff_base()
    if not base:
        print("guards: no diff base available, skipping hardcoded-Chinese check")
        return []
    diff = subprocess.run(["git", "diff", f"{base}...HEAD", "--", "*.kt"],
                          capture_output=True, text=True).stdout
    bad, path = [], "?"
    for line in diff.splitlines():
        if line.startswith("+++ b/"):
            path = line[6:]
        elif line.startswith("+") and not line.startswith("+++"):
            if "commonMain" in path and TEXT_ZH.search(line):
                bad.append(f"{path}: {line[1:].strip()[:120]}")
    return bad

def main():
    failures = []
    for name, fn in [("brand links", brand_check), ("hardcoded Chinese Text()", chinese_check)]:
        bad = fn()
        print(f"guards[{name}]: {'FAIL' if bad else 'ok'}")
        failures += [f"[{name}] {b}" for b in bad]
    for f in failures:
        print("::error::" + f)
    sys.exit(1 if failures else 0)

if __name__ == "__main__":
    main()
