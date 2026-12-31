"""Slash commands (owner, 2026-12-05): /online, /season, /stats [player], /map, /shops [item]. Replies are only shown to whoever
asked (ephemeral), so the channel stays clean. Data: RCON `list` on the smp, the arena and the Season 0 museum, and the
gateway's newest stats snapshots (GET /internal/summary, docker network, shared secret). Formatting is pure (tested)."""
from __future__ import annotations

import re

SITE = "https://play.smp.cuzzilla.fun:8443"
NONE_ON = "nobody"


def names_from_list(out: str | None) -> list[str] | None:
    """`There are 2 of a max of 20 players online: a, b` -> ["a", "b"]; None when the server didn't answer."""
    if not out:
        return None
    out = re.sub(r"§.", "", out)
    m = re.search(r"players online:\s*(.*)$", out.strip(), re.S)
    if m is None:
        return None
    # a side server's team suffix (the voice mark: a private-use glyph from the client's icon font) is not a name
    names = ("".join(c for c in n if not ("\ue000" <= c <= "\uf8ff")).strip() for n in m.group(1).split(","))
    return [n for n in names if n]


def online_text(smp_out: str | None, museum_out: str | None, kitpvp_out: str | None = None, fps_out: str | None = None,
                race_out: str | None = None, plots_out: str | None = None, brawl_out: str | None = None) -> str:
    from .voice import escape_md
    smp, museum, kitpvp = names_from_list(smp_out), names_from_list(museum_out), names_from_list(kitpvp_out)
    fps, race = names_from_list(fps_out), names_from_list(race_out)
    if smp is None:
        first = "the smp isn't answering right now"
    elif smp:
        first = f"**{len(smp)}** on the smp: " + ", ".join(escape_md(n) for n in sorted(smp, key=str.lower))
    else:
        first = "nobody on the smp right now"
    lines = [first]
    if kitpvp:
        lines.append(f"{len(kitpvp)} in the arena: " + ", ".join(escape_md(n) for n in sorted(kitpvp, key=str.lower)))
    if fps:
        lines.append(f"{len(fps)} in deathmatch: " + ", ".join(escape_md(n) for n in sorted(fps, key=str.lower)))
    if race:
        lines.append(f"{len(race)} racing: " + ", ".join(escape_md(n) for n in sorted(race, key=str.lower)))
    if plots := names_from_list(plots_out):
        lines.append(f"{len(plots)} building on the plots: " + ", ".join(escape_md(n) for n in sorted(plots, key=str.lower)))
    if brawl := names_from_list(brawl_out):
        lines.append(f"{len(brawl)} in Brawl: " + ", ".join(escape_md(n) for n in sorted(brawl, key=str.lower)))
    if museum:
        lines.append(f"{len(museum)} in season 0: " + ", ".join(escape_md(n) for n in sorted(museum, key=str.lower)))
    return "\n".join(lines)


def season_text(summary: dict | None) -> str:
    snap = (summary or {}).get("smp")
    if not snap:
        return "no season numbers yet"
    day, length = snap.get("day", 0), snap.get("length", 0)
    if day <= 0:
        return "the season hasn't started yet · last year's world is open: " + SITE + "/season0/"
    if day > length:
        return f"the season is over ({length} days) · final numbers: {SITE}/stats"
    return f"day **{day}** of {length} · {SITE}/stats"


def _fmt_minutes(m: int) -> str:
    h, mm = divmod(int(m), 60)
    return f"{h} h {mm:02d}" if h else f"{mm} min"


def stats_text(summary: dict | None, name: str | None) -> str:
    snap = (summary or {}).get("smp")
    if not snap or not snap.get("players"):
        return f"no stats yet · {SITE}/stats"
    if not name:
        top = sorted(snap["players"], key=lambda p: -p.get("playMinutes", 0))[:5]
        from .voice import escape_md
        rows = [f"{i}. {escape_md(str(p['name']))} · {_fmt_minutes(p.get('playMinutes', 0))}" for i, p in enumerate(top, 1)]
        return "most played:\n" + "\n".join(rows) + f"\nall of it: {SITE}/stats"
    from .voice import escape_md
    p = next((p for p in snap["players"] if isinstance(p, dict) and str(p.get("name", "")).lower() == name.lower()), None)
    if p is None:
        return f"no stats for {escape_md(name[:32])} (yet)"
    return (f"**{escape_md(str(p['name']))}** · {_fmt_minutes(p.get('playMinutes', 0))} played · {p.get('deaths', 0)} deaths · "
            f"{p.get('mobKills', 0)} mobs · {p.get('travelKm', 0):.1f} km · {p.get('diamonds', 0)} diamonds")


def player_choices(summary: dict | None, current: str, limit: int = 25) -> list[str]:
    """/stats player: autocomplete: names from the newest snapshot, prefix matches first, then the rest that contain it;
    most played first within each group (review BOT-15)."""
    players = [p for p in ((summary or {}).get("smp") or {}).get("players") or [] if isinstance(p, dict) and p.get("name")]
    players.sort(key=lambda p: -(p.get("playMinutes") or 0))
    cur = (current or "").strip().lower()
    names = [str(p["name"]) for p in players]
    first = [n for n in names if n.lower().startswith(cur)]
    rest = [n for n in names if cur and cur in n.lower() and n not in first]
    return (first + rest)[:limit]


def map_text() -> str:
    return (f"map: {SITE}/map/\nseason 0 (last year's world): {SITE}/season0/ · its map: {SITE}/season0-map/\n"
            f"stats: {SITE}/stats")


# ---- /shops (chest shops, docs/CHEST-SHOPS-PLAN.md § 3.7) ----------------------------------------------------------
# The snapshot's "shops" block (smp-polish StatsExport, cleaned again by the gateway) carries items, prices, a stock state
# and, only when the shop's owner chose "show location", a rough area. It never carries a player name, and neither does
# this text: a hidden shop is listed by item and price alone.
SHOPS_MAX_ROWS = 25
SHOPS_LIMIT = 1900          # Discord's 2000 minus room for the footer
_STATE_ORDER = {"open": 0, "low": 1, "sold out": 2, "paused": 3, "closed": 4}


def _shop_line(s: dict) -> str | None:
    from .voice import escape_md
    item, pay = str(s.get("item", "")).strip(), str(s.get("pay", "")).strip()
    count, price = s.get("count"), s.get("price")
    if not item or not pay or not isinstance(count, int) or not isinstance(price, int) or count < 1 or price < 1:
        return None
    kind = s.get("kind")
    if kind == "buy":
        what = f"buys {count} {escape_md(item)} for {price} {escape_md(pay)}"
    else:
        what = f"{count} {escape_md(item)} for {price} {escape_md(pay)}"
    state = s.get("state")
    tail = []
    if state in ("sold out", "paused", "closed"):
        tail.append(state if kind != "buy" or state != "sold out" else "full")
    elif isinstance(s.get("left"), int) and s["left"] > 0:
        tail.append(f"room for {s['left']}" if kind == "buy" else f"{s['left']} left")
    area = s.get("area")
    if isinstance(area, str) and area.strip():
        tail.append(escape_md(area.strip()))
    return "• " + what + "".join(" · " + t for t in tail)


def shops_text(summary: dict | None, query: str | None = None) -> str:
    """/shops [item]: every listed shop (the ones with stock first), optionally only those whose item or price item
    matches the query. No names ever: the export has none and nothing here adds one."""
    snap = (summary or {}).get("smp")
    if not snap:
        return "no shop list yet, try again in a minute"
    shops = [s for s in snap.get("shops") or [] if isinstance(s, dict)]
    q = (query or "").strip().lower()[:32]
    if q:
        shops = [s for s in shops if q in str(s.get("item", "")).lower() or q in str(s.get("pay", "")).lower()]
    shops.sort(key=lambda s: (_STATE_ORDER.get(s.get("state"), 5), str(s.get("item", "")).lower(),
                              s["price"] if isinstance(s.get("price"), int) else 0))
    lines = [ln for ln in (_shop_line(s) for s in shops) if ln]
    from .voice import escape_md
    if not lines:
        return (f"no shop sells or buys {escape_md(q)} right now" if q else "no shops yet") + \
            " · craft a Shop Sign (sign + gold ingot) to open one"
    head = f"**{len(lines)}** shop{'s' if len(lines) != 1 else ''}" + (f" with {escape_md(q)}" if q else "") + ":"
    out, used = [head], len(head)
    for i, ln in enumerate(lines):
        if i == SHOPS_MAX_ROWS or used + len(ln) + 1 > SHOPS_LIMIT:
            out.append(f"…and {len(lines) - i} more · /shops in game shows them all")
            break
        out.append(ln)
        used += len(ln) + 1
    return "\n".join(out)
