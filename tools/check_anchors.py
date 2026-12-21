#!/usr/bin/env python3
"""Dry run of client/apply_smp.py against another webcraft commit: every anchor that isn't found exactly once.
Usage: check_anchors.py <webcraft checkout> <commit>   (the checkout needs build/raw from that commit for PATCH_EDITS)"""
import hashlib
import json
import subprocess
import sys
from pathlib import Path

SMP = Path(__file__).resolve().parents[1] / "client"   # this checkout's layer (a worktree too)
sys.path.insert(0, str(SMP))
import apply_smp as A  # noqa: E402

root, commit = Path(sys.argv[1]), sys.argv[2]


def show(rel):
    return subprocess.run(["git", "-C", str(root), "show", f"{commit}:{rel}"], capture_output=True, text=True).stdout


bad = []
files = {}
for i, (rel, anchor, new) in enumerate(A.EDITS):
    text = files.setdefault(rel, show(rel))
    n = text.count(anchor)
    if n != 1:
        bad.append(("EDIT", i, rel, n, anchor[:160]))
        continue
    files[rel] = text.replace(anchor, new, 1)

text = show(A.INDEX)
for i, (kind, *args) in enumerate(A.INDEX_EDITS):
    if kind == "once":
        anchor, new = args
        n = text.count(anchor)
        if n != 1:
            bad.append(("INDEX", i, A.INDEX, n, anchor[:160]))
            continue
        text = text.replace(anchor, new, 1)
    else:
        start, end, new = args
        if text.count(start) != 1 or text.find(end, text.find(start)) < 0:
            bad.append(("INDEX-RANGE", i, A.INDEX, text.count(start), start[:160]))
            continue
        a = text.index(start)
        b = text.find(end, a)
        text = text[:a] + new + text[b + len(end):]

sys.path.insert(0, str(root / "scripts"))
from source_edits import apply_edits  # noqa: E402

manifest = json.loads(show("patches/manifest.json"))
for family, edits in A.PATCH_EDITS:
    entry = manifest["classes"].get(family)
    if entry is None:
        if family in set(getattr(A, "NEW_FAMILIES", ())):
            continue                       # ours: add_families decompiles it on its own
        bad.append(("PATCH", 0, family, 0, "family not in the new manifest"))
        continue
    raw_path = root / "build" / "raw" / (family + ".java")
    if not raw_path.is_file():
        bad.append(("PATCH", 0, family, 0, "no build/raw for it (run build.py sources at this commit)"))
        continue
    raw = raw_path.read_text(encoding="utf-8")
    if hashlib.sha256(raw.encode()).hexdigest() != entry["raw"]:
        bad.append(("PATCH", 0, family, 0, "build/raw doesn't match this commit's manifest"))
        continue
    for output in entry["outputs"]:
        before = apply_edits(raw, json.loads(show("patches/" + output["edits"])))
        for j, (anchor, new, *only) in enumerate(edits):
            if only and not output["path"].startswith(only[0]):
                continue                   # a twin-only edit (TWIN): the other output doesn't get it
            n = before.count(anchor)
            if n != 1:
                bad.append(("PATCH", j, output["path"], n, anchor[:160]))
                continue
            before = before.replace(anchor, new, 1)

for kind, i, where, n, anchor in bad:
    print(f"{kind} #{i} {where}: found {n}x\n    {anchor!r}")
print(f"{len(bad)} broken of {len(A.EDITS)} edits, {len(A.INDEX_EDITS)} index edits, {len(A.PATCH_EDITS)} patch families")
