"""Web map (squaremap): players never shown, nether drawn from below the roof, branded title, no player command.

The Discord gate and CSP live in nginx (nginx/mc.conf, `location /map/`), which the local stack doesn't run: they are
checked on the homelab after deploy (DEPLOY.md). Here: squaremap itself, through its internal web server.
"""
import json
import time
import urllib.request

import yaml

from qol_fixtures import SMP

CFG = SMP / "smp" / "plugins" / "squaremap" / "config.yml"
NAMES = ("smptester", "smpalt", "smpthird")


def get(qol, path):
    url = f"http://127.0.0.1:{qol.stack.ports['map']}/{path.lstrip('/')}"
    with urllib.request.urlopen(url, timeout=10) as r:
        return r.status, r.read().decode("utf-8", "replace")


def test_config_keeps_players_off_the_map():
    c = yaml.safe_load(CFG.read_text())
    s, w = c["settings"], c["world-settings"]
    assert w["default"]["player-tracker"]["enabled"] is False
    for world in ("world", "world_nether", "world_the_end"):
        assert w.get(world, {}).get("player-tracker", {}).get("enabled", False) is False, world
    assert w["world_nether"]["map"]["iterate-up"] is True
    for test_plot in ("testworld", "testworld_nether", "testworld_the_end"):   # pre-season plot: never mapped
        assert w[test_plot]["map"]["enabled"] is False, test_plot
    assert s["update-checker"] is False and s["commands"]["main-command-aliases"] == []
    assert s["internal-webserver"]["port"] == 8080 and s["web-address"] == "https://play.smp.cuzzilla.fun:8443/map/"


def test_the_map_is_served_and_branded(qol):
    for n in NAMES:
        qol.player(n)
    deadline = time.time() + 60
    while True:
        try:
            status, html = get(qol, "/")
            break
        except OSError:
            assert time.time() < deadline, "squaremap's web server never came up"
            time.sleep(2)
    assert status == 200 and "<div id=\"map\">" in html
    status, settings = get(qol, "/tiles/settings.json")
    data = json.loads(settings)
    assert "smp.cuzzilla.fun map" in json.dumps(data), data.get("ui")
    worlds = {w["display_name"] for w in data["worlds"]}
    assert {"overworld", "nether", "the end"} <= worlds, worlds


def test_no_player_names_or_positions_anywhere(qol):
    for n in NAMES:
        qol.player(n)
    time.sleep(4)                                   # well past the 1 s player update interval
    bodies = []
    for path in ("/tiles/settings.json", "/tiles/players.json", "/tiles/qolworld/settings.json",
                 "/tiles/qolworld/markers.json"):
        try:
            bodies.append(get(qol, path)[1])
        except urllib.error.HTTPError as e:
            assert e.code == 404, (path, e.code)
    text = "\n".join(bodies)
    for n in NAMES:
        assert n not in text, f"{n} appears in the map data"
    players = json.loads(get(qol, "/tiles/players.json")[1]) if "players" in text else {"players": []}
    assert players.get("players", []) == [], players


def test_players_cannot_see_or_use_squaremap(qol):
    from qol_fixtures import chat_lines
    tree = set(qol.con.test("tree", "smpalt")["commands"])
    assert not ({"squaremap", "map"} & tree), tree
    # squaremap's own "confirm" subcommand has no permission: it only confirms an admin action a player can't start,
    # and the client never suggests it (the root isn't in the player's tree). Nothing else may show.
    assert set(qol.con.test("suggest", "smpalt", "squaremap|")["suggestions"]) <= {"confirm"}
    p = qol.player("smpalt")
    n = len(p.g.console)
    for cmd in ("/squaremap", "/squaremap link", "/squaremap hide smptester", "/squaremap:squaremap fullrender qolworld"):
        p.chat(cmd)
    time.sleep(1.5)
    lines = chat_lines(p.g, n)
    leaked = [l for l in lines if "squaremap" in l.lower() and "Unknown or incomplete" not in l and "<--[HERE]" not in l]
    assert not leaked, leaked
