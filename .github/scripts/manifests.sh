#!/usr/bin/env bash
# Writes latest-stable.json and latest-beta.json into the folder given ($1) from the public releases, and (with $2 = upload) puts them on the "manifest" release.
# stable = newest published full release with an APK; beta = newest published release (pre-release or not) with an APK. Drafts are never listed.
set -euo pipefail
OUT=${1:-.}; REPO=${GITHUB_REPOSITORY:-DarrenHD23/BatteryBuddy}
mkdir -p "$OUT"
gh api "repos/$REPO/releases?per_page=100" --paginate > "$OUT/releases.json"
python3 - "$OUT" "$REPO" <<'PY'
import json, sys, hashlib, urllib.request, os
out, repo = sys.argv[1], sys.argv[2]
txt = open(f"{out}/releases.json").read()
dec = json.JSONDecoder(); i = 0; allr = []
while i < len(txt):
    while i < len(txt) and txt[i].isspace(): i += 1
    if i >= len(txt): break
    o, j = dec.raw_decode(txt, i); i = j
    allr += o if isinstance(o, list) else [o]
best = {"stable": None, "beta": None}
for r in allr:
    if r.get("draft"): continue
    tag = r.get("tag_name", "")
    if not tag.startswith("build-"): continue
    try: n = int(tag[6:])
    except ValueError: continue
    apk = next((a for a in r.get("assets", []) if a["name"].endswith(".apk")), None)
    if not apk: continue
    ent = (n, r, apk)
    if not r.get("prerelease") and (best["stable"] is None or n > best["stable"][0]): best["stable"] = ent
    if best["beta"] is None or n > best["beta"][0]: best["beta"] = ent
def sha(url):
    h = hashlib.sha256()
    req = urllib.request.Request(url, headers={"User-Agent": "bb-manifest"})
    with urllib.request.urlopen(req) as f:
        while True:
            b = f.read(1 << 20)
            if not b: break
            h.update(b)
    return h.hexdigest()
cache = {}
for ch, ent in best.items():
    if ent is None: continue
    n, r, apk = ent
    if n not in cache: cache[n] = sha(apk["browser_download_url"])
    notes = "\n".join(l for l in (r.get("body") or "").splitlines() if not l.lower().startswith(("co-authored-by", "claude-session"))).strip()[:1500]
    m = {"channel": ch, "build": n, "title": r.get("name") or f"Build {n}", "apk_url": apk["browser_download_url"], "sha256": cache[n], "size": apk["size"], "notes": notes}
    json.dump(m, open(f"{out}/latest-{ch}.json", "w"), indent=2)
    print(ch, n)
PY
rm -f "$OUT/releases.json"
if [ "${2:-}" = "upload" ]; then
  gh release view manifest -R "$REPO" >/dev/null 2>&1 || gh release create manifest -R "$REPO" --prerelease --title "Update manifests" --notes "Machine-read files for the CoastPilot app. Rewritten automatically." 
  for f in "$OUT"/latest-*.json; do gh release upload manifest "$f" -R "$REPO" --clobber; done
fi
