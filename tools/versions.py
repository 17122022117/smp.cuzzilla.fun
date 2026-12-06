#!/usr/bin/env python3
"""What's pinned vs. what's newest upstream (owner, 2026-12-06: nothing auto-updates; Claude reads the changelogs and
tells the owner when an update is worth it). Read-only: it never changes a pin.

  python3 tools/versions.py          table of pins, newest upstream, changelog links
  python3 tools/versions.py --json   the same as JSON

Sources: docker-compose.yml (image digests, PAPER_BUILD, VELOCITY_*, MODRINTH_PROJECTS), limbo/Dockerfile,
gateway|bot/constraints.txt, CLAUDE.md (webcraft commit).
"""
from __future__ import annotations

import json
import re
import sys
import urllib.parse
import urllib.request
from pathlib import Path

REPO = Path(__file__).resolve().parents[1]
UA = {"User-Agent": "smp-version-check (+https://github.com)"}


def get(url: str):
    req = urllib.request.Request(url, headers=UA)
    with urllib.request.urlopen(req, timeout=20) as r:
        return json.loads(r.read())


def compose():
    import yaml  # PyYAML (the test venv has it; system python3 usually does too)
    return yaml.safe_load((REPO / "docker-compose.yml").read_text())


def default(expr: str) -> str:
    m = re.match(r"\$\{[A-Z_]+:-([^}]*)\}", str(expr))
    return m.group(1) if m else str(expr)


def paper_like(project: str, version: str, pinned_build: str) -> dict:
    for url, pick in (
        (f"https://fill.papermc.io/v3/projects/{project}/versions/{version}/builds",
         lambda d: [(b["id"], b.get("channel", ""), [c.get("summary", c.get("message", "")) for c in b.get("commits", [])])
                    for b in d]),
        (f"https://api.papermc.io/v2/projects/{project}/versions/{version}/builds",
         lambda d: [(b["build"], b.get("channel", ""), [c.get("summary", c.get("message", "")) for c in b.get("changes", [])])
                    for b in d["builds"]]),
    ):
        try:
            builds = sorted(pick(get(url)), key=lambda b: int(b[0]))
        except Exception:  # noqa: BLE001 - try the next API
            continue
        newer = [b for b in builds if int(b[0]) > int(pinned_build)]
        return {"pinned": pinned_build, "newest": str(builds[-1][0]) if builds else "?",
                "changes": [f"#{b[0]} {b[1]}: {msg}" for b in newer for msg in b[2]][:15],
                "link": f"https://papermc.io/downloads/{project}"}
    return {"pinned": pinned_build, "newest": "?", "changes": ["(PaperMC API unreachable)"], "link": ""}


def modrinth(slug: str, pinned_id: str, mc: str) -> dict:
    try:
        q = urllib.parse.urlencode({"loaders": '["paper"]', "game_versions": f'["{mc}"]'})
        vs = get(f"https://api.modrinth.com/v2/project/{slug}/version?{q}")
    except Exception as e:  # noqa: BLE001
        return {"pinned": pinned_id, "newest": "?", "changes": [str(e)], "link": ""}
    by_id = {v["id"]: v for v in vs}
    pinned = by_id.get(pinned_id)
    newest = vs[0] if vs else None
    newer = [v for v in vs if pinned is None or v["date_published"] > pinned["date_published"]]
    return {"pinned": pinned["version_number"] if pinned else pinned_id,
            "newest": newest["version_number"] if newest else "?",
            "changes": [f'{v["version_number"]}: {(v.get("changelog") or "").strip().splitlines()[0][:120] if v.get("changelog") else ""}'
                        for v in newer][:8],
            "link": f"https://modrinth.com/plugin/{slug}/changelog"}


def docker_hub(image: str, pinned_digest: str) -> dict:
    repo, _, rest = image.partition(":")
    tag = rest.split("@")[0] or "latest"
    try:
        d = get(f"https://hub.docker.com/v2/repositories/{repo}/tags/{tag}")
        latest = d.get("digest", "?")
    except Exception as e:  # noqa: BLE001
        latest = f"? ({e})"
    return {"pinned": pinned_digest[:19], "newest": latest[:19],
            "changes": [] if latest == pinned_digest else ["tag moved: read the image's releases before re-pinning"],
            "link": f"https://github.com/{repo.replace('itzg/', 'itzg/docker-').replace('docker-minecraft-server', 'docker-minecraft-server')}/releases"}


def pypi(pkg: str, pinned: str) -> dict:
    try:
        newest = get(f"https://pypi.org/pypi/{pkg}/json")["info"]["version"]
    except Exception as e:  # noqa: BLE001
        newest = f"? ({e})"
    return {"pinned": pinned, "newest": newest, "changes": [], "link": f"https://pypi.org/project/{pkg}/#history"}


def github_release(repo: str, pinned: str) -> dict:
    try:
        newest = get(f"https://api.github.com/repos/{repo}/releases/latest")["tag_name"]
    except Exception as e:  # noqa: BLE001
        newest = f"? ({e})"
    return {"pinned": pinned, "newest": newest, "changes": [], "link": f"https://github.com/{repo}/releases"}


def github_commit(repo: str, pinned: str) -> dict:
    try:
        newest = get(f"https://api.github.com/repos/{repo}/commits?per_page=1")[0]["sha"]
    except Exception as e:  # noqa: BLE001
        newest = f"? ({e})"
    return {"pinned": pinned[:12], "newest": newest[:12], "changes": [],
            "link": f"https://github.com/{repo}/compare/{pinned[:12]}...HEAD"}


def collect() -> dict[str, dict]:
    d = compose()
    out: dict[str, dict] = {}
    smp = d["services"]["smp"]["environment"]
    mc = default(smp["VERSION"])
    out[f"paper {mc}"] = paper_like("paper", mc, default(smp["PAPER_BUILD"]))
    vel = d["services"]["velocity"]["environment"]
    out["velocity"] = paper_like("velocity", default(vel["VELOCITY_VERSION"]), default(vel["VELOCITY_BUILD_ID"]))
    seen = set()
    for name, svc in d["services"].items():
        img = svc.get("image")
        if img and img not in seen:
            seen.add(img)
            out[f"image {img.split('@')[0]}"] = docker_hub(img, img.split("@")[1])
        for proj in str((svc.get("environment") or {}).get("MODRINTH_PROJECTS", "")).split():
            slug, _, vid = proj.partition(":")
            if f"plugin {slug}" not in out:
                out[f"plugin {slug}"] = modrinth(slug, vid, mc)
    m = re.search(r"NANOLIMBO_VERSION=(\S+)", (REPO / "limbo" / "Dockerfile").read_text())
    out["nanolimbo"] = github_release("Nan1t/NanoLimbo", m.group(1) if m else "?")
    for svc in ("gateway", "bot"):
        for line in (REPO / svc / "constraints.txt").read_text().splitlines():
            if line.startswith(("aiohttp==", "discord.py==")):
                pkg, ver = line.split("==")
                out.setdefault(f"python {pkg}", pypi(pkg, ver))
    m = re.search(r"pinned at `([0-9a-f]{40})`", (REPO / "CLAUDE.md").read_text())
    if m:
        out["webcraft"] = github_commit("chiikabu/webcraft", m.group(1))
    return out


def main(argv: list[str]) -> int:
    res = collect()
    if "--json" in argv:
        print(json.dumps(res, indent=1))
        return 0
    for name, r in res.items():
        flag = "  " if r["pinned"] == r["newest"] or r["newest"].startswith(r["pinned"]) else "↑ "
        print(f"{flag}{name:<34} pinned {r['pinned']:<22} newest {r['newest']:<22} {r['link']}")
        for c in r["changes"]:
            print(f"      {c}")
    return 0


if __name__ == "__main__":
    sys.exit(main(sys.argv))
