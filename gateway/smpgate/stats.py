"""Stats page (owner, 2026-12-05): /stats for logged-in members. smp-polish posts snapshots of everyone's vanilla
statistics to /internal/stats (the SMP every minute, the Season 0 museum hourly, the kitpvp arena's own kill/streak
numbers and Brawl's wins every minute; docker network only, shared secret,
refused through nginx); the gateway keeps the newest per server (memory + a file next to the DB, so a restart doesn't
blank the page) and renders leaderboards server-side. Every value is escaped: names come from the game.
"""
from __future__ import annotations

import hmac
import html
import json
import logging
from pathlib import Path

from aiohttp import web

log = logging.getLogger("smpgate.stats")
SERVERS = ("smp", "museum", "kitpvp", "fps", "race", "brawl")
ARENAS = ("kitpvp", "fps")   # kill/death boards (the deathmatch server exports the same shape as the arena)
NUMBERS = ("playMinutes", "deaths", "mobKills", "playerKills", "travelKm", "diamonds", "fish", "trades", "dragon",
           "kills", "bestStreak", "bounties", "drops", "wins", "podiums", "races", "raceKm", "shopSales", "shopBuys", "fights", "knockedOff", "falls", "duelWins")
BOARDS = [("playMinutes", "playtime"), ("deaths", "deaths"), ("mobKills", "mobs killed"), ("playerKills", "players killed"),
          ("travelKm", "distance"), ("diamonds", "diamonds mined"), ("fish", "fish caught"), ("trades", "villager trades"),
          ("drops", "signal drops claimed"), ("shopSales", "shop sales")]
# the arena (kitpvp/): "kd" is worked out here, and only for people with KD_MIN_KILLS kills (one lucky kill isn't a K/D)
KITPVP_BOARDS = [("kills", "kills"), ("kd", "K/D (10+ kills)"), ("bestStreak", "best streak"), ("bounties", "bounties claimed"),
                 ("deaths", "deaths"), ("duelWins", "duels won")]
KD_MIN_KILLS = 10
# racing (race/): the server's own clock; best laps per track and class come as their own boards ("tracks")
# Brawl (brawl/): fights to the end, practice alone doesn't count
BRAWL_BOARDS = [("wins", "wins"), ("knockedOff", "knocked off the map"), ("fights", "fights"), ("falls", "lives lost")]
RACE_BOARDS = [("wins", "wins"), ("podiums", "podiums"), ("races", "races"), ("raceKm", "distance raced")]
FIRSTS = {"death": "first death", "nether": "first in the nether", "end": "first in the end", "diamond": "first diamond",
          "dragon": "dragon slayer", "shop": "first shop", "sale": "first shop sale", "tv": "first giant TV"}


def _file(app, server: str) -> Path:
    return Path(app["cfg"].db_path).resolve().parent / f"stats-{server}.json"


def load(app) -> None:
    app["stats"] = {}
    for s in SERVERS:
        try:
            app["stats"][s] = json.loads(_file(app, s).read_text())
        except (OSError, ValueError):
            pass


SHOP_KINDS = ("sell", "buy", "showcase")
SHOP_STATES = ("open", "low", "sold out", "paused", "closed")
SHOPS_MAX = 300


def _shop_text(v, cap: int = 40) -> str:
    """One printable line: no control/format characters (no fake newlines in the bot's reply), capped."""
    import unicodedata
    if not isinstance(v, str):
        return ""
    t = "".join(" " if unicodedata.category(c)[0] == "C" else c for c in v)
    return " ".join(t.split())[:cap]


def clean_shops(shops) -> list:
    """The chest shops block (docs/CHEST-SHOPS-PLAN.md § 3.7): item, price, stock state and, only for shops whose owner
    shows the location, a rough area. Anything else (a name, exact coordinates) is dropped here, whatever was sent."""
    out = []
    if not isinstance(shops, list):
        return out
    for s in shops[:SHOPS_MAX]:
        if not isinstance(s, dict) or s.get("kind") not in SHOP_KINDS or s.get("state") not in SHOP_STATES:
            continue
        item, pay = _shop_text(s.get("item")), _shop_text(s.get("pay"))
        count, price, left = s.get("count"), s.get("price"), s.get("left", 0)
        if not item or not pay:
            continue
        if not all(isinstance(n, int) and not isinstance(n, bool) for n in (count, price, left)):
            continue
        if not (1 <= count <= 100_000 and 1 <= price <= 100_000 and 0 <= left <= 1_000_000):
            continue
        row = {"kind": s["kind"], "item": item, "count": count, "pay": pay, "price": price, "state": s["state"],
               "left": left}
        area = _shop_text(s.get("area"), 32)
        if area:
            row["area"] = area
        out.append(row)
    return out


def clean(d: dict) -> dict | None:
    """Keep only what the page shows, with sane types and sizes; None when it isn't a snapshot."""
    if not isinstance(d, dict) or d.get("server") not in SERVERS or not isinstance(d.get("players"), list):
        return None
    if len(d["players"]) > 300:
        return None
    players = []
    for p in d["players"]:
        if not isinstance(p, dict) or not isinstance(p.get("name"), str):
            continue
        row = {"name": p["name"][:16]}
        for k in NUMBERS:
            v = p.get(k, 0)
            row[k] = v if isinstance(v, (int, float)) and 0 <= v < 1e12 else 0
        if isinstance(p.get("kit"), str):
            row["kit"] = p["kit"][:16]
        players.append(row)
    firsts = {str(k)[:32]: str(v)[:16] for k, v in (d.get("firsts") or {}).items()} if isinstance(d.get("firsts"), dict) else {}
    day = d.get("day") if isinstance(d.get("day"), int) else 0
    length = d.get("length") if isinstance(d.get("length"), int) else 0
    out = {"server": d["server"], "at": str(d.get("at", ""))[:40], "day": day, "length": length,
           "firsts": dict(list(firsts.items())[:20]), "players": players}
    if "shops" in d:
        out["shops"] = clean_shops(d.get("shops"))
    view = d.get("viewCap")                    # dynamic view distance (smp-polish ViewDistance, owner 12-23)
    if isinstance(view, int) and not isinstance(view, bool) and 2 <= view <= 32:
        out["viewCap"] = view
    if d["server"] == "race":
        out["tracks"] = _clean_tracks(d.get("tracks"))
    return out


def _clean_tracks(raw) -> list:
    """Racing's best-lap boards: [{name, boards: [{label, rows: [{name, car, lap, manual}]}]}], capped and typed.
    manual = driven changing gear by hand: the time carries an "M"."""
    tracks = []
    for t in (raw if isinstance(raw, list) else [])[:20]:
        if not isinstance(t, dict) or not isinstance(t.get("name"), str):
            continue
        boards = []
        for b in (t.get("boards") if isinstance(t.get("boards"), list) else [])[:36]:   # 3 kinds x classes
            if not isinstance(b, dict) or not isinstance(b.get("label"), str):
                continue
            rows = []
            for r in (b.get("rows") if isinstance(b.get("rows"), list) else [])[:10]:
                lap = r.get("lap") if isinstance(r, dict) else None
                if not isinstance(r, dict) or not isinstance(r.get("name"), str) or not isinstance(lap, (int, float)) \
                        or isinstance(lap, bool) or not 0 < lap < 1e6:
                    continue
                rows.append({"name": r["name"][:16], "car": str(r.get("car", ""))[:24], "lap": float(lap),
                             "manual": r.get("manual") is True})
            boards.append({"label": b["label"][:32], "rows": rows})
        tracks.append({"name": t["name"][:40], "boards": boards})
    return tracks


async def handle_post(request: web.Request) -> web.Response:
    from .config import internal_source
    cfg = request.app["cfg"]
    if request.headers.get("X-Real-IP") is not None:
        return web.Response(status=404)
    source = internal_source(cfg, request.headers.get("X-SMP-Secret", ""))
    if source is None:
        return web.Response(status=403)
    try:
        snap = clean(await request.json())
    except ValueError:
        snap = None
    if snap is None:
        return web.Response(status=400)
    if snap["server"] != source:                 # each server only posts its own numbers
        return web.Response(status=403)
    request.app["stats"][snap["server"]] = snap
    try:
        f = _file(request.app, snap["server"])
        tmp = f.with_suffix(".tmp")
        tmp.write_text(json.dumps(snap))
        tmp.replace(f)
    except OSError as e:
        log.warning("stats: could not persist: %s", e)
    return web.Response(status=204)


async def handle_summary(request: web.Request) -> web.Response:
    """The bot's slash commands (/season, /stats): the newest snapshots. Docker network only, same secret."""
    cfg = request.app["cfg"]
    if request.headers.get("X-Real-IP") is not None:
        return web.Response(status=404)
    if not cfg.voice_secret or not hmac.compare_digest(request.headers.get("X-SMP-Secret", "").encode(), cfg.voice_secret.encode()):
        return web.Response(status=403)
    return web.json_response({s: request.app["stats"].get(s) for s in SERVERS})


def _fmt(key: str, v) -> str:
    if key == "playMinutes":
        h, m = divmod(int(v), 60)
        return f"{h} h {m:02d}" if h else f"{m} min"
    if key == "travelKm":
        return f"{v:.1f} km"
    if key == "kd":
        return f"{v:.2f}"
    if key == "raceKm":
        return f"{v:.1f} km"
    return f"{int(v):,}".replace(",", " ")


def boards(snap: dict, me: str, which=None) -> str:
    out = ['<div class="board-grid">']
    players = snap["players"]
    if snap.get("server") in ARENAS:
        players = [dict(p, kd=(p["kills"] / max(1, p["deaths"]) if p["kills"] >= KD_MIN_KILLS else 0)) for p in players]
    for key, label in (KITPVP_BOARDS if snap.get("server") in ARENAS else RACE_BOARDS if snap.get("server") == "race"
                       else BRAWL_BOARDS if snap.get("server") == "brawl" else BOARDS):
        if snap.get("server") == "fps" and key == "bounties":
            continue   # no bounties in deathmatch
        if key == "duelWins" and not any(p.get(key, 0) > 0 for p in players):
            continue   # duels aren't open yet (kitpvp.duels.enabled), or nobody fought one
        rows = sorted((p for p in players if p.get(key, 0) > 0), key=lambda p: -p[key])[:10]
        out.append(f'<section class="board"><h3>{html.escape(label)}</h3><ol>')
        if not rows:
            out.append('<li class="empty"><span class="n">nobody yet</span></li>')
        for i, p in enumerate(rows, 1):
            cls = ' class="me"' if p["name"].lower() == me.lower() else ""
            out.append(f'<li{cls}><span class="n">{i}. {html.escape(p["name"])}</span>'
                       f'<span class="v">{html.escape(_fmt(key, p[key]))}</span></li>')
        out.append("</ol></section>")
    out.append("</div>")
    return "".join(out)


def lap_time(v: float) -> str:
    """1:02.345 (minutes only when there are any)."""
    ms = int(round(v * 1000))
    m, rest = divmod(ms, 60000)
    return f"{m}:{rest // 1000:02d}.{rest % 1000:03d}" if m else f"{rest // 1000}.{rest % 1000:03d}"


def laps(snap: dict, me: str) -> str:
    out = []
    for t in snap.get("tracks", []):
        out.append(f'<h2 class="track">{html.escape(t["name"])}</h2><div class="board-grid">')
        for b in t["boards"]:
            out.append(f'<section class="board"><h3>{html.escape(b["label"])}</h3><ol>')
            if not b["rows"]:
                out.append('<li class="empty"><span class="n">nobody yet</span></li>')
            for i, r in enumerate(b["rows"], 1):
                cls = ' class="me"' if r["name"].lower() == me.lower() else ""
                car = f' · {html.escape(r["car"])}' if r["car"] else ""
                out.append(f'<li{cls}><span class="n">{i}. {html.escape(r["name"])}{car}</span>'
                           f'<span class="v">{html.escape(lap_time(r["lap"]))}{" M" if r.get("manual") else ""}</span></li>')
            out.append("</ol></section>")
        out.append("</div>")
    return "".join(out)


def render(app, me: str, which: str) -> str:
    stats = app.get("stats", {})
    race_tab = f'<a href="/stats?s=race"{" class=on" if which == "race" else ""}>racing</a>' \
        if getattr(app["cfg"], "race_live", False) else ""
    brawl_tab = f'<a href="/stats?s=brawl"{" class=on" if which == "brawl" else ""}>brawl</a>' \
        if getattr(app["cfg"], "brawl_live", False) else ""
    tabs = ('<nav class="tabs">'
            f'<a href="/stats"{" class=on" if which == "smp" else ""}>this season</a>'
            f'<a href="/stats?s=0"{" class=on" if which == "museum" else ""}>season 0</a>'
            f'<a href="/stats?s=kitpvp"{" class=on" if which == "kitpvp" else ""}>kitpvp</a>'
            f'<a href="/stats?s=fps"{" class=on" if which == "fps" else ""}>deathmatch</a>{race_tab}{brawl_tab}</nav>')
    snap = stats.get(which)
    if which == "smp":
        if snap is None or snap["day"] <= 0:
            body = '<p class="lead">The season hasn\'t started yet. Last year\'s numbers are under <b>season 0</b>.</p>'
        else:
            view = f' Render distance lately: <b>{snap["viewCap"]}</b> chunks (more when the server is quiet).' \
                if snap.get("viewCap") else ""
            day = f'<p class="lead">Day <b>{snap["day"]}</b> of {snap["length"]}.{view}</p>' if snap["day"] <= snap["length"] \
                else '<p class="lead">The season is over. These are the final numbers.</p>'
            firsts = "".join(f'<li><span class="n">{html.escape(FIRSTS.get(k, k.replace("-", " ")))}</span>'
                             f'<span class="v">{html.escape(v)}</span></li>' for k, v in snap["firsts"].items())
            body = day + (f'<section class="board firsts"><h3>season firsts</h3><ol>{firsts}</ol></section>' if firsts else "") \
                + boards(snap, me)
    elif which == "kitpvp":
        body = '<p class="lead">The arena, all time. Pause menu → Server Links → <a href="/kitpvp/">kitpvp arena</a>.</p>' \
            + (boards(snap, me) if snap and snap["players"] else '<p class="lead">No fights yet.</p>')
    elif which == "fps":
        body = '<p class="lead">Deathmatch, all time. Pause menu → Server Links → <a href="/fps/">fps deathmatch</a>.</p>' \
            + (boards(snap, me) if snap and snap["players"] else '<p class="lead">No fights yet.</p>')
    elif which == "brawl":
        body = '<p class="lead">Brawl, all time. Pause menu → Server Links → <a href="/brawl/">brawl</a>.</p>' \
            + (boards(snap, me) if snap and snap["players"] else '<p class="lead">No fights yet.</p>')
    elif which == "race":
        body = '<p class="lead">Racing, all time, by the server\'s clock. <b>time trial</b>: alone on the track. ' \
               '<b>race lap</b>: the best lap in a race. <b>race time</b>: a whole race. Pause menu → Server Links → ' \
               '<a href="/race/">racing</a>.</p>'
        body += (laps(snap, me) + boards(snap, me)) if snap and (snap["players"] or snap.get("tracks")) \
            else '<p class="lead">No laps yet.</p>'
    else:
        body = boards(snap, me) if snap else '<p class="lead">Season 0\'s numbers aren\'t in yet.</p>'
        body = '<p class="lead">Last year, as it ended. Walk through it any time: <a href="/season0/">season 0</a>.</p>' + body
    return f'<div class="stats"><h1 class="title">Stats</h1>{tabs}{body}</div>'
