"""Fast checks on shipped config files (no server): a YAML typo silently disables a whole file in Bukkit/Paper."""
import json
import re
import sys
from pathlib import Path

import pytest

import yaml

SMP = Path(__file__).resolve().parents[2]


# ---- what a /help page looks like in chat (skeptic 2026-12-22: "9 lines" in help.yml were 15-24 lines on screen)
# Vanilla's default font: advance in GUI pixels per character (measured from 26.3's ascii.png; the rest is 6, the
# symbols we use are listed). Chat is 320 px wide at the default width whatever the GUI scale, wraps at spaces, and
# shows 10 lines while closed (20 open).
_GLYPH = {2: "!',.:;i|·", 3: "`l", 4: ' "()*I[]t{}‹›', 5: "<>fk", 7: "@~", 8: "→✉▚"}
_WIDTH = {ch: w for w, chars in _GLYPH.items() for ch in chars}
CHAT_WIDTH, CLOSED_CHAT_LINES = 320, 10


def chat_px(text: str) -> int:
    return sum(_WIDTH.get(ch, 6) for ch in text)


def chat_wrap(text: str) -> list[str]:
    lines, cur = [], ""
    for word in text.split(" "):
        longer = word if not cur else cur + " " + word
        if not cur or chat_px(longer) <= CHAT_WIDTH:
            cur = longer
        else:
            lines.append(cur)
            cur = word
    return lines + [cur]


def _help_parts():
    d = yaml.safe_load((SMP / "smp" / "config" / "help.yml").read_text())
    cfg = yaml.safe_load((SMP / "smp" / "polish" / "src" / "main" / "resources" / "config.yml").read_text())
    return d, cfg


def _plain(template: str, **values) -> str:
    import re
    out = template
    for k, v in values.items():
        out = out.replace(f"<{k}>", v)
    return re.sub(r"</?[a-z]+>", "", out)


def race_live_text(line: str, live: bool, plots: bool | None = None, brawl: bool | None = None) -> str:
    """smp-polish core.race.Live.text: [[race:...]], [[plots:...]], [[brawl:...]], [[medals:...]] and [[duels:...]] parts of a help line only while that is open (on)."""
    import re
    on = {"race": live, "plots": live if plots is None else plots, "brawl": live if brawl is None else brawl, "medals": live, "duels": live}
    return re.sub(r"\[\[(race|plots|brawl|medals|duels):(.*?)]]", lambda m: m.group(2) if on[m.group(1)] else "", line)


def test_chat_wrap_matches_what_the_client_drew():
    """Calibration against screenshots of the real client (the first-join walkthrough): these lines wrapped exactly so."""
    assert chat_px("smptester joined the game") == 134
    line = "· /help social: warps, vault, mailbox, trades, pictures, screenshots, voice chat, radio"
    assert chat_wrap(line) == ["· /help social: warps, vault, mailbox, trades, pictures,", "screenshots, voice chat, radio"]
    assert len(chat_wrap("· /help devices: controllers and phones")) == 1


def test_every_help_page_fits_closed_chat_as_drawn():
    """Owner rule: a /help page fits closed chat. The old check counted the lines in help.yml (at most 9), but chat wraps
    at 320 px: those 9 lines were 15 to 24 lines on screen, so a player saw the bottom half of every page (skeptic
    2026-12-22). Now: header + every line as the client wraps it + the back line, at most 10, on every server."""
    cfg = yaml.safe_load((SMP / "smp" / "polish" / "src" / "main" / "resources" / "config.yml").read_text())
    m = cfg["messages"]
    for server in ("smp", "kitpvp", "museum", "fps", "race", "plots", "brawl"):
        topics = yaml.safe_load((SMP / server / "config" / "help.yml").read_text())["general-topics"]
        for name, page in topics.items():
            rendered = chat_wrap(_plain(m["help-topic-header"], topic=name.lower(), short=page["shortText"]))
            for live in (False, True):
                shown = list(rendered)
                for line in page["fullText"].strip().splitlines():
                    line = race_live_text(line, live).strip()
                    if line:
                        shown += chat_wrap(_plain(m["help-topic-line"], head=line, rest=""))
                shown += chat_wrap(_plain(m["help-back"]))
                assert len(shown) <= CLOSED_CHAT_LINES, f"{server} /help {name.lower()} is {len(shown)} lines on screen:\n" + "\n".join(shown)


def test_every_help_page_can_be_reached_by_clicking():
    """Pages were split to fit; nobody types page names. From /help (the index) every page is reachable through
    clickable "/help x: ..." lines, and every such line names a page that exists."""
    import re
    d = yaml.safe_load((SMP / "smp" / "config" / "help.yml").read_text())
    topics = {k.lower(): v for k, v in d["general-topics"].items()}
    seen, todo = set(), [c.lower() for c in d["index-topics"]["Default"]["commands"] if not c.startswith("/")]
    while todo:
        name = todo.pop()
        if name in seen:
            continue
        assert name in topics, f"/help {name} is linked but doesn't exist"
        seen.add(name)
        for line in topics[name]["fullText"].strip().splitlines():
            link = re.match(r"\s*/help ([a-z0-9]+):", line)
            if link:
                todo.append(link.group(1))
    assert seen == set(topics), f"no way to click to: {sorted(set(topics) - seen)}"
    for server in ("kitpvp", "museum", "fps", "race", "plots", "brawl"):
        t = yaml.safe_load((SMP / server / "config" / "help.yml").read_text())["general-topics"]
        for page in t.values():
            for link in re.findall(r"(?m)^\s*/help ([a-z0-9]+):", page["fullText"]):
                assert link.capitalize() in t, f"{server}: /help {link} is linked but doesn't exist"


def test_every_help_alias_names_a_page():
    d, cfg = _help_parts()
    for word, page in cfg["help"]["aliases"].items():
        assert page in d["general-topics"], f"help.aliases.{word} points to a page that doesn't exist: {page}"
        assert word == word.lower() and " " not in word, word


def test_the_features_page_fits_closed_chat():
    """/help features is where the welcome line sends every new player. It was 16 lines on screen: closed chat shows 10,
    so survival, lucky and building had scrolled away before anyone read them. Each entry is one chat line now."""
    d, cfg = _help_parts()
    m, page = cfg["messages"], d["general-topics"]["Features"]
    rendered = chat_wrap(_plain(m["help-topic-header"], topic="features", short=page["shortText"]))
    for line in page["fullText"].strip().splitlines():
        one = chat_wrap(_plain(m["help-topic-line"], head=line.strip(), rest=""))
        assert len(one) == 1, f"wraps in chat ({chat_px(one[0] + ' ' + one[1])} px of {CHAT_WIDTH}): {line}"
        rendered += one
    rendered += chat_wrap(_plain(m["help-back"]))
    assert len(rendered) <= CLOSED_CHAT_LINES, rendered


def test_the_help_index_ends_with_what_only_this_server_has():
    """/help is 16 lines on screen and closed chat shows the last 10: the pages (features, guns, combat) and our own
    commands must be in those, vanilla's /msg, /me, /teammsg can scroll off. (Features was the 3rd line: never seen.)"""
    d, cfg = _help_parts()
    m, idx = cfg["messages"], d["index-topics"]["Default"]
    rendered = chat_wrap(_plain(m["help-header"])) + chat_wrap(_plain(m["help-preamble"], line=idx["preamble"]))
    for e in idx["commands"]:
        topic = d["general-topics"].get(e)
        cmd, text = (f"/help {e.lower()}", topic["shortText"]) if topic else (e, cfg["help"]["descriptions"][e])
        one = chat_wrap(_plain(m["help-line"], cmd=cmd, text=text))
        assert len(one) == 1, f"an index line wraps: {one}"
        rendered += one
    seen = rendered[-CLOSED_CHAT_LINES:]
    for must in ("/help features", "/help guns", "/help combat", "/flair", "/stats", "/warp", "/vault", "/trade", "/image"):
        assert any(l.startswith(must + " ") for l in seen), f"{must} has scrolled out of closed chat: {seen}"
    assert seen[-1].startswith("/help features "), "the last line (the one everybody reads) is the way to everything else"


def test_help_yml_parses_and_advertises_every_feature():
    d = yaml.safe_load((SMP / "smp" / "config" / "help.yml").read_text())
    default = d["index-topics"]["Default"]
    pre = "\n".join(t["fullText"] for t in d["general-topics"].values())   # every topic (features index + its pages)
    for line in d["general-topics"]["Features"]["fullText"].strip().splitlines():
        assert line.startswith("/help ") and line.split(":")[0][6:].capitalize() in d["general-topics"], line
    # "a page fits closed chat" is measured on screen now: test_every_help_page_fits_closed_chat_as_drawn
    assert "Features" in default["commands"] and len(default["preamble"]) < 100, "keep the index on one page"
    for words in ("graves", "sneak while mining", "right-click grown crops", "empty slot sorts", "skip the night",
                  "sneaking next to crops", "too-expensive", "Mending + Infinity", "treasure", "/image", "voice chat", "map", "chunk loader", "signal drops"):
        assert words in pre, words
    assert {"/flair", "/stats", "/warp", "/vault", "/trade", "/image"} <= set(default["commands"])
    assert default["permission"] == "bukkit.command.help"
    # 1.8 combat (docs/COMBAT-PLAN.md): its own page on every game server
    assert "Combat" in default["commands"]
    for server in ("smp", "kitpvp", "museum"):
        topics = yaml.safe_load((SMP / server / "config" / "help.yml").read_text())["general-topics"]
        topic = topics["Combat"]
        assert topic["permission"] == topics["Tricks"]["permission"] == "bukkit.command.help"
        assert "/help tricks:" in topic["fullText"], "the second half of the page is one click away"
        both = topic["fullText"] + topics["Tricks"]["fullText"]          # one page on screen is 10 lines: it is two pages
        for words in ("no attack cooldown", "block", "shields", "1/2 heart every 4 s", "rod"):
            assert words in both, (server, words)


def test_plugin_configs_parse():
    for p in [SMP / "smp" / "polish" / "src" / "main" / "resources" / "config.yml",
              *SMP.glob("smp/plugins/**/*.yml"), *SMP.glob("smp/config/**/*.yml")]:
        yaml.safe_load(p.read_text())


# ---------------------------------------------------------------- Package F: seed protection
def test_seed_protection_is_wired_and_secret():
    import re
    import subprocess
    spigot = (SMP / "smp" / "config" / "spigot.yml").read_text()
    salts = {k: v for k, v in yaml.safe_load(spigot)["world-settings"]["default"].items() if k.startswith("seed-")}
    compose = (SMP / "docker-compose.yml").read_text()
    example = (SMP / ".env.example").read_text()
    ops = (SMP / "ops.sh").read_text()
    assert len(salts) >= 20
    for key, val in salts.items():
        assert key.startswith("seed-")
        var = re.fullmatch(r"\$\{(CFG_SEED_[A-Z]+)\}", str(val))
        assert var, f"{key} must come from the private .env, not a literal in the public repo: {val!r}"
        var = var.group(1)
        assert re.search(rf"(?m)^\s+{var}: \$\{{{var}:-\d+\}}$", compose), f"{var} not passed (with a default) to smp"
        assert f"\n{var}=\n" in example, f"{var} missing from .env.example (or has a value!)"
        assert var.removeprefix("CFG_SEED_") in ops.split("SEED_SALTS=")[1].split("\n")[0], f"ops.sh seeds misses {var}"
    paper = yaml.safe_load((SMP / "smp" / "config" / "config" / "paper-world-defaults.yml").read_text())
    assert paper["feature-seeds"]["generate-random-seeds-for-all"] is True
    assert "SEED: ${SMP_TEST_SEED:-${SMP_SEED:-}}" in compose and "\nSMP_SEED=\n" in example
    # nothing secret is tracked: no .env, no literal seed values in tracked config
    tracked = subprocess.run(["git", "ls-files"], cwd=SMP, capture_output=True, text=True, check=True).stdout.split()
    assert ".env" not in tracked


def test_ops_seeds_fills_only_empty_values_and_guards_the_season(tmp_path):
    """Run ./ops.sh seeds against a scratch copy (.env.example) and check what it writes."""
    import shutil
    import subprocess
    shutil.copy(SMP / "ops.sh", tmp_path / "ops.sh")
    shutil.copy(SMP / ".env.example", tmp_path / ".env")
    env = (tmp_path / ".env").read_text().replace("CFG_SEED_SLIME=\n", "CFG_SEED_SLIME=42\n")
    (tmp_path / ".env").write_text(env)
    out = subprocess.run(["bash", "ops.sh", "seeds"], cwd=tmp_path, capture_output=True, text=True)
    assert out.returncode == 0, out.stderr
    vals = dict(l.split("=", 1) for l in (tmp_path / ".env").read_text().splitlines() if l.startswith(("SMP_SEED=", "CFG_SEED_")))
    assert vals["CFG_SEED_SLIME"] == "42", "an existing value was overwritten"
    assert all(v.lstrip("-").isdigit() for v in vals.values()), vals
    assert len({v for k, v in vals.items() if k != "CFG_SEED_SLIME"}) == len(vals) - 1, "salts should all differ"
    first = (tmp_path / ".env").read_text()
    subprocess.run(["bash", "ops.sh", "seeds"], cwd=tmp_path, capture_output=True, text=True, check=True)
    assert (tmp_path / ".env").read_text() == first, "re-running changed the secrets"
    # the season phase refuses without them (fails before touching docker)
    (tmp_path / ".env").write_text(first.replace(f"CFG_SEED_VILLAGE={vals['CFG_SEED_VILLAGE']}", "CFG_SEED_VILLAGE="))
    out = subprocess.run(["bash", "ops.sh", "phase", "season"], cwd=tmp_path, capture_output=True, text=True)
    assert out.returncode != 0 and "ops.sh seeds" in (out.stdout + out.stderr)


def test_anti_lag_tuning_is_present():
    paper = yaml.safe_load((SMP / "smp" / "config" / "config" / "paper-world-defaults.yml").read_text())
    assert paper["misc"]["redstone-implementation"] == "ALTERNATE_CURRENT"
    assert paper["environment"]["optimize-explosions"] is True
    assert paper["chunks"]["entity-per-chunk-save-limit"]["arrow"] > 0
    spigot = yaml.safe_load((SMP / "smp" / "config" / "spigot.yml").read_text())
    assert spigot["world-settings"]["default"]["merge-radius"]["item"] >= 1
    polish = yaml.safe_load((SMP / "smp" / "polish" / "src" / "main" / "resources" / "config.yml").read_text())
    assert polish["season-guard"]["enabled"] and polish["lag-watch"]["enabled"]
    # the season guard must stay far looser than the creative test plot's
    assert polish["season-guard"]["redstone"]["score-per-second"] > polish["test-guard"]["redstone"]["score-per-second"]



def test_monster_limit_is_vanillas():
    """DECISIONS § Monsters per player (owner 2026-12-28): 70 like normal Minecraft, and written out."""
    paper = yaml.safe_load((SMP / "smp" / "config" / "config" / "paper-world-defaults.yml").read_text())
    assert paper["entities"]["spawning"]["spawn-limits"]["monster"] == 70


def test_dynamic_view_distance_is_shipped_sane():
    """docs/VIEW-DISTANCE-PLAN.md: per-player view distance on the smp only, floor <= normal <= ceiling, and the smp's
    server.properties value (used before smp-polish sets a player, or if it is off) is the normal one."""
    v = yaml.safe_load((SMP / "smp" / "polish" / "src" / "main" / "resources" / "config.yml").read_text())["view-distance"]
    assert v["enabled"] == "auto"
    assert 2 <= v["floor"] <= v["normal"] <= v["ceiling"] <= 32
    assert v["up-ms"] < v["down-ms"] < v["hard-ms"] and v["boost-ms"] <= v["up-ms"], "hysteresis band"
    assert v["up-seconds"] > v["down-seconds"], "down fast, up slow"
    env = yaml.safe_load((SMP / "docker-compose.yml").read_text())["services"]["smp"]["environment"]
    assert int(env["VIEW_DISTANCE"]) == v["normal"]
    for side in ("kitpvp", "museum"):                  # the side servers keep their fixed value (auto = off there)
        d = yaml.safe_load((SMP / side / "polish.yml").read_text()) or {}
        assert str((d.get("view-distance") or {}).get("enabled", "auto")) in ("auto", "False", "false")

def test_world_download_is_behind_the_login():
    conf = (SMP / "nginx" / "mc.conf").read_text()
    block = conf.split("location /download/ {", 1)[1].split("\n    }", 1)[0]
    assert "auth_request /_auth;" in block and "autoindex off;" in block
    assert "/var/www/mc/download" in (SMP / "deploy" / "homelab-root.sh").read_text()
    ops = (SMP / "ops.sh").read_text()
    assert "cmd_archive()" in ops and "save-off" in ops and "museum)" in ops


def test_map_sync_maps_the_season_world_but_never_the_test_plot(tmp_path):
    """./ops.sh map-sync on a scratch data dir: squaremap keys worlds by dimension on 26.x, so the phase decides."""
    import shutil
    import subprocess
    shutil.copy(SMP / "ops.sh", tmp_path / "ops.sh")
    live = tmp_path / "data" / "smp" / "plugins" / "squaremap"
    (live / "web" / "tiles" / "minecraft_overworld").mkdir(parents=True)
    cfg = yaml.safe_load((SMP / "smp" / "plugins" / "squaremap" / "config.yml").read_text())
    cfg["world-settings"]["testworld"] = {"map": {"enabled": False}}       # what squaremap leaves behind
    (live / "config.yml").write_text(yaml.safe_dump(cfg))
    for level, want in (("testworld", False), ("world", True)):
        (tmp_path / ".env").write_text(f"SMP_DATA_DIR={tmp_path / 'data'}\nSMP_LEVEL={level}\n")
        r = subprocess.run(["bash", "ops.sh", "map-sync"], cwd=tmp_path, capture_output=True, text=True)
        assert r.returncode == 0, r.stderr
        ws = yaml.safe_load((live / "config.yml").read_text())["world-settings"]
        assert all(ws[k]["map"]["enabled"] is want for k in ("minecraft:overworld", "minecraft:the_nether", "minecraft:the_end"))
        assert "testworld" not in ws and ws["minecraft:the_nether"]["map"]["iterate-up"] is True
    assert not (live / "web" / "tiles" / "minecraft_overworld").exists(), "the test plot's tiles must go at the season"


def test_season_phase_is_hard(tmp_path):
    """./ops.sh phase season (and test) with a fake docker: .env gets hard, and the running world is set to hard too."""
    import shutil
    import subprocess
    shutil.copy(SMP / "ops.sh", tmp_path / "ops.sh")
    shutil.copy(SMP / ".env.example", tmp_path / ".env")
    subprocess.run(["bash", "ops.sh", "seeds"], cwd=tmp_path, capture_output=True, text=True, check=True)
    bin_ = tmp_path / "bin"
    bin_.mkdir()
    (bin_ / "docker").write_text('#!/bin/sh\necho "$*" >> "$DOCKER_LOG"\ncase "$*" in *" logs "*) echo "Done (1.0s)!";; esac\n')
    (bin_ / "docker").chmod(0o755)
    log = tmp_path / "docker.log"
    env = dict(__import__("os").environ, PATH=f"{bin_}:{__import__('os').environ['PATH']}", DOCKER_LOG=str(log))
    r = subprocess.run(["bash", "ops.sh", "phase", "season"], cwd=tmp_path, capture_output=True, text=True, env=env)
    assert r.returncode == 0, r.stdout + r.stderr
    assert "SMP_DIFFICULTY=hard" in (tmp_path / ".env").read_text().splitlines()
    assert "rcon-cli difficulty hard" in log.read_text(), log.read_text()
    assert "SMP_TEST_SEED=" in (tmp_path / ".env").read_text().splitlines(), "the season uses the secret seed"
    r = subprocess.run(["bash", "ops.sh", "phase", "test"], cwd=tmp_path, capture_output=True, text=True, env=env)
    assert r.returncode == 0, r.stdout + r.stderr
    lines = (tmp_path / ".env").read_text().splitlines()
    assert any(l.startswith("SMP_TEST_SEED=") and l.split("=", 1)[1].strip('"') for l in lines), "the test plot's own seed"
    # owner 12-22: everything testable on the test plot. /gamemode survival there must feel like the season (frag damage
    # is zero in peaceful), and a lucky block's trap mobs and TNT must work (players still can't make either: TestGuard)
    assert "SMP_DIFFICULTY=hard" in lines, "the test plot is hard like the season"
    test_log = log.read_text()
    assert test_log.count("rcon-cli difficulty hard") == 2, test_log
    assert "rcon-cli gamerule tnt_explodes true" in test_log and "tnt_explodes false" not in test_log, test_log
    assert "rcon-cli gamerule advance_time true" in test_log, "night comes on the test plot (thermal sights, sleeping)"


# ---------------------------------------------------------------- KitPvP arena (docs/KITPVP-PLAN.md)
def test_kitpvp_server_is_wired_like_season0_and_never_generates():
    import re
    compose = yaml.safe_load((SMP / "docker-compose.yml").read_text())
    k = compose["services"]["kitpvp"]
    env = k["environment"]
    assert env["LEVEL"] == "kitpvp" and env["MODE"] == "adventure" and env["FORCE_GAMEMODE"] == "true"
    assert env["ONLINE_MODE"] == "FALSE" and env["SPAWN_MONSTERS"] == "false"
    assert "ports" not in k, "only Velocity talks to it"
    assert "kitpvp" not in compose["services"]["velocity"].get("depends_on", []), \
        "starting it before ./ops.sh kitpvp-install would generate a fresh world"
    assert any("kitpvp/polish.yml:/private/polish.yml" in v for v in k["volumes"])
    assert yaml.safe_load((SMP / "kitpvp" / "polish.yml").read_text())["kitpvp"]["server"] is True
    toml = (SMP / "velocity" / "velocity.toml").read_text()
    assert 'kitpvp = "kitpvp:25565"' in toml and '"kitpvp.arena" = ["kitpvp"]' in toml
    assert re.search(r'try = \[[^\]]*\]', toml).group(0) == 'try = ["smp", "limbo"]', "nobody lands in the arena by default"
    nginx = (SMP / "nginx" / "mc.conf").read_text()
    for loc in ("location /kitpvp/ {", "location = /connect/kitpvp {"):
        assert loc in nginx, loc
    page = nginx[nginx.index("location /kitpvp/ {"):]
    assert page.index("auth_request /_auth_side;") < page.index("}"), "the arena page is behind the login like /game/"
    ops = (SMP / "ops.sh").read_text()
    assert "cmd_kitpvp_install() { arena_install kitpvp" in ops and 'season0_void.py "$work/$name"' in ops
    assert ops.index('season0_void.py "$work/$name"') < ops.index('"forceload add $part"'), \
        "void generators BEFORE the arena chunks are loaded"


# ---------------------------------------------------------------- FPS deathmatch (docs/GUNS-PLAN.md)
def test_fps_server_is_wired_like_kitpvp():
    import re
    compose = yaml.safe_load((SMP / "docker-compose.yml").read_text())
    k = compose["services"]["fps"]
    env = k["environment"]
    assert env["LEVEL"] == "fps" and env["MODE"] == "adventure" and env["FORCE_GAMEMODE"] == "true"
    assert env["ONLINE_MODE"] == "FALSE" and env["SPAWN_MONSTERS"] == "false"
    assert env["RCON_PASSWORD"].startswith("${RCON_PASSWORD_FPS"), "its own RCON password"
    assert "ports" not in k, "only Velocity talks to it"
    assert "fps" not in compose["services"]["velocity"].get("depends_on", [])
    assert any("fps/polish.yml:/private/polish.yml" in v for v in k["volumes"])
    priv = yaml.safe_load((SMP / "fps" / "polish.yml").read_text())
    assert priv["fps"]["server"] is True and priv["guns"]["enabled"] is True and priv["voice"]["server"] == "fps"
    toml = (SMP / "velocity" / "velocity.toml").read_text()
    assert 'fps = "fps:25565"' in toml and '"fps.arena" = ["fps"]' in toml
    assert re.search(r'try = \[[^\]]*\]', toml).group(0) == 'try = ["smp", "limbo"]'
    nginx = (SMP / "nginx" / "mc.conf").read_text()
    for loc in ("location /fps/ {", "location = /connect/fps {"):
        assert loc in nginx, loc
    page = nginx[nginx.index("location /fps/ {"):]
    assert page.index("auth_request /_auth_side;") < page.index("}"), "the deathmatch page is behind the login like /game/"
    ops = (SMP / "ops.sh").read_text()
    assert "cmd_fps_install() { arena_install fps" in ops and "fps-install) shift; cmd_fps_install" in ops
    assert "FPS_EVENT_SECRET" in ops and "RCON_PASSWORD_FPS" in ops, "./ops.sh secrets makes its own"


def test_every_player_server_has_the_tab_list():
    """The owner's rule of 12-23: the same tab menu on every server. A server players are on is one that runs our plugin; racing opened
    without the tab list (found 12-29), so a new server is measured here by itself, not by a list of names."""
    services = yaml.safe_load((SMP / "docker-compose.yml").read_text())["services"]
    servers = {n: s for n, s in services.items() if any(str(v).split(":")[0] in ("./smp/plugins", "./smp/plugins/smp-polish.jar")
                                                          for v in s.get("volumes", []))}
    assert {"smp", "museum", "kitpvp", "fps", "race", "plots", "brawl"} <= set(servers), sorted(servers)
    pins = {n: {m.split(":")[0]: m for m in str(s["environment"].get("MODRINTH_PROJECTS", "")).split()} for n, s in servers.items()}
    for name, s in servers.items():
        for plugin in ("tab-was-taken", "placeholderapi"):
            assert pins[name].get(plugin) and pins[name][plugin] == pins["smp"][plugin], f"{name}: {plugin} missing or another version"
        # the one shared config (the smp mounts the whole plugins folder)
        assert any(v in ("./smp/plugins:/plugins:ro", "./smp/plugins/TAB:/plugins/TAB:ro") for v in s["volumes"]), f"{name}: no TAB config"
    labels = yaml.safe_load((SMP / "smp/polish/src/main/resources/config.yml").read_text())["tab"]["network"]["labels"]
    assert set(servers) <= set(labels), "a name for each in the network line"


def test_race_server_is_wired_like_fps():
    """The racing server (docs/RACING-PLAN.md): its own Paper like the deathmatch, a flat void world, cars on (race cars
    only), routed by Velocity's forced host race.track from /connect/race, behind the login like every game page."""
    import re
    compose = yaml.safe_load((SMP / "docker-compose.yml").read_text())
    k = compose["services"]["race"]
    env = k["environment"]
    assert env["LEVEL"] == "race" and env["MODE"] == "adventure" and env["FORCE_GAMEMODE"] == "true"
    assert env["ONLINE_MODE"] == "FALSE" and env["SPAWN_MONSTERS"] == "false" and env["SPAWN_ANIMALS"] == "false"
    assert env["PVP"] == "false" and env["LEVEL_TYPE"] == "minecraft:flat"
    void = json.loads(env["GENERATOR_SETTINGS"])
    assert [l["block"] for l in void["layers"]] == ["minecraft:air"] and void["biome"] == "minecraft:the_void"
    assert env["RCON_PASSWORD"].startswith("${RCON_PASSWORD_RACE"), "its own RCON password"
    assert env["SMP_CARS_GEOMETRY"] == "/cars/cars-geometry.json" and env["SMP_RACE_TRACKS"] == "/tracks"
    assert "ports" not in k, "only Velocity talks to it"
    assert "race" not in compose["services"]["velocity"].get("depends_on", [])
    vols = k["volumes"]
    assert any("race/polish.yml:/private/polish.yml:ro" in v for v in vols)
    # the drift maps ship in race/tracks and stay shut without this (12-29: the racing release went live without it)
    assert yaml.safe_load((SMP / "race/polish.yml").read_text())["race"]["drift-trial"] is True
    assert any(v.startswith("./race/tracks:/tracks:ro") for v in vols)
    geo = next(v for v in vols if v.endswith(":/cars/cars-geometry.json:ro"))
    assert geo.startswith("./smp/private/"), "the private geometry stays in the gitignored dir, read-only"
    assert env["SMP_RACE_SHARED"] == "/smp-private/polish.yml" and "./smp/private/polish.yml:/smp-private/polish.yml:ro" in vols
    priv = yaml.safe_load((SMP / "race" / "polish.yml").read_text())
    assert priv["race"]["server"] is True and priv["cars"]["enabled"] is True and priv["voice"]["server"] == "race"
    assert priv["qol"]["worlds"] == [] and priv["guns"]["enabled"] is False
    toml = (SMP / "velocity" / "velocity.toml").read_text()
    assert 'race = "race:25565"' in toml and '"race.track" = ["race"]' in toml
    assert re.search(r'try = \[[^\]]*\]', toml).group(0) == 'try = ["smp", "limbo"]'
    nginx = (SMP / "nginx" / "mc.conf").read_text()
    for loc in ("location /race/ {", "location = /connect/race {", "location = /race { return 301 /race/; }"):
        assert loc in nginx, loc
    page = nginx[nginx.index("location /race/ {"):]
    assert page.index("auth_request /_auth_race;") < page.index("}"), "the racing page is behind the login like /game/"
    ops = (SMP / "ops.sh").read_text()
    assert "RACE_EVENT_SECRET" in ops and "RCON_PASSWORD_RACE" in ops, "./ops.sh secrets makes its own"
    assert "smp museum kitpvp fps race plots brawl; do docker compose exec" in ops, "a ban kicks them off the race server too"
    guard = (SMP / "client" / "smp-guard.js").read_text()
    assert "season0|kitpvp|fps|race|plots|brawl)" in guard, "the /race/ page connects to /connect/race"
    assert "game|kitpvp|fps|race|plots|brawl|season0" in guard, "a Server Link to /race/ switches in this tab"
    assert "\\/race" in (SMP / "client" / "smp-voice.js").read_text(), "voice from the /race/ page"
    links = yaml.safe_load((SMP / "smp" / "polish" / "src" / "main" / "resources" / "config.yml").read_text())["server-links"]
    assert [(l["url"], l["live"]) for l in links if l["label"] == "racing"] == [("https://play.smp.cuzzilla.fun:8443/race/", "race")]
    t = yaml.safe_load((SMP / "race" / "config" / "help.yml").read_text())
    assert "Racing" in t["general-topics"] and "Racing" in t["index-topics"]["Default"]["commands"]
    assert "Immersive Vehicles by DonBruce64 and Mr_Mulle" in t["general-topics"]["Driving"]["fullText"], "the credit"
    assert (SMP / "race" / "config" / "config" / "paper-global.yml").read_text().count("${CFG_FORWARDING_SECRET}") == 1


def test_env_placeholders_are_only_filled_in_synced_configs():
    """itzg fills ${CFG_*} in place over all of /data by default, player-written plugin data included. Every server that
    uses placeholders must interpolate only the files it syncs from /config, and every placeholder must live there."""
    import re
    compose = yaml.safe_load((SMP / "docker-compose.yml").read_text())
    users = {name: svc for name, svc in compose["services"].items()
             if str((svc.get("environment") or {}).get("REPLACE_ENV_VARIABLES", "")).upper() == "TRUE"}
    assert {"smp", "museum", "kitpvp", "fps", "race", "plots", "brawl"} <= set(users)
    for name, svc in users.items():
        env = svc["environment"]
        assert str(env.get("REPLACE_ENV_IN_PLACE")).upper() == "FALSE", name
        assert str(env.get("REPLACE_ENV_DURING_SYNC")).upper() == "TRUE", name
    config_dirs = {SMP / v.split(":")[0].removeprefix("./") for svc in users.values()
                   for v in svc.get("volumes", []) if isinstance(v, str) and v.split(":")[1:2] == ["/config"]}
    tracked = [p for p in SMP.rglob("*") if p.is_file() and p.suffix in (".yml", ".yaml", ".properties", ".json", ".toml", ".txt")
               and not {"node_modules", ".git", "build", "test", ".gradle", "private", ".claude"} & set(p.relative_to(SMP).parts)]
    for p in tracked:
        for line in p.read_text(errors="ignore").splitlines():
            if re.search(r"\$\{CFG_\w+\}", line) and not line.lstrip().startswith("#"):
                assert any(d in p.parents for d in config_dirs), f"{p} uses a placeholder outside a synced /config dir"


def test_ops_seeds_rotate_replaces_salts_but_keeps_the_world_seed(tmp_path):
    import shutil
    import subprocess
    shutil.copy(SMP / "ops.sh", tmp_path / "ops.sh")
    shutil.copy(SMP / ".env.example", tmp_path / ".env")
    subprocess.run(["bash", "ops.sh", "seeds"], cwd=tmp_path, capture_output=True, text=True, check=True)
    read = lambda: dict(l.split("=", 1) for l in (tmp_path / ".env").read_text().splitlines()
                        if l.startswith(("SMP_SEED=", "CFG_SEED_")))
    before = read()
    out = subprocess.run(["bash", "ops.sh", "seeds", "--rotate"], cwd=tmp_path, capture_output=True, text=True)
    assert out.returncode == 0, out.stderr
    after = read()
    assert after["SMP_SEED"] == before["SMP_SEED"], "the world seed must not change"
    salts = [k for k in before if k.startswith("CFG_SEED_")]
    assert salts and all(after[k] != before[k] and after[k].isdigit() for k in salts)


def _ops_scratch(tmp_path):
    """ops.sh in a scratch dir with a fake `docker` that only logs its arguments."""
    import shutil
    shutil.copy(SMP / "ops.sh", tmp_path / "ops.sh")
    shutil.copy(SMP / ".env.example", tmp_path / ".env")
    bin_ = tmp_path / "bin"
    bin_.mkdir()
    (bin_ / "docker").write_text('#!/bin/sh\necho "$*" >> "$DOCKER_LOG"\n')
    (bin_ / "docker").chmod(0o755)
    import os
    return {**os.environ, "PATH": f"{bin_}:{os.environ['PATH']}", "DOCKER_LOG": str(tmp_path / "docker.log")}


def test_ops_restore_swaps_the_world_keeps_the_old_one_and_the_jars(tmp_path):
    import subprocess
    import tarfile
    env = _ops_scratch(tmp_path)
    live = tmp_path / "data" / "smp"
    (live / "world").mkdir(parents=True)
    (live / "world" / "level.dat").write_text("griefed")
    (live / "plugins").mkdir()
    (live / "plugins" / "SmpPolish.jar").write_text("jar")
    (live / "paper-26.3.jar").write_text("paper")
    src = tmp_path / "src"
    (src / "world").mkdir(parents=True)
    (src / "world" / "level.dat").write_text("good")
    (src / "plugins").mkdir()
    backup = tmp_path / "world-20270101-000000.tar.gz"
    with tarfile.open(backup, "w:gz") as t:
        t.add(src, arcname=".")
    out = subprocess.run(["bash", "ops.sh", "restore", str(backup)], cwd=tmp_path, env=env, input="no\n",
                         capture_output=True, text=True)
    assert out.returncode != 0 and (live / "world" / "level.dat").read_text() == "griefed", "ran without a yes"
    out = subprocess.run(["bash", "ops.sh", "restore", str(backup), "--yes"], cwd=tmp_path, env=env,
                         capture_output=True, text=True)
    assert out.returncode == 0, out.stdout + out.stderr
    assert (live / "world" / "level.dat").read_text() == "good"
    assert (live / "plugins" / "SmpPolish.jar").read_text() == "jar" and (live / "paper-26.3.jar").is_file()
    aside = list((tmp_path / "data").glob("smp.before-restore-*"))
    assert len(aside) == 1 and (aside[0] / "world" / "level.dat").read_text() == "griefed"
    calls = (tmp_path / "docker.log").read_text().splitlines()
    assert calls.index("compose stop backup smp") < calls.index("compose up -d smp backup"), calls


def test_ops_restore_refuses_a_damaged_backup(tmp_path):
    import subprocess
    env = _ops_scratch(tmp_path)
    bad = tmp_path / "world-x.tar.gz"
    bad.write_bytes(b"\x1f\x8b\x08\x00truncated")
    out = subprocess.run(["bash", "ops.sh", "restore", str(bad), "--yes"], cwd=tmp_path, env=env,
                         capture_output=True, text=True)
    assert out.returncode != 0 and "damaged" in out.stdout + out.stderr
    assert not (tmp_path / "docker.log").exists(), "touched docker for a damaged backup"


def test_everything_that_runs_is_pinned():
    """Owner, 2026-12-06: nothing floats. Images by digest, Paper/Velocity builds, Modrinth versions, the limbo jar by
    hash, Python deps by constraints file (tools/versions.py shows what's newer)."""
    import re
    d = yaml.safe_load((SMP / "docker-compose.yml").read_text())
    for name, svc in d["services"].items():
        if "image" in svc:
            assert "@sha256:" in svc["image"], f"{name} image not pinned by digest"
        env = svc.get("environment") or {}
        if svc.get("image", "").startswith("itzg/minecraft-server"):
            assert str(env.get("PAPER_BUILD", "")).startswith("${PAPER_BUILD:-"), f"{name}: no Paper build pin"
            for proj in str(env.get("MODRINTH_PROJECTS", "")).split():
                assert ":" in proj, f"{name}: Modrinth project {proj} has no version"
    vel = d["services"]["velocity"]["environment"]
    assert "latest" not in vel["VELOCITY_VERSION"] and "VELOCITY_BUILD_ID" in vel
    limbo = (SMP / "limbo" / "Dockerfile").read_text()
    assert re.search(r"NANOLIMBO_SHA256=[0-9a-f]{64}", limbo) and "sha256sum -c" in limbo
    for svc in ("gateway", "bot"):
        df = (SMP / svc / "Dockerfile").read_text()
        assert re.search(r"FROM python:\d+\.\d+\.\d+-slim", df) and "-c constraints.txt" in df, svc
        assert all("==" in l for l in (SMP / svc / "constraints.txt").read_text().splitlines()
                   if l.strip() and not l.startswith("#")), svc


def test_services_dont_get_secrets_they_never_read():
    d = yaml.safe_load((SMP / "docker-compose.yml").read_text())
    gw, bot = d["services"]["gateway"]["environment"], d["services"]["bot"]["environment"]
    for env in (gw, bot):
        assert env["SMP_SEED"] == "" and all(env[f"CFG_SEED_{k}"] == "" for k in ("VILLAGE", "SLIME", "ANCIENTCITY"))
    assert gw["RCON_PASSWORD"] == ""
    # review REG-13: the side servers' RCON passwords are their own, made by ./ops.sh secrets
    svc = d["services"]
    assert svc["smp"]["environment"]["RCON_PASSWORD"] == "${RCON_PASSWORD}"
    for side in ("museum", "kitpvp", "fps", "race", "plots", "brawl"):
        assert svc[side]["environment"]["RCON_PASSWORD"].startswith(f"${{RCON_PASSWORD_{side.upper()}:-"), side
        assert f"RCON_PASSWORD_{side.upper()}" in (SMP / "ops.sh").read_text().split("cmd_secrets()", 1)[1].split("}", 1)[0]
    assert bot["SESSION_SECRET"] == "" and bot["DISCORD_CLIENT_SECRET"] == ""


def test_side_servers_have_their_own_internal_secret():
    """Only the smp's smp-polish (and launch.py) hold BOT_EVENT_SECRET (bot events, incl. @everyone announcements).
    The side servers reach the bot with their own secrets, which it takes for chat + owner notes only (owner
    2026-12-10: the chat bridge in kitpvp; bot/tests: test_side_servers_chat_is_tagged_and_they_can_post_nothing_else)."""
    d = yaml.safe_load((SMP / "docker-compose.yml").read_text())
    env = {n: d["services"][n]["environment"] for n in ("smp", "museum", "kitpvp")}
    assert env["smp"]["SMP_BOT_SECRET"] == "${BOT_EVENT_SECRET:-}"
    assert env["museum"]["SMP_BOT_SECRET"] == "${MUSEUM_EVENT_SECRET:-}"
    assert env["kitpvp"]["SMP_BOT_SECRET"] == "${KITPVP_EVENT_SECRET:-}"
    assert env["museum"]["SMP_BOT_URL"] == env["kitpvp"]["SMP_BOT_URL"] == "http://bot:8090"
    for side in ("fps", "race", "plots", "brawl"):
        e = d["services"][side]["environment"]
        assert e["SMP_BOT_SECRET"] == f"${{{side.upper()}_EVENT_SECRET:-}}" and e["SMP_BOT_URL"] == "http://bot:8090", side
        assert f"{side.upper()}_EVENT_SECRET" not in d["services"]["bot"]["environment"], side
    bot = d["services"]["bot"]["environment"]
    assert "MUSEUM_EVENT_SECRET" not in bot and "KITPVP_EVENT_SECRET" not in bot, "the bot needs them (from .env)"
    assert bot.get("BOT_EVENT_SECRET") is None, "the bot's own secret comes from .env, never blanked"
    ex = (SMP / ".env.example").read_text()
    assert "MUSEUM_EVENT_SECRET=" in ex and "KITPVP_EVENT_SECRET=" in ex
    assert "FPS_EVENT_SECRET=" in ex and "RACE_EVENT_SECRET=" in ex and "RCON_PASSWORD_RACE=" in ex


def test_nginx_hardening():
    conf = (SMP / "nginx" / "mc.conf").read_text()
    assert "ssl_reject_handshake on;" in conf and "default_server" in conf, "unknown host names must get nothing"
    assert "server_tokens off;" in conf
    assert "https://$host" not in conf, "redirects must not echo the Host header"
    s0 = conf.split("location /season0-map/ {", 1)[1].split("\n    }", 1)[0]
    assert "Content-Security-Policy" in s0 and "auth_request /_auth;" in s0 and "Referrer-Policy" in s0
    assert "location = /season0-map/tiles/players.json {" in conf, "Season 0's map must not list players either"
    for side in ("/season0/", "/kitpvp/", "/fps/", "/race/", "/plots/", "/brawl/"):
        assert f"location {side}objects/ {{" in conf, f"{side} re-downloads the build every visit"
    auth = conf.split("location = /_auth {", 1)[1].split("}", 1)[0]
    assert "proxy_http_version 1.1;" in auth
    # every location that sets its own headers repeats Referrer-Policy (add_header isn't inherited once a block has one)
    for block in conf.split("location ")[1:]:
        body = block.split("\n    }", 1)[0]
        if "Strict-Transport-Security" in body:
            assert "Referrer-Policy" in body, block.split("{", 1)[0]


def _ops_env(tmp_path, docker_fail=""):
    """_ops_scratch + a fake crontab (file-backed) and a docker that can fail for commands containing docker_fail."""
    env = _ops_scratch(tmp_path)
    b = tmp_path / "bin"
    (b / "docker").write_text('#!/bin/sh\necho "$*" >> "$DOCKER_LOG"\n'
                              'case "$*" in *"$DOCKER_FAIL"*) [ -n "$DOCKER_FAIL" ] && exit 1;; esac\nexit 0\n')
    (b / "crontab").write_text('#!/bin/sh\nf="$CRONTAB_FILE"\n'
                               'if [ "$1" = "-l" ]; then [ -n "$CRONTAB_BROKEN" ] && { echo "crontab: cannot connect" >&2; exit 2; }\n'
                               '  [ -f "$f" ] || { echo "no crontab for test" >&2; exit 1; }; cat "$f"; exit 0; fi\n'
                               'if [ "$1" = "-" ]; then cat > "$f"; exit 0; fi\nexit 3\n')
    (b / "crontab").chmod(0o755)
    env.update(DOCKER_FAIL=docker_fail, CRONTAB_FILE=str(tmp_path / "crontab.txt"))
    return env


def test_ops_wipe_backs_up_first_honours_quoted_paths_and_matches_launch(tmp_path):
    import subprocess
    env = _ops_env(tmp_path)
    data = tmp_path / "real data"
    for d in ("world", "world_nether", "world_the_end", "dimensions", "plugins/SmpPolish"):
        (data / "smp" / d).mkdir(parents=True)
    pd = data / "smp" / "plugins" / "SmpPolish"
    for f in ("loaders.yml", "elevators.yml", "drops.yml", "vaults.yml", "data.yml"):
        (pd / f).write_text(f)
    with open(tmp_path / ".env", "a") as f:
        f.write(f'SMP_DATA_DIR="{data}"\n')                  # quoted, as compose allows
    out = subprocess.run(["bash", "ops.sh", "wipe"], cwd=tmp_path, env=env, input="wipe\n", capture_output=True, text=True)
    assert out.returncode == 0, out.stdout + out.stderr
    left = sorted(p.name for p in (data / "smp").iterdir())
    assert left == ["plugins"], left
    # review REG-3: block-keyed plugin state is set aside with the world, the rest stays
    kept = sorted(p.name for p in pd.iterdir() if p.is_file())
    assert kept == ["data.yml", "vaults.yml"], kept
    arch = [p for p in pd.iterdir() if p.is_dir() and p.name.startswith("wiped-")]
    assert len(arch) == 1 and sorted(p.name for p in arch[0].iterdir()) == ["drops.yml", "elevators.yml", "loaders.yml"]
    assert "set aside" in out.stdout
    calls = (tmp_path / "docker.log").read_text().splitlines()
    assert calls.index("compose exec -T backup backup now") < calls.index("compose stop smp")
    import re
    ops_list = re.search(r'^WORLD_DIRS="([^"]+)"', (SMP / "ops.sh").read_text(), re.M).group(1).split()
    launch = (SMP / "tools" / "launch.py").read_text()
    assert ops_list == list(eval(re.search(r"^WORLD_DIRS = (\(.*\))", launch, re.M).group(1))), "wipe lists differ"
    files = re.search(r'^WORLD_FILES="([^"]+)"', (SMP / "ops.sh").read_text(), re.M).group(1).split()
    test_data = eval(re.search(r"^TEST_DATA = (\[.*?\])", launch, re.M | re.S).group(1))
    assert set(files) <= set(test_data), "ops wipe sets aside a file the launch keeps"


def test_ops_wipe_deletes_nothing_when_the_backup_fails(tmp_path):
    import subprocess
    env = _ops_env(tmp_path, docker_fail="backup now")
    (tmp_path / "data" / "smp" / "world").mkdir(parents=True)
    out = subprocess.run(["bash", "ops.sh", "wipe"], cwd=tmp_path, env=env, input="wipe\n", capture_output=True, text=True)
    assert out.returncode != 0 and (tmp_path / "data" / "smp" / "world").is_dir()


def test_ops_setenv_is_atomic_and_refuses_newlines(tmp_path):
    import subprocess
    env = _ops_env(tmp_path)
    before = (tmp_path / ".env").read_text()
    out = subprocess.run(["bash", "ops.sh", "setenv", "GUILD_NAME", "a\nRCON_PASSWORD=x"], cwd=tmp_path, env=env,
                         capture_output=True, text=True)
    assert out.returncode != 0 and (tmp_path / ".env").read_text() == before, "a newline injected a key"
    subprocess.run(["bash", "ops.sh", "setenv", "GUILD_NAME", "the boys"], cwd=tmp_path, env=env, check=True)
    assert "GUILD_NAME=the boys\n" in (tmp_path / ".env").read_text()
    assert oct((tmp_path / ".env").stat().st_mode & 0o777) == "0o600" and not (tmp_path / ".env.tmp").exists()


def test_ops_crontab_edits_never_wipe_and_survive_being_the_only_line(tmp_path):
    import subprocess
    env = _ops_env(tmp_path)
    cron = tmp_path / "crontab.txt"
    cron.write_text("0 1 * * * echo mine\n*/5 * * * * cd x && ./ops.sh watchdog-cron # smp.cuzzilla.fun watchdog\n")
    out = subprocess.run(["bash", "ops.sh", "watchdog-unschedule"], cwd=tmp_path, env=env, capture_output=True, text=True)
    assert out.returncode == 0 and "unscheduled" in out.stdout and cron.read_text().strip() == "0 1 * * * echo mine"
    cron.write_text("*/5 * * * * x # smp.cuzzilla.fun watchdog\n")        # our line is the only one
    out = subprocess.run(["bash", "ops.sh", "watchdog-unschedule"], cwd=tmp_path, env=env, capture_output=True, text=True)
    assert out.returncode == 0 and "unscheduled" in out.stdout
    cron.write_text("0 1 * * * echo mine\n")
    out = subprocess.run(["bash", "ops.sh", "watchdog-unschedule"], cwd=tmp_path, env={**env, "CRONTAB_BROKEN": "1"},
                         capture_output=True, text=True)
    assert out.returncode != 0 and cron.read_text() == "0 1 * * * echo mine\n", "a failing crontab -l wiped the crontab"


def test_ops_logs_defaults_to_the_core_services(tmp_path):
    import subprocess
    env = _ops_env(tmp_path)
    subprocess.run(["bash", "ops.sh", "logs"], cwd=tmp_path, env=env, check=True, capture_output=True)
    assert (tmp_path / "docker.log").read_text().splitlines()[-1] == "compose logs -f --tail=100 gateway velocity smp limbo"


def test_logs_with_ips_are_bounded(tmp_path):
    import os
    import subprocess
    import time
    d = yaml.safe_load((SMP / "docker-compose.yml").read_text())
    for name, svc in d["services"].items():
        opts = (svc.get("logging") or {}).get("options") or {}
        assert opts.get("max-size") and opts.get("max-file"), f"{name}: unbounded container log"
    env = _ops_env(tmp_path)
    logs = tmp_path / "data" / "velocity" / "logs"
    logs.mkdir(parents=True)
    old, new, live = logs / "2026-11-01-1.log.gz", logs / "2026-12-05-1.log.gz", logs / "latest.log"
    for f in (old, new, live):
        f.write_text("x")
    t = time.time() - 20 * 86400
    os.utime(old, (t, t))
    subprocess.run(["bash", "ops.sh", "prune-logs"], cwd=tmp_path, env=env, check=True)
    assert not old.exists() and new.exists() and live.exists()


def test_env_example_documents_every_compose_variable():
    import re
    used = {n for n in re.findall(r"\$\{([A-Z0-9_]+)", (SMP / "docker-compose.yml").read_text()) if not n.endswith("_")}  # ${CFG_*} in comments
    documented = set(re.findall(r"(?m)^#?\s?([A-Z0-9_]+)=", (SMP / ".env.example").read_text()))
    assert not sorted(used - documented), sorted(used - documented)


def test_gateway_backups_are_checked_inside_the_gateway_image(tmp_path):
    """Gateway backups are 0600 and owned by the gateway's user, so the host's python can't open them (the weekly
    restore drill failed that way): ops.sh checks them in the gateway image, the same user that wrote them."""
    import os
    import re
    import shutil
    import subprocess
    ops = (SMP / "ops.sh").read_text()
    assert not re.search(r"^\s*python3 -c \"import sqlite3", ops, re.M), "gateway backups checked by the host's python"
    shutil.copy(SMP / "ops.sh", tmp_path / "ops.sh")
    shutil.copy(SMP / ".env.example", tmp_path / ".env")
    backup = tmp_path / "gateway-x.db"
    backup.write_bytes(b"x")
    backup.chmod(0)                                     # unreadable for this user, like the real copies for the host
    bin_ = tmp_path / "bin"
    bin_.mkdir()
    (bin_ / "docker").write_text('#!/bin/sh\necho "$*" >> "$DOCKER_LOG"\ncase "$*" in *"/check.db"*) echo 3;; esac\n')
    (bin_ / "docker").chmod(0o755)
    log = tmp_path / "docker.log"
    env = dict(os.environ, PATH=f"{bin_}:{os.environ['PATH']}", DOCKER_LOG=str(log))
    r = subprocess.run(["bash", "ops.sh", "restore-gateway", str(backup)], cwd=tmp_path, capture_output=True,
                       text=True, env=env, input="no\n")
    assert "3 player(s) in the backup" in r.stdout, r.stdout + r.stderr
    assert "aborted" in r.stdout + r.stderr, "nothing may happen without the yes"
    calls = log.read_text()
    assert f"run --rm --no-deps -T -v {backup}:/check.db:ro --entrypoint python gateway" in calls, calls
    assert "stop gateway" not in calls


@pytest.mark.parametrize("flag", ["F_NO_MAP", "F_NEAR_NAMES"])
def test_only_brawl_takes_the_minimap_away_and_keeps_near_names_small(flag):
    """The switch is a feature bit the server gives; the client reads the same bit, and nobody but Brawl gives it."""
    polish = SMP / "smp/polish/src/main/java/fun/cuzzilla/smp/polish"
    client = SMP / "client/overlay/target_teavm_263/src/main/java/net/minecraft/client/web/smp"
    bit = re.compile(flag + r" = 1 << (\d+)")
    assert bit.search((polish / "QolNet.java").read_text())[1] == bit.search((client / "SmpQolNet.java").read_text())[1]
    assert [f.name for f in sorted(polish.rglob("*.java")) if "QolNet." + flag in f.read_text()] == ["BrawlView.java"]
    start = (polish / "Brawl.java").read_text()
    assert start.index("if (!active()) return;") < start.index("new BrawlView("), "made on the Brawl server only"


def test_the_minimap_cannot_be_esp():
    """Owner 2026-12-10: "make sure players can't use the minimap as ESP". The minimap (and what it draws on: its own
    texture + your own waypoints) must never look at entities or below the surface: no entity/player lists, no
    block reads other than the top of a column (WORLD_SURFACE) and the water under a water top."""
    import re

    def java_code(text):   # comments and string contents out: only code is checked (identifiers, not prose)
        text = re.sub(r"/\*.*?\*/", " ", text, flags=re.S)
        text = re.sub(r'"(?:\\.|[^"\\])*"', '""', text)
        return re.sub(r"//[^\n]*", "", text)

    def uses(code, word):  # an identifier (or a qualified name / call) as a whole token
        return re.search(r"(?<!\w)" + re.escape(word) + r"(?!\w)", code) is not None

    src = (SMP / "client/overlay/target_teavm_263/src/main/java/net/minecraft/client/web/smp/SmpMinimap.java").read_text()
    code = java_code(src)
    for banned in ("Entity", "LivingEntity", "Mob", "AbstractClientPlayer", "Player", "entitiesForRendering",
                   "getEntities", "players", "getPlayers", "getPlayerList", "MOTION_BLOCKING", "OCEAN_FLOOR",
                   "WORLD_SURFACE_WG"):
        assert not uses(code, banned), f"the minimap must not use {banned} (ESP; the e2e check: qol/test_client_mods.py)"
    assert not re.search(r"\w*Entit(y|ies)\w*", code), "an entity type or call in the minimap (ESP)"
    assert code.count("Heightmap.Types.WORLD_SURFACE") >= 2, "columns come from the surface heightmap only"
    # the only downward look: the water depth loop, which stops at the first block that isn't fluid
    assert code.count("getBlockState(") == 2, "a new block read in the minimap: is it under the surface?"
    assert "getFluidState().isEmpty()" in code
    # the world map (J) remembers columns through SmpMinimap.packed only: no block reads or entities of its own
    for name in ("SmpWorldMap", "SmpMapScreen"):
        src = (SMP / f"client/overlay/target_teavm_263/src/main/java/net/minecraft/client/web/smp/{name}.java").read_text()
        code = "\n".join(l for l in src.splitlines() if not l.strip().startswith(("*", "/*", "//")))
        for banned in ("Entity", "entities", "players()", "getPlayers", "AbstractClientPlayer", "Mob", "getPlayerList",
                       "getBlockState", "getFluidState", "MOTION_BLOCKING", "OCEAN_FLOOR", "WORLD_SURFACE_WG", "getChunk("):
            assert banned not in code, f"{name} must not use {banned} (ESP)"
    # friends' heads are the one exception, and the server's: the class that draws them only knows what it was sent
    src = (SMP / "client/overlay/target_teavm_263/src/main/java/net/minecraft/client/web/smp/SmpFriends.java").read_text()
    code = java_code(re.sub(r"(?m)^import .*$", "", src))
    for banned in ("Entity", "AbstractClientPlayer", "RemotePlayer", "Player", "entitiesForRendering", "getEntities", "getEntity",
                   "players", "getPlayers", "getPlayerByUUID", "getOnlinePlayers"):
        assert not uses(code, banned), f"SmpFriends must not use {banned}: it draws only positions the server sent (ESP)"
    assert "SmpMinimap.packed(" in (SMP / "client/overlay/target_teavm_263/src/main/java/net/minecraft/client/web/smp/SmpWorldMap.java").read_text()


def test_inlined_scripts_lose_their_comments_and_stay_valid(tmp_path):
    """/game/'s view-source shows the inlined scripts: no notes for us in there (review 2026-12-13), and stripping must
    never break them (strings with //, regex literals)."""
    import shutil
    import subprocess
    import sys
    sys.path.insert(0, str(SMP / "client"))
    import apply_smp
    assert apply_smp.strip_js_comments('var a = "http://x"; // note\nvar r = /\\/\\//g; /* b */ var c = a / 2 / 1;') == \
        'var a = "http://x";\nvar r = /\\/\\//g;   var c = a / 2 / 1;'
    node = shutil.which("node")
    for name in ("smp-tv-player.js", "smp-guard.js", "smp-voice.js", "smp-touch.js", "smp-perf.js", "smp-signal.js", "smp-crash.js", "smp-menu.js", "smp-sound.js"):
        out = apply_smp.strip_js_comments((SMP / "client" / name).read_text())
        assert "finale" not in out.lower() and "owner 20" not in out, name
        if node:
            f = tmp_path / name
            f.write_text(out)
            r = subprocess.run([node, "--check", str(f)], capture_output=True, text=True)
            assert r.returncode == 0, (name, r.stderr)


def test_voice_tag_font_matches_the_hud_badge_grids():
    """The mic beside name tags (font smp:voice, client/icons) is generated from SmpVoiceHud's grids: regenerating it
    must change nothing, so the in-world icon and the HUD badge never drift apart."""
    import runpy
    from PIL import Image
    icons = SMP / "client" / "icons"
    png, font = icons / "assets/smp/textures/font/voice_tags.png", icons / "assets/smp/font/voice.json"

    def look():
        # the picture, not the file: the same pixels can compress to other bytes on another machine (red on GitHub only)
        with Image.open(png) as im:
            return im.mode, im.size, im.tobytes(), font.read_bytes()
    committed, before = {f: f.read_bytes() for f in (png, font)}, look()
    try:
        runpy.run_path(str(icons / "make_voice_tags.py"), run_name="__main__")
        same = look() == before
    finally:
        for f, data in committed.items():
            f.write_bytes(data)     # the check never leaves a changed file behind
    assert same, "run client/icons/make_voice_tags.py and commit"


def test_the_embedded_icon_pack_fits_javas_string_limit(tmp_path):
    """The icon pack is base64 inside a class: a constant over 65,535 bytes doesn't compile (it did grow past it, 2026-12-26)."""
    import base64
    import importlib.util
    import re
    spec = importlib.util.spec_from_file_location("apply_smp", SMP / "client" / "apply_smp.py")
    mod = importlib.util.module_from_spec(spec)
    spec.loader.exec_module(mod)
    out = tmp_path / "target_teavm_263/src/main/java/net/minecraft/client/web/smp/SmpIconsPack.java"
    out.parent.mkdir(parents=True)
    mod.write_icons_class(tmp_path)
    text = out.read_text()
    pieces = ["".join(re.findall(r'\+ "([^"]*)"', part)) for part in text.split("DATA = {")[1].split("};")[0].split('""\n')[1:]]
    assert max(map(len, pieces)) < 65535 and base64.b64decode("".join(pieces)) == mod.icons_zip()


def test_inventory_button_sprites_match_their_generator():
    """smp:inv/* (SmpInvBar) comes from make_inv_buttons.py: regenerating it changes no pixel, and every button has its states."""
    import runpy
    from PIL import Image
    icons = SMP / "client" / "icons"
    out = icons / "assets/smp/textures/gui/sprites/inv"
    files = sorted(out.glob("*.png")) + [icons / "preview-inv.png"]
    want = {f"{n}_{s}.png" for n in ("sort", "quick", "rotate", "spread", "clear") for s in ("on", "hover", "off")} | {"trash_on.png", "trash_hover.png"}
    assert {f.name for f in out.glob("*.png")} == want

    def look():
        shown = {}
        for f in files:
            with Image.open(f) as im:
                shown[f.name] = (im.mode, im.size, im.tobytes())
        return shown
    committed, before = {f: f.read_bytes() for f in files}, look()
    try:
        runpy.run_path(str(icons / "make_inv_buttons.py"), run_name="__main__")
        same = look() == before
    finally:
        for f, data in committed.items():
            f.write_bytes(data)
    assert same, "run client/icons/make_inv_buttons.py and commit"


def test_schematic_ghosts_never_glow_through_walls():
    """A glowing entity's outline is drawn through every block: wrong-block ghosts must be plain, depth-tested blocks
    (owner 2026-12-13, review COVL-6), and the guide works in slices, never the whole box in one frame (REV-012)."""
    src = (SMP / "client" / "overlay" / "target_teavm_263" / "src" / "main" / "java" / "net" / "minecraft" / "client" / "web"
           / "smp" / "SmpSchematics.java").read_text()
    code = "\n".join(l.split("//")[0] for l in src.splitlines())
    assert "Glowing" not in code and "setGlowingTag" not in code and "glow_color" not in code
    assert "STAINED_GLASS.pick(net.minecraft.world.item.DyeColor.RED)" in code and "BUDGET" in code and "SPAWN_CAP" in code


def test_ci_runs_every_fast_suite_of_test_all():
    """Review TEST-10: CI is a hand-written copy of tools/test-all.sh's fast part; a suite added to one must be in both."""
    allsh = (SMP / "tools" / "test-all.sh").read_text()
    ci = yaml.safe_load((SMP / ".github" / "workflows" / "tests.yml").read_text())
    steps = [s for job in ci["jobs"].values() for s in job["steps"]]
    workdirs = {s.get("working-directory") for s in steps}
    for d in ("gateway", "bot", "client/test", "teaser", "heartbeat", "smp/polish", "velocity-return"):
        assert f" {d} " in allsh.replace("\n", " ") or d in allsh, f"test-all.sh lost {d}"
        assert d in workdirs, f"CI has no step for {d}"
    fast = "test_configs.py test_side_servers.py test_watchdog.py test_launch.py"
    assert fast in allsh and any(fast in (s.get("run") or "") for s in steps), "the ops-tools files differ"
    later = [s for job in ci["jobs"].values() for s in job["steps"][2:]]
    assert all("cancelled" in str(s.get("if", "")) for s in later if "name" in s), "a failing step must not hide the next"


def test_nginx_upload_limits_cover_the_gateway_caps():
    """Review TEST-12: if a gateway cap grows past nginx's body limit, nginx answers 413 with its own unbranded page."""
    import re
    conf = (SMP / "nginx" / "mc.conf").read_text()

    def nginx_limit(location):
        block = conf.split(f"location = {location} {{", 1)[1].split("}", 1)[0]
        n, unit = re.search(r"client_max_body_size (\d+)([km]?);", block).groups()
        return int(n) * {"": 1, "k": 1024, "m": 1024 * 1024}[unit]

    def cap(module, name):
        src = (SMP / "gateway" / "smpgate" / module).read_text()
        return eval(re.search(rf"^{name} = ([0-9 *]+)", src, re.M).group(1))   # simple products like 16 * 1024 * 1024

    overhead = 256 * 1024                                                        # multipart framing + the caption
    assert nginx_limit("/gallery/upload") >= cap("gallery.py", "MAX_BYTES") + overhead
    assert nginx_limit("/schematics/upload") >= cap("schematics.py", "MAX_UPLOAD") + overhead


def test_backups_skip_the_regenerable_map_tiles():
    """Review OPS-7: every 6 h, gzip over already-compressed PNGs that ./ops.sh map-render rebuilds anyway."""
    compose = yaml.safe_load((SMP / "docker-compose.yml").read_text())
    excludes = compose["services"]["backup"]["environment"]["EXCLUDES"].split(",")
    assert "plugins/squaremap/web/tiles" in excludes and "*.jar" in excludes


def test_every_setting_the_code_reads_is_in_env_example():
    """Review OPS-9 / CLAUDE.md "keep .env.example in sync": an operator-facing env var the gateway, bot or tools read
    is listed (commented is fine); the rest are compose-internal and named here on purpose."""
    import re
    read = set()
    for d in ("gateway/smpgate", "bot/smpbot", "tools"):
        for f in (SMP / d).rglob("*.py"):
            read |= set(re.findall(r'(?:environ\.get|getenv|env\.get|environ\[|env\()\(?\s*"([A-Z][A-Z0-9_]+)"', f.read_text()))
    example = set(re.findall(r"(?m)^#? ?([A-Z][A-Z0-9_]+)=", (SMP / ".env.example").read_text()))
    internal = {"BACKUP_DIR", "DB_PATH", "BIND_HOST", "BIND_PORT", "GAME_PATH", "FORWARD_HOST", "MUSEUM_HOST", "KITPVP_HOST", "FPS_HOST", "RACE_HOST",
                    "PLOTS_HOST", "PLOTS_SERVER", "PLOTS_PORT", "PLOTS_BELL",
                    "BRAWL_HOST", "BRAWL_SERVER", "BRAWL_PORT", "BRAWL_BELL",
                "DISCORD_API_BASE", "BOT_PORT", "BOT_STATE_PATH", "RCON_HOST", "RCON_PORT", "GATEWAY_DB", "BOT_URL",
                "VELOCITY_HOST", "VELOCITY_PORT", "PROXY_PROTOCOL", "SMP_OPENS_AT", "SMP_LEVEL", "SMP_OPS",
                "SMP_DATA_DIR", "SMP_BACKUP_DIR", "RACE_SERVER", "RACE_PORT",
                "SSH_ORIGINAL_COMMAND"}                            # (sshd sets it: what the other side asked for, tools/race_gate.py)
    missing = sorted(read - example - internal)
    assert not missing, f"read by the code but not in .env.example (or the internal list): {missing}"



def duplicate_families(patch_edits, new_families) -> list[str]:
    """Class families named more than once in apply_smp's lists (each entry starts again from upstream's patch)."""
    import collections
    seen = collections.Counter(f for f, _ in patch_edits)
    fresh = collections.Counter(new_families)
    return sorted([f for f, n in seen.items() if n > 1] + [f for f, n in fresh.items() if n > 1])


def test_apply_smp_patches_each_class_family_once():
    """The trap in client/apply_smp.py (hit during the 12-21 engine switch): PATCH_EDITS is a list of (family, edits).
    Two entries for one family (say two LevelRenderer blocks added by two features) have overwritten each other: one
    feature's hooks were silently gone, with a green build. One entry per family; put both features' edits in it."""
    import sys
    sys.path.insert(0, str(SMP / "client"))
    import apply_smp
    assert duplicate_families(apply_smp.PATCH_EDITS, apply_smp.NEW_FAMILIES) == []
    # ... and the check itself sees a duplicate (a second entry, or one family listed twice as new)
    twice = apply_smp.PATCH_EDITS + [(apply_smp.PATCH_EDITS[0][0], [])]
    assert duplicate_families(twice, apply_smp.NEW_FAMILIES) == [apply_smp.PATCH_EDITS[0][0]]
    assert duplicate_families(apply_smp.PATCH_EDITS, apply_smp.NEW_FAMILIES + apply_smp.NEW_FAMILIES[:1]) == apply_smp.NEW_FAMILIES[:1]
    # a family's twin outputs are told apart by the edit's third item, never by a second entry
    for family, edits in apply_smp.PATCH_EDITS:
        for e in edits:
            assert len(e) in (2, 3) and (len(e) == 2 or e[2].endswith("/")), (family, e[0][:60])


def test_every_server_dialog_closes_with_escape():
    """The client leaves out vanilla's warning button, the only way out of a dialog that can't be closed. (After a click
    that waits for an answer the client has its own Back, after 5 s: qol/test_dialogs.py.)"""
    import re
    seen = 0
    for f in sorted((SMP / "smp").rglob("src/main/java/**/*.java")):
        src = f.read_text(encoding="utf-8")
        for m in re.finditer(r"DialogBase\.(builder|create)\(", src):
            seen += 1
            chain = src[m.start():src.index(";", m.start())]
            assert m[1] == "builder" and ".canCloseWithEscape(true)" in chain, f"{f.name}: {chain[:200]}"
    assert seen >= 9, f"only {seen} dialogs found: does this still look in the right place?"
    for f in (SMP / "smp").rglob("*.json"):
        assert "can_close_with_escape" not in f.read_text(encoding="utf-8", errors="ignore"), f


def test_apply_smp_refuses_a_tree_it_already_edited(tmp_path, monkeypatch):
    """Review COVL-12: a second apply_smp run on the same tree must stop at once with the "already has SMP edits" message,
    not double the first edit and die later on an anchor (which reads like an upstream change)."""
    import sys
    import pytest
    sys.path.insert(0, str(SMP / "client"))
    import apply_smp
    f = tmp_path / apply_smp.EDITS[0][0]
    f.parent.mkdir(parents=True)
    f.write_text("x" + apply_smp.EDITS[0][2])                 # what the first edit leaves behind
    assert apply_smp.RERUN_MARKER in apply_smp.EDITS[0][2]
    monkeypatch.setattr(sys, "argv", ["apply_smp.py", str(tmp_path)])
    with pytest.raises(SystemExit) as e:
        apply_smp.main()
    assert "already has SMP edits" in str(e.value.code)


def test_every_gun_sound_exists_in_the_pack_silenced_too():
    """sound-3p names a pack sound event, and Guns.hearShot swaps _shoot_3p for _silence_3p under a silencer: both must
    exist, or others hear nothing. The pack zip is a local build input (gitignored), so CI skips this."""
    import json
    import zipfile
    import pytest
    pack = SMP / "client" / "guns" / "smp-guns.zip"
    if not pack.exists():
        pytest.skip("no gun pack built here (tools/guns_pack.py)")
    with zipfile.ZipFile(pack) as z:
        events = set(json.loads(z.read("assets/smpguns/sounds.json")))
    res = SMP / "smp" / "polish" / "src" / "main" / "resources"
    guns = yaml.safe_load((res / "config.yml").read_text())["guns"]["list"]
    allow = yaml.safe_load((res / "attachments.yml").read_text())["allow"]
    takes_silencer = 0
    for gun, spec in guns.items():
        snd = spec.get("sound-3p", "").removeprefix("smpguns:")
        assert snd in events, (gun, snd)
        if any("silencer" in a for a in allow.get(gun, [])):      # kar98 / db_short take none (and have no such sound)
            takes_silencer += 1
            assert snd.replace("_shoot_3p", "_silence_3p") in events, (gun, "no silenced 3p sound")
    assert takes_silencer >= 20, takes_silencer


def test_the_client_and_the_server_load_a_gun_with_the_same_rules():
    """ReloadPlan (which rounds go in when) exists twice, because the client predicts what the server decides: the two
    files differ in their package line only. And every gun has its action timings (gun-actions.yml)."""
    twins = [SMP / "smp/polish/src/main/java/fun/cuzzilla/smp/polish/core/ReloadPlan.java",
             SMP / "client/overlay/target_teavm_263/src/main/java/net/minecraft/client/web/smp/ReloadPlan.java"]
    a, b = ([l for l in f.read_text().splitlines() if not l.startswith("package ")] for f in twins)
    assert a == b
    res = SMP / "smp/polish/src/main/resources"
    guns = set(yaml.safe_load((res / "config.yml").read_text())["guns"]["list"])
    assert set(yaml.safe_load((res / "gun-actions.yml").read_text())["guns"]) == guns


def test_every_reload_makes_a_sound():
    """Some TaCZ animations name sounds its release never shipped (aa12 / mk14 / ump45 / uzi reloaded in silence, owner
    2026-12-15). tools/guns_pack.py aliases them to a similar gun's sound of the same kind (meta.json sound_alias):
    every reload animation of every gun must end up with at least one playable sound. Local pack only (CI skips)."""
    import json
    import sys
    import zipfile
    import pytest
    pack = SMP / "client" / "guns" / "smp-guns.zip"
    if not pack.exists():
        pytest.skip("no gun pack built here (tools/guns_pack.py)")
    sys.path.insert(0, str(SMP / "tools"))
    import guns_pack
    with zipfile.ZipFile(pack) as z:
        events = set(json.loads(z.read("assets/smpguns/sounds.json")))
        meta = json.loads(z.read("assets/smpguns/meta.json"))
        roster = json.loads(z.read("assets/smpguns/roster.json"))
        for gun, tid in roster.items():
            alias = meta.get(tid, {}).get("sound_alias", {})
            by_anim = {}
            for anim, e in guns_pack.anim_sounds(z.read(f"assets/smpguns/anim/{tid}.json")):
                ok = e.removeprefix("tacz:") in events or e in alias
                by_anim[anim] = by_anim.get(anim, False) or ok
            for anim, ok in by_anim.items():
                if anim in ("reload_tactical", "reload_empty"):
                    assert ok, (gun, anim, "silent")


def test_guns_are_on_for_the_smp_and_fps_only():
    """Owner: guns in survival from day 1 (2026-12-14), on the fps deathmatch, never in the museum or the 1.8 arena."""
    res = SMP / "smp" / "polish" / "src" / "main" / "resources" / "config.yml"
    assert yaml.safe_load(res.read_text())["guns"]["enabled"] is True, "default (= the smp, whose polish.yml is private)"
    for side in ("museum", "kitpvp"):
        assert yaml.safe_load((SMP / side / "polish.yml").read_text())["guns"]["enabled"] is False, side
    assert yaml.safe_load((SMP / "fps" / "polish.yml").read_text())["guns"]["enabled"] is True


def test_anti_xray_hides_every_valuable(tmp_path=None):
    """PLAN.md § Verification 6 (anti-xray), the config half: engine mode 2 (fake ores everywhere), nobody exempt, every
    ore + loot block hidden in its dimension's stone. The in-game half (an x-ray pack sees fake ores) stays manual."""
    c = yaml.safe_load((SMP / "smp/config/config/paper-world-defaults.yml").read_text())["anticheat"]["anti-xray"]
    assert c["enabled"] is True and c["engine-mode"] == 2 and c["use-permission"] is False
    assert c["max-block-height"] >= 64
    hidden, repl = set(c["hidden-blocks"]), set(c["replacement-blocks"])
    for ore in ("diamond", "iron", "gold", "emerald", "lapis", "redstone", "copper", "coal"):
        assert {f"{ore}_ore", f"deepslate_{ore}_ore"} <= hidden, ore
    assert {"ancient_debris", "nether_gold_ore", "nether_quartz_ore", "chest", "spawner"} <= hidden
    assert {"stone", "deepslate", "netherrack"} <= repl
    assert "air" not in hidden, "air makes chunks heavier for the browser clients"


def test_the_lucky_help_page_shows_the_real_odds():
    """Owner 2026-12-21: a gamble, but honest: the odds players read in /help lucky are the shipped table's, by tier."""
    import re
    cfg = yaml.safe_load((SMP / "smp" / "polish" / "src" / "main" / "resources" / "config.yml").read_text())
    table = cfg["lucky-blocks"]["table"]
    tiers = {"common": ["metals", "food", "gadget", "sheep", "confetti", "dead-bush"], "uncommon": ["pearls", "discs", "guns", "cars"],
             "rare": ["books", "diamonds"], "epic": ["tool"], "jackpot": ["netherite", "totem", "loader"],
             "trap": ["coal", "zombies", "blind", "launch", "creeper", "lava", "cage", "pit", "tnt"]}
    assert sorted(sum(tiers.values(), [])) == sorted(table), "every outcome in exactly one tier"
    topics = yaml.safe_load((SMP / "smp" / "config" / "help.yml").read_text())["general-topics"]
    assert "/help odds:" in topics["Lucky"]["fullText"] and "/help traps:" in topics["Odds"]["fullText"], "one click each"
    page = topics["Odds"]["fullText"] + topics["Traps"]["fullText"]   # /help lucky → odds → traps (each fits closed chat)
    shown = {t: int(p) for t, p in re.findall(r"\b(common|uncommon|rare|epic|jackpot|trap) (\d+)%", page)}
    assert shown == {t: sum(table[o] for o in ids) for t, ids in tiers.items()}, shown
    assert "/help lucky" in yaml.safe_load((SMP / "smp" / "config" / "help.yml").read_text())["general-topics"]["Features"]["fullText"]


def test_help_says_what_a_confused_player_asked_for():
    """Walkthrough 2026-12-22 (skeptic sn): things a new player had no way to learn anywhere."""
    d, _ = _help_parts()
    page = lambda name: d["general-topics"][name]["fullText"]
    assert "needs voice chat on" in page("Voice"), "a radio is silent with voice chat off and nothing says why"
    assert "the grey tag before a name" in page("Servers"), "what [arena] / [deathmatch] / [season 0] in chat mean"
    assert "Z scope zoom or sight" in page("Guns"), "Z also switches between the sights of a two-sight scope"
    assert "TaCZ (Timeless and Classics Zero) by the TACZ Dev Team, CC BY-NC-ND 4.0" in page("Guns"), "the full credit line"


def test_every_static_file_is_behind_the_login_the_gun_pack_too():
    """The gun pack (TaCZ assets, private-use permission) is a static file of the build, /game/smp-packs/resourcepacks/
    smp-guns.zip, and the same file under /fps/, /kitpvp/ and /season0/. Every top-level nginx location that serves
    files from disk must ask the gateway first, and no exact or regex location may answer for a path under them."""
    import re
    conf = (SMP / "nginx" / "mc.conf").read_text()
    blocks = re.findall(r"\n    location ([^\n{]+?) \{[^\n}]*\n(.*?)\n    \}", conf, re.S)   # (one-line blocks serve no files)
    names = re.findall(r"^    location ([^\n{]+?) \{", conf, re.M)
    assert len(names) >= 25 and len(blocks) >= 18, "the config's top-level locations (4-space indent)"
    static = [(n, b) for n, b in blocks if re.search(r"^\s*(root|alias)\s", b, re.M)]
    assert {"/game/", "/fps/", "/race/", "/plots/", "= /plots/", "/brawl/", "= /brawl/", "/kitpvp/", "/season0/", "/download/"} <= {n for n, _ in static}, [n for n, _ in static]
    for name, body in static:
        head = body.split("location ", 1)[0]
        # /_auth_race is the same login check, asked as "race" (test_racing_stays_hidden_until_race_live)
        asked = {"/race/": "/_auth_race", "/kitpvp/": "/_auth_side", "/fps/": "/_auth_side", "/plots/": "/_auth_plots", "= /plots/": "/_auth_plots_page",
                 "/brawl/": "/_auth_brawl", "= /brawl/": "/_auth_brawl_page"}.get(name, "/_auth")
        assert f"auth_request {asked};" in head, \
            f"location {name} serves files without the login"
    for name in names:
        assert not name.startswith(("~", "^~")), f"a regex location ({name}) could answer before the guarded prefixes"
    pack = "/game/smp-packs/resourcepacks/smp-guns.zip"
    assert "= " + pack not in names
    best = max((n for n in names if not n.startswith(("=", "@")) and pack.startswith(n)), key=len)
    assert best == "/game/", best
    assert "smp-packs/resourcepacks" in (SMP / "client" / "post_stage.py").read_text(), "where the gun pack is staged"


def test_side_servers_deny_the_same_server_commands_as_ops_perms():
    """The smp denies Bukkit's and Paper's own commands through LuckPerms (`./ops.sh perms`); the servers without a
    permission plugin through smp-polish (SmpPolish.SERVER_COMMAND_NODES). One list: they must not drift."""
    import re
    ops = re.search(r"cmd_perms\(\) \{\n  local nodes=\((.*?)\)", (SMP / "ops.sh").read_text(), re.S).group(1).split()
    java = (SMP / "smp/polish/src/main/java/fun/cuzzilla/smp/polish/SmpPolish.java").read_text()
    block = java.split("SERVER_COMMAND_NODES = java.util.List.of(", 1)[1].split(");", 1)[0]
    ours = re.findall(r'"([^"]+)"', block)
    want = [n for n in ops if n.startswith(("bukkit.", "paper.")) or n == "spark"]
    assert sorted(ours) == sorted(want), sorted(set(ours) ^ set(want))


def test_the_deathmatch_has_the_help_page_its_welcome_points_to():
    """The short deathmatch welcome (every join after the first) says "/help deathmatch": the fps server had no help.yml,
    so /help there was an empty header (owner 12-22: full welcome once, one line after)."""
    cfg = yaml.safe_load((SMP / "smp" / "polish" / "src" / "main" / "resources" / "config.yml").read_text())
    import re
    pages = re.findall(r"/help ([a-z]+)", cfg["messages"]["fps-welcome-short"])
    assert pages, "the short welcome points to a /help page"
    t = yaml.safe_load((SMP / "fps" / "config" / "help.yml").read_text())
    for page in pages:
        assert page.capitalize() in t["general-topics"], f"/help {page} doesn't exist on the fps server"
    assert t["index-topics"]["Default"]["commands"], "the fps /help index lists its pages"


def test_racing_stays_hidden_until_race_live():
    """Coordinator rule: merging or deploying racing never shows friends a dead link. One operator switch, RACE_LIVE in
    .env (default 0), reaches everything outside the race server that points at it; off by default everywhere."""
    import re
    env_example = (SMP / ".env.example").read_text()
    assert re.search(r"(?m)^RACE_LIVE=0$", env_example), "off by default"
    compose = yaml.safe_load((SMP / "docker-compose.yml").read_text())["services"]
    for svc in ("smp", "museum", "kitpvp", "fps", "race", "velocity"):
        assert compose[svc]["environment"]["RACE_LIVE"] == "${RACE_LIVE:-0}", svc
    for svc in ("gateway", "bot"):
        assert compose[svc]["env_file"] in (".env", [".env"]), f"{svc} reads RACE_LIVE from .env"
    # the Server Link: left out unless live (smp-polish core.race.Live.links)
    links = yaml.safe_load((SMP / "smp" / "polish" / "src" / "main" / "resources" / "config.yml").read_text())["server-links"]
    assert [l["label"] for l in links if l.get("live") == "race"] == ["racing"]
    # the smp's /help: every racing word sits in a [[race:...]] part, so none shows while off
    help_smp = (SMP / "smp" / "config" / "help.yml").read_text()
    off = "\n".join(race_live_text(l, False) for l in help_smp.splitlines())
    on = "\n".join(race_live_text(l, True) for l in help_smp.splitlines())
    assert not re.search(r"(?i)\bracing\b|\[race\]", off), "a racing line on the smp's /help while it's shut"
    assert "racing" in on and "[race]" in on
    for side in ("kitpvp", "museum", "fps"):
        t = (SMP / side / "config" / "help.yml").read_text()
        assert not re.search(r"(?i)\bracing\b|\[race\]", race_live_text(t, False)), side
    # nginx: /race/ asks the gateway as "race"; a 403 (not live) shows the gateway's not-open-yet page
    nginx = (SMP / "nginx" / "mc.conf").read_text()
    auth = nginx[nginx.index("location = /_auth_race {"):]
    auth = auth[:auth.index("}")]
    assert "internal;" in auth and "proxy_pass http://smp_gateway/_auth;" in auth and "X-SMP-Area race;" in auth
    page = nginx[nginx.index("location /race/ {"):]
    page = page[:page.index("location /race/objects/")]
    assert "auth_request /_auth_race;" in page and "error_page 403 = @race_closed;" in page
    closed = nginx[nginx.index("location @race_closed {"):]
    block = closed[:closed.index("}")]
    # a named location can't proxy_pass with a URI part (nginx -t refuses it): rewrite, then a bare proxy_pass
    assert block.count("rewrite ^ /race-closed break;") == 1 and block.count("proxy_pass http://smp_gateway;") == 1
    readme = (SMP / "race" / "README.md").read_text()
    assert "RACE_LIVE" in readme and "Order:" in readme, "the switch and the go-live order are written down"


def test_the_tab_lists_network_line_uses_velocitys_server_names():
    """The tab list's network line (TabLines) keys its order and labels by Velocity's server names: the racing server is
    "race" there (labelled "racing"), and TabLines leaves it out of the line until RACE_LIVE."""
    import re
    servers = re.search(r"(?ms)^\[servers\]\n(.*?)^\[", (SMP / "velocity" / "velocity.toml").read_text()).group(1)
    names = set(re.findall(r'(?m)^(\w+) = "', servers))
    net = yaml.safe_load((SMP / "smp" / "polish" / "src" / "main" / "resources" / "config.yml").read_text())["tab"]["network"]
    assert set(net["order"]) <= names and set(net["labels"]) <= names, (net, names)
    assert net["labels"]["race"] == "racing"
    tab = (SMP / "smp" / "polish" / "src" / "main" / "java" / "fun" / "cuzzilla" / "smp" / "polish" / "TabLines.java").read_text()
    assert 'if (s.on("race.server")) return "race";' in tab
    assert 'if (!plugin.raceLive()) hidden.add("race");' in tab
    assert net["labels"]["plots"] == "plots"
    assert 'if (!plugin.plotsLive()) hidden.add("plots");' in tab
    assert net["labels"]["brawl"] == "brawl" and 'if (!plugin.brawlLive()) hidden.add("brawl");' in tab
    assert 'if (s.on("brawl.server")) return "brawl";' in tab

def test_the_racing_welcome_is_three_lines_and_points_to_real_pages():
    """Racing (docs/RACING-PLAN.md § Lobby): the first-join welcome is 3 lines on screen (pick a track, a car, R to
    reset), every later join one line; the /help pages they name exist on the race server."""
    import re
    cfg = yaml.safe_load((SMP / "smp" / "polish" / "src" / "main" / "resources" / "config.yml").read_text())
    m = cfg["messages"]
    shown = []
    for i, part in enumerate(m["race-welcome"].split("<newline>")):
        shown += chat_wrap(("[SMP] " if i == 0 else "") + _plain(part))   # the brand tag only before the first line
    assert len(shown) == 3, shown
    assert len(chat_wrap("[SMP] " + _plain(m["race-welcome-short"]))) == 1
    t = yaml.safe_load((SMP / "race" / "config" / "help.yml").read_text())["general-topics"]
    for key in ("race-welcome", "race-welcome-short"):
        pages = re.findall(r"/help ([a-z]+)", m[key])
        assert pages and all(p.capitalize() in t for p in pages), key
    assert cfg["race"]["server"] is False, "racing mode only in race/polish.yml"
    for other in ("fps", "kitpvp", "museum"):
        priv = yaml.safe_load((SMP / other / "polish.yml").read_text())
        assert "race" not in priv, f"{other} must never switch racing on"
        assert "plots" not in priv, f"{other} must never switch the plots on"
        assert "brawl" not in priv, f"{other} must never switch Brawl on"


def test_the_plot_server_is_wired_and_shares_nothing_with_the_season():
    """docs/PLOTWORLD-PLAN.md § 4-5: its own Paper with its own flat world, reached through /plots/ only, asleep until the
    gateway touches one file. No seed, password, folder or secret of the season server in it, and nobody has Docker."""
    import re
    d = yaml.safe_load((SMP / "docker-compose.yml").read_text())["services"]
    k, env, vols = d["plots"], d["plots"]["environment"], d["plots"]["volumes"]
    assert "env_file" not in k and "ports" not in k and "depends_on" not in k
    text = yaml.safe_dump(k)
    for word in ("SMP_SEED", "CFG_SEED", "TEST_SEED", "BOT_EVENT_SECRET", "smp/private", "docker.sock", "privileged"):
        assert word not in text, word
    refs = set(re.findall(r"\$\{(\w+)", text))
    assert refs <= {"PLOTS_LIVE", "BRAWL_LIVE", "SMP_VERSION", "PAPER_BUILD", "PLOTS_MEMORY", "PLOTS_AWAKE", "SMP_OPS", "RCON_PASSWORD_PLOTS", "PLOTS_EVENT_SECRET",
                    "SMP_DATA_DIR", "SMP_BACKUP_DIR"}, refs
    assert env["RCON_PASSWORD"] == "${RCON_PASSWORD_PLOTS:-}", "never the season server's, not even as a fallback"
    assert env["SEED"] == "0" and env["LEVEL"] == "plots" and env["MODE"] == "creative" and env["FORCE_GAMEMODE"] == "true"
    for off in ("GENERATE_STRUCTURES", "SPAWN_MONSTERS", "SPAWN_ANIMALS", "SPAWN_NPCS", "ALLOW_NETHER", "PVP"):
        assert env[off] == "false", off
    # every folder of the host it sees is its own; what it shares is read-only
    for v in vols:
        host = v.split(":/", 1)[0]
        own = "/plots" in host and "SMP_DATA_DIR" in host or host.endswith("-plots")
        assert own or v.endswith(":ro"), v
    _the_bell(d, "plots")
    # the ground is what PlotGrid says
    layers = json.loads(env["GENERATOR_SETTINGS"])["layers"]
    assert sum(l["height"] for l in layers) == 128 and layers[-1] == {"block": "minecraft:grass_block", "height": 1}
    # FastAsyncWorldEdit: one version, one hash, everywhere the same
    assert re.fullmatch(r"[0-9a-f]{128}", env["FAWE_SHA512"])
    jar = "FastAsyncWorldEdit-Paper-2.16.3.jar"
    assert any(v.endswith(f"/plots-jars/{jar}:/plugins/{jar}:ro") for v in vols)
    assert jar in (SMP / "plots" / "run.sh").read_text() and jar in (SMP / "ops.sh").read_text()
    assert (SMP / "smp/polish/build.gradle.kts").read_text().count(":2.16.3") == 2
    assert k["entrypoint"] == ["/bin/bash", "/plots/run.sh"] and "./plots/run.sh:/plots/run.sh:ro" in vols
    # nobody starts it through Docker: no service has the socket
    for name, svc in d.items():
        assert "docker.sock" not in yaml.safe_dump(svc), name
    gw = d["gateway"]
    assert not [v for v in gw["volumes"] if "plots" in v], "of its files the gateway sees none: it has to work from another computer too"
    priv = yaml.safe_load((SMP / "plots" / "polish.yml").read_text())
    assert priv == {"plots": {"server": True}, "qol": {"worlds": []}, "test-guard": {"worlds": []}, "voice": {"server": "plots"},
                    "guns": {"enabled": False}, "shops": {"enabled": False}}
    assert (SMP / "plots" / "config" / "config" / "paper-global.yml").read_text().count("${CFG_FORWARDING_SECRET}") == 1
    toml = (SMP / "velocity" / "velocity.toml").read_text()
    assert 'plots = "plots:25565"' in toml and '"plots.build" = ["plots"]' in toml


def _the_bell(d, name):
    """The start signal goes over Docker's network to plots/bell.py: the same port on both ends, a secret of its own, nothing published."""
    import re
    port, = re.findall(r'BELL_PORT="\$\{PLOTS_BELL_PORT:-(\d+)\}"', (SMP / "plots/run.sh").read_text())
    k, gw = d[name], d["gateway"]
    assert gw["environment"][f"{name.upper()}_BELL"] == f"http://{name}:{port}" and gw["env_file"] == ".env"
    assert "./plots/bell.py:/plots/bell.py:ro" in k["volumes"] and "ports" not in k
    assert k["environment"]["SMP_BOT_SECRET"] == "${%s_EVENT_SECRET:-}" % name.upper(), "the gateway's own name for it, and the bell's"
    assert not [s for s, v in d.items() if s not in (name, "gateway", "bot") and f"{name.upper()}_EVENT_SECRET:-" in yaml.safe_dump(v)], "no other server knows it"
    assert not [v for v in k["volumes"] if "wake" in v]


def test_the_brawl_server_is_wired_and_shares_nothing_with_the_season():
    """docs/BRAWL-PLAN.md: a server of its own like the plots, asleep with the same script. Nothing of the season server's in it."""
    import re
    d = yaml.safe_load((SMP / "docker-compose.yml").read_text())["services"]
    k, env, vols = d["brawl"], d["brawl"]["environment"], d["brawl"]["volumes"]
    assert "env_file" not in k and "ports" not in k and "depends_on" not in k
    text = yaml.safe_dump(k)
    for word in ("SMP_SEED", "CFG_SEED", "TEST_SEED", "BOT_EVENT_SECRET", "smp/private", "docker.sock", "privileged"):
        assert word not in text, word
    refs = set(re.findall(r"\$\{(\w+)", text))
    assert refs == {"RACE_LIVE", "PLOTS_LIVE", "BRAWL_LIVE", "SMP_VERSION", "PAPER_BUILD", "BRAWL_MEMORY", "PLOTS_AWAKE", "BRAWL_AWAKE", "SMP_OPS", "RCON_PASSWORD_BRAWL",
                    "BRAWL_EVENT_SECRET", "SMP_DATA_DIR", "SMP_BACKUP_DIR"}, refs
    assert env["RCON_PASSWORD"] == "${RCON_PASSWORD_BRAWL:-}", "never the season server's, not even as a fallback"
    assert env["LEVEL"] == "brawl" and env["MODE"] == "adventure" and env["SEED"] == "0" and env["GENERATE_STRUCTURES"] == "false"
    for v in vols:
        host = v.split(":/", 1)[0]
        assert "/brawl" in host and "SMP_DATA_DIR" in host or host.endswith("-brawl") or v.endswith(":ro"), v
    _the_bell(d, "brawl")
    assert k["entrypoint"] == ["/bin/bash", "/plots/run.sh"] and "./plots/run.sh:/plots/run.sh:ro" in vols and env["SLEEPER"] == "brawl"
    gw = d["gateway"]
    assert not [v for v in gw["volumes"] if "brawl" in v], "of its files the gateway sees none: it has to work from another computer too"
    assert "brawl" not in d["velocity"].get("depends_on", [])
    priv = yaml.safe_load((SMP / "brawl" / "polish.yml").read_text())
    assert priv == {"brawl": {"server": True}, "qol": {"worlds": []}, "voice": {"server": "brawl"}, "guns": {"enabled": False}}
    assert (SMP / "brawl" / "config" / "config" / "paper-global.yml").read_text().count("${CFG_FORWARDING_SECRET}") == 1
    toml = (SMP / "velocity" / "velocity.toml").read_text()
    assert 'brawl = "brawl:25565"' in toml and '"brawl.arena" = ["brawl"]' in toml
    ops = (SMP / "ops.sh").read_text()
    assert "arena_install brawl" in ops and "brawl_world.py --check" in ops, "its command blocks go before anything runs"


def test_when_memory_runs_out_a_sleeper_goes_first():
    """The homelab is shared and close to full: Linux must take a server that sleeps most of the day, never the season's."""
    d = yaml.safe_load((SMP / "docker-compose.yml").read_text())["services"]
    sleepers = {n for n, k in d.items() if k.get("entrypoint") == ["/bin/bash", "/plots/run.sh"]}
    assert sleepers == {"plots", "brawl"}
    for n, k in d.items():
        assert "oom_score_adj" not in k, f"{n}: run.sh gives the points to Java alone, not to the shell that waits (test_plots_run.py)"
    assert d["brawl"]["mem_limit"] == d["brawl"]["memswap_limit"] == "2g", "Brawl can't grow into the others' memory"
    assert {n for n, k in d.items() if "cpu_shares" in k} == sleepers and all(d[n]["cpu_shares"] <= 256 for n in sleepers), \
        "while one of them starts, the servers people play on come first"


def test_brawl_stays_hidden_until_brawl_live():
    """BRAWL_LIVE, off by default, like PLOTS_LIVE: no Server Link, no /help words, no page, and nothing that wakes it."""
    import re
    assert re.search(r"(?m)^BRAWL_LIVE=0$", (SMP / ".env.example").read_text())
    compose = yaml.safe_load((SMP / "docker-compose.yml").read_text())["services"]
    for svc in ("smp", "museum", "kitpvp", "fps", "race", "plots", "brawl", "velocity"):
        assert compose[svc]["environment"]["BRAWL_LIVE"] == "${BRAWL_LIVE:-0}", svc
    links = yaml.safe_load((SMP / "smp/polish/src/main/resources/config.yml").read_text())["server-links"]
    assert [l["url"] for l in links if l.get("live") == "brawl"] == ["https://play.smp.cuzzilla.fun:8443/brawl/"]
    assert len([l for l in links if "brawl" in l["url"]]) == 1
    help_smp = (SMP / "smp" / "config" / "help.yml").read_text().splitlines()
    assert "brawl" not in "\n".join(race_live_text(l, True, brawl=False) for l in help_smp)
    on = "\n".join(race_live_text(l, False, brawl=True) for l in help_smp)
    assert "[brawl]" in on and ", brawl" in on
    nginx = (SMP / "nginx" / "mc.conf").read_text()

    def block(head):
        b = nginx[nginx.index(head):]
        return b[:b.index("\n    }")]
    for area in ("brawl", "brawl-page"):
        b = block("location = /_auth_" + area.replace("-", "_") + " {")
        assert "internal;" in b and "proxy_pass http://smp_gateway/_auth;" in b and f"X-SMP-Area {area};" in b
    page, files = block("location = /brawl/ {"), block("location /brawl/ {")
    assert "auth_request /_auth_brawl_page;" in page and "auth_request /_auth_brawl;" in files
    for b in (page, files):
        assert "error_page 403 = @brawl_wait;" in b and "error_page 401 = @login;" in b
    assert "rewrite ^ /brawl-wait break;" in block("location @brawl_wait {")
    assert "location = /brawl { return 301 /brawl/; }" in nginx and "location = /connect/brawl {" in nginx
    readme = (SMP / "brawl" / "README.md").read_text()
    assert "BRAWL_LIVE" in readme and "Order:" in readme


def test_the_plots_stay_hidden_until_plots_live():
    """PLOTS_LIVE, off by default, like RACE_LIVE: no Server Link, no /help words, no page, and nothing that wakes it."""
    import re
    assert re.search(r"(?m)^PLOTS_LIVE=0$", (SMP / ".env.example").read_text())
    compose = yaml.safe_load((SMP / "docker-compose.yml").read_text())["services"]
    for svc in ("smp", "museum", "kitpvp", "fps", "race", "plots", "velocity"):
        assert compose[svc]["environment"]["PLOTS_LIVE"] == "${PLOTS_LIVE:-0}", svc
    links = yaml.safe_load((SMP / "smp/polish/src/main/resources/config.yml").read_text())["server-links"]
    assert [l["url"] for l in links if l.get("live") == "plots"] == ["https://play.smp.cuzzilla.fun:8443/plots/"]
    assert len([l for l in links if "plots" in l["url"]]) == 1
    help_smp = (SMP / "smp" / "config" / "help.yml").read_text()
    off = [race_live_text(l, True, plots=False) for l in help_smp.splitlines()]
    assert not [l for l in off if "[plots]" in l or ", plots" in l]
    assert "[plots]" in "\n".join(race_live_text(l, False, plots=True) for l in help_smp.splitlines())
    nginx = (SMP / "nginx" / "mc.conf").read_text()

    def block(head):
        b = nginx[nginx.index(head):]
        return b[:b.index("\n    }")]
    for area in ("plots", "plots-page"):
        b = block("location = /_auth_" + area.replace("-", "_") + " {")
        assert "internal;" in b and "proxy_pass http://smp_gateway/_auth;" in b and f"X-SMP-Area {area};" in b
    page, files = block("location = /plots/ {"), block("location /plots/ {")
    assert "auth_request /_auth_plots_page;" in page and "auth_request /_auth_plots;" in files
    for b in (page, files):
        assert "error_page 403 = @plots_wait;" in b and "error_page 401 = @login;" in b
    assert "rewrite ^ /plots-wait break;" in block("location @plots_wait {")
    assert "location = /plots { return 301 /plots/; }" in nginx and "location = /connect/plots {" in nginx
    readme = (SMP / "plots" / "README.md").read_text()
    assert "PLOTS_LIVE" in readme and "Order:" in readme


def test_the_plots_welcome_points_to_real_pages():
    import re
    m = yaml.safe_load((SMP / "smp/polish/src/main/resources/config.yml").read_text())["messages"]
    t = yaml.safe_load((SMP / "plots" / "config" / "help.yml").read_text())["general-topics"]
    shown = []
    for i, part in enumerate(m["plot-welcome"].split("<newline>")):
        shown += chat_wrap(("[SMP] " if i == 0 else "") + _plain(part))
    assert len(shown) == 3, shown
    assert len(chat_wrap("[SMP] " + _plain(m["plot-welcome-short"]))) == 1
    for key in ("plot-welcome", "plot-welcome-short", "plot-not-here", "plot-we-unknown"):
        pages = re.findall(r"/help ([a-z]+)", m[key])
        assert pages and all(p in {k.lower() for k in t} for p in pages), key


# --- QoL batch 4 (worker A): the test plot's animals + test nether never reach the season (owner 12-23)
def test_the_test_nether_and_plot_animals_stay_out_of_the_season():
    import re
    cfg = yaml.safe_load((SMP / "smp/polish/src/main/resources/config.yml").read_text())
    guard, season = cfg["test-guard"], set(cfg["qol"]["worlds"])
    assert guard["animals"] is True and guard["test-nether"] is True
    # the guard (and with it the animals and the test nether) only ever covers the plot, never a season world
    assert not set(guard["worlds"]) & season, guard["worlds"]
    assert "testnether" not in season and all(w.startswith("test") for w in guard["worlds"])
    ops = (SMP / "ops.sh").read_text()
    test_phase = ops[ops.index("    test)"):ops.index("    season)")]
    season_phase = ops[ops.index("    season)"):ops.index("    museum)")]
    assert "SMP_ALLOW_NETHER false" in test_phase and "SMP_LEVEL testworld" in test_phase
    assert "SMP_ALLOW_NETHER true" in season_phase and "SMP_LEVEL world;" in season_phase, "the season keeps the real Nether"
    # the season loads "world": the plugin creates the test nether only while a test-guard world is loaded
    # (core/TestPlotRules.netherActive, unit-tested), so "world" must never be a test-guard world
    assert "world" not in guard["worlds"]
    # monsters stay off on the plot: ops.sh no longer turns all mobs off (smp-polish owns spawn_mobs), monsters it does
    rules = re.findall(r'"gamerule (spawn_\w+) (\w+)"', ops)
    assert ("spawn_monsters", "false") in rules and not any(r == "spawn_mobs" for r, _ in rules), rules


# ------------------------------------------------------------------ default keys never collide (QoL batch 4)
# SDL scancodes (the port's Options uses them: 26.3 runs on SDL3) → key names, for the keys a default can use
_SDL = {**{4 + i: chr(ord("A") + i) for i in range(26)}, **{30 + i: str(i + 1) for i in range(9)}, 39: "0",
        40: "ENTER", 43: "TAB", 44: "SPACE", 45: "MINUS", 46: "EQUAL", 47: "LBRACKET", 48: "RBRACKET", 49: "BACKSLASH",
        51: "SEMICOLON", 52: "APOSTROPHE", 53: "GRAVE", 54: "COMMA", 55: "PERIOD", 56: "SLASH",
        **{58 + i: f"F{i + 1}" for i in range(12)}, 224: "LCONTROL", 225: "LSHIFT", 226: "LALT"}
# vanilla 26.3's default keyboard keys outside the debug (F3 + key) category, from the port's Options. Pinned so the
# test runs without a webcraft checkout (CI); checked against the checkout's Options.java when there is one.
VANILLA_KEYS = {
    "key.forward": "W", "key.left": "A", "key.back": "S", "key.right": "D", "key.jump": "SPACE", "key.sneak": "LSHIFT",
    "key.sprint": "LCONTROL", "key.inventory": "E", "key.swapOffhand": "F", "key.drop": "Q", "key.chat": "T",
    "key.playerlist": "TAB", "key.command": "SLASH", "key.friends": "O", "key.socialInteractions": "P",
    "key.screenshot": "F2", "key.togglePerspective": "F5", "key.fullscreen": "F11", "key.advancements": "L",
    "key.quickActions": "G", "key.toggleGui": "F1", "key.toggleSpectatorShaderEffects": "F4",
    **{f"key.hotbar.{i}": str(i) for i in range(1, 10)},
    "key.saveToolbarActivator": "C", "key.loadToolbarActivator": "X",
}
# keys other branches take that aren't merged here yet (cars' H and K are merged now: their KeyMappings are checked)
RESERVED_KEYS: dict[str, str] = {}
# vanilla keys our client unbinds once on boot (SmpLock.UNBIND_VANILLA, owner 12-23): they are free for ours
def _unbound_vanilla() -> dict[str, str]:
    import re
    src = (SMP / "client" / "overlay" / "target_teavm_263" / "src" / "main" / "java" / "net" / "minecraft" / "client" / "web"
           / "smp" / "SmpLock.java").read_text()
    table = re.search(r"UNBIND_VANILLA = \{(.*?)\};", src, re.S).group(1)
    return {name: key.removeprefix("key.keyboard.").upper() for name, key in re.findall(r'\{"([^"]+)", "([^"]+)"\}', table)}


def _our_default_keys() -> dict[str, str]:
    import re
    keys = {}
    for f in (SMP / "client" / "overlay").rglob("*.java"):
        for name, key in re.findall(r'new KeyMapping\(\s*"([^"]+)"\s*,\s*(?:[\w.]*InputConstants\.)?KEY_([A-Z0-9_]+)', f.read_text()):
            keys[name] = {"LEFT_CONTROL": "LCONTROL", "LEFT_SHIFT": "LSHIFT", "LEFT_ALT": "LALT"}.get(key, key)
    # vanilla keys our boot binds (SmpHud.bootOptions writes key_<name>:key.keyboard.<k> into options.txt once)
    hud = (SMP / "client" / "overlay" / "target_teavm_263" / "src" / "main" / "java" / "net" / "minecraft" / "client" / "web"
           / "smp" / "SmpHud.java").read_text()
    for name, key in re.findall(r'"key_(key\.[\w.]+):key\.keyboard\.([a-z0-9]+)', hud):
        keys[name] = key.upper()
    js = (SMP / "client" / "smp-voice.js").read_text()
    defaults = re.search(r"var DEFAULTS = \{([^}]*)\}", js).group(1)
    for name, code in re.findall(r'(\w+Key): "Key([A-Z])"', defaults):
        keys["voice." + name] = code
    return keys


def _key_collisions(ours: dict[str, str]) -> list[tuple[str, str, str]]:
    out = []
    names = sorted(ours)
    for i, a in enumerate(names):
        for b in names[i + 1:]:
            if ours[a] == ours[b]:
                out.append((a, b, ours[a]))
        vanilla = {k: v for k, v in VANILLA_KEYS.items() if k not in _unbound_vanilla()}
        for other in (vanilla, RESERVED_KEYS):
            for b, k in other.items():
                if ours[a] == k:
                    out.append((a, b, k))
    return out


def test_no_two_default_keys_collide():
    """Every default key of ours is free: not another of ours (KeyMappings in the overlay, the voice keys), not a vanilla
    key (outside F3 combos), not a key another branch has taken. A clash means one press does two things."""
    ours = _our_default_keys()
    assert {"key.smp.waypoint", "key.smp.ping", "key.smp.reload", "voice.pttKey", "voice.muteKey", "voice.deafenKey"} <= set(ours), ours
    assert ours.get("key.zoom") == "C", "the boot binding of zoom isn't read"
    found = _key_collisions(ours)
    assert not found, f"default keys collide: {found}"
    unbound = _unbound_vanilla()
    assert unbound == {"key.friends": "O", "key.quickActions": "G", "key.saveToolbarActivator": "C",
                       "key.loadToolbarActivator": "X"}, unbound
    for name, key in unbound.items():
        assert VANILLA_KEYS[name] == key, f"the boot unbinding of {name} expects {key}, vanilla has {VANILLA_KEYS[name]}"
    # what the unbinding frees is used (otherwise it shouldn't unbind anything): G = fire mode, C = zoom (O = ping, later)
    assert any(v == "G" for v in ours.values()) and ours.get("key.zoom") == "C"
    # F3 combos sit outside the table above; the one we unbind is F3+X (Improved Transparency froze the game, voice-hud
    # SmpOptions.frameFixes): it stays unbound every frame, so F3+X never frees a key or does anything
    import re
    opts = (SMP / "client" / "overlay" / "target_teavm_263" / "src" / "main" / "java" / "net" / "minecraft" / "client" / "web"
            / "smp" / "SmpOptions.java").read_text()
    assert re.search(r"keyDebugSwitchTranslucencyMode;\s*if \(k != null && !k\.isUnbound\(\)\) \{\s*k\.setKey\(InputConstants\.UNKNOWN\)",
                     opts), "F3+X (keyDebugSwitchTranslucencyMode) is no longer unbound by SmpOptions"


def test_the_collision_check_catches_a_clash():
    """Mutation check of the test above: a key of ours put on Q (vanilla's drop key; X, once the load-hotbar key, is ours now), on another of ours, or on a
    reserved cars key is found."""
    ours = _our_default_keys()
    assert ("key.smp.ping", "key.drop", "Q") in _key_collisions({**ours, "key.smp.ping": "Q"})
    assert any(c[2] == "B" and "key.smp.ping" in c for c in _key_collisions({**ours, "key.smp.ping": "B"}))
    # H is the car horn now (a real key of ours since the cars merge; before it, a reserved "cars.H")
    assert any(c[2] == "H" and "key.smp.ping" in c for c in _key_collisions({**ours, "key.smp.ping": "H"}))
    assert not any(c[1] == "key.friends" for c in _key_collisions({**ours, "key.smp.ping": "O"})), "O is unbound on boot"


def test_pinned_vanilla_keys_match_the_port():
    """VANILLA_KEYS is what the pinned port's Options really binds (skipped without a webcraft checkout)."""
    import os
    import re
    import pytest
    import sys
    sys.path.insert(0, str(Path(__file__).resolve().parent))
    from workdir import WEBCRAFT_BUILD
    tree = Path(os.environ.get("SMP_WEBCRAFT_TREE", WEBCRAFT_BUILD))
    opts = tree / "build" / "raw" / "net" / "minecraft" / "client" / "Options.java"
    if not opts.is_file():
        pytest.skip(f"no webcraft checkout at {tree}")
    found = {}
    for name, typ, code, cat in re.findall(
            r'new (?:Toggle)?KeyMapping\("([^"]+)",\s*(?:Type\.(\w+),\s*)?(\d+),\s*Category\.(\w+)', opts.read_text()):
        if cat != "DEBUG" and typ in ("", "KEYBOARD"):
            found[name] = _SDL.get(int(code), code)
    assert found == VANILLA_KEYS


def test_no_text_of_ours_comes_near_a_walls_size():
    """Every text display of the plugin but the border: the biggest scale times ten lines of a quarter block. A new one that
    is bigger must be looked at (SmpWalls), and one that sets its size in another way (a matrix) too."""
    import re
    high = float(re.search(r"HIGH = (\d+)", (SMP / "client/overlay/target_teavm_263/src/main/java/net/minecraft/client/web/smp/SmpWalls.java").read_text())[1])
    files = [f for f in (SMP / "smp/polish/src/main/java").rglob("*.java") if "TextDisplay.class" in f.read_text() and f.name != "BaseBorder.java"]
    assert len(files) >= 7
    for f in files:
        src = f.read_text()
        assert "setTransformationMatrix" not in src, f"{f.name}: how big is its text?"
        scales = [float(n) for n in re.findall(r"new Vector3f\(([\d.]+)f, \1f, \1f\)", src)]
        assert max(scales, default=1) * 10 * 0.25 <= high / 10, (f.name, scales)


def doubled_keys(text):
    """Keys written twice in the same block of a YAML file. Every reader keeps the last one and says nothing."""
    found = []

    def walk(n):
        if isinstance(n, yaml.MappingNode):
            keys = [k.value for k, _ in n.value]
            found.extend(sorted({k for k in keys if keys.count(k) > 1}))
        for c in getattr(n, "value", []) if isinstance(n, yaml.CollectionNode) else []:
            for x in c if isinstance(c, tuple) else (c,):
                walk(x)
    walk(yaml.compose(text, Loader=yaml.SafeLoader))
    return found


def test_no_message_or_setting_is_written_twice():
    """12-28: two branches each added a message "car-none-near"; the car card showed the workshop's sentence with a raw <n>."""
    assert doubled_keys("a: 1\nb: {c: 1, c: 2}\n") == ["c"]
    root = SMP / "smp"
    files = [root / "polish/src/main/resources/config.yml", *sorted((root / "config").glob("*.yml"))]
    assert len(files) > 1
    assert {f.name: d for f in files if (d := doubled_keys(f.read_text()))} == {}


def test_a_lost_client_edit_stops_the_build(tmp_path, monkeypatch, capsys):
    """Until 2026-12-28 three generated files were edited as plain text: the build wrote them again afterwards, green, and
    the edits weren't in the game (a settings page's last option, the sounds that matter most)."""
    import json
    import sys
    sys.path.insert(0, str(SMP / "client"))
    import apply_smp
    import pytest
    made = {"port263/java/A.java"}
    apply_smp.check_plain_edits([("web/B.java", "a", "b")], made)
    with pytest.raises(SystemExit, match="port263/java/A.java"):
        apply_smp.check_plain_edits([("web/B.java", "a", "b"), ("port263/java/A.java", "a", "b")], made)
    # after the build: every file as we left it, or it stops and names the file
    (tmp_path / "build").mkdir()
    for name in ("one", "two"):
        (tmp_path / name).write_text("ours")
    (tmp_path / apply_smp.EXPECTED).write_text(json.dumps({n: apply_smp.file_sha(tmp_path / n) for n in ("one", "two")}))
    apply_smp.verify(tmp_path)
    (tmp_path / "two").write_text("theirs")
    with pytest.raises(SystemExit, match=r"two \(changed\)"):
        apply_smp.verify(tmp_path)
    (tmp_path / "one").unlink()
    with pytest.raises(SystemExit, match=r"one \(missing\)"):
        apply_smp.verify(tmp_path)
    build = (SMP / "client" / "build.sh").read_text()
    assert build.index("build.py all") < build.index("apply_smp.py\" --verify"), "and the build asks"


def test_containers_have_dns_servers_of_their_own():
    """12-31: without `dns:` Docker hands on what the computer had when the container started. The homelab came up without its
    network, and every container kept a DNS server nobody could reach. Names between the services are Docker's either way."""
    sys.path.insert(0, str(SMP / "tools"))
    import watchdog
    services = yaml.safe_load((SMP / "docker-compose.yml").read_text())["services"]
    assert set(watchdog.ONLINE) == set(services) - {"limbo", "backup"}, "these two talk to nobody outside"
    for name in watchdog.ONLINE:
        assert services[name].get("dns") == ["8.8.8.8", "1.1.1.1"], name
