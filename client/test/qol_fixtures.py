"""Season-QoL test harness (docs/QOL-PLAN.md § Test environment).

- QolStack: the normal local stack (stack.py) plus a fresh flat SURVIVAL world `qolworld` every run, three Discord
  members/players, and smp-polish's test hooks switched on (SMP_POLISH_TEST=1, console-only, never in production).
- Console: request/response over the Paper console. `con.test("ledger", ...)` sends `smppolish test ledger <id> ...`
  and returns the JSON from the matching `SMPTEST <id> {...}` log line.
- Scene: builds exact setups with vanilla commands (ore veins, trees, chests, farmland) and reads them back.
- Ledger: item totals across players, containers, ground items and plugin-held items: the dupe detector.
- Brand: every message smp-polish sends (SMPMSG log lines) must come from config.yml `messages:`, use only the
  brand palette, carry the [SMP] tag in chat, and leave no raw MiniMessage tags.
- Driver: real input in the browser client (aim via tp-facing, hold attack, sneak, use, inventory slot clicks).
"""
from __future__ import annotations

import json
import os
import re
import shutil
import time
import uuid
from dataclasses import dataclass
from concurrent.futures import ThreadPoolExecutor
from pathlib import Path

import yaml

import stack as stack_mod

SMP = stack_mod.SMP
CONFIG = SMP / "smp" / "polish" / "src" / "main" / "resources" / "config.yml"
WORLD = "qolworld"
MAX_PLAYERS = os.environ.get("SMP_MAX_PLAYERS", "8")      # more only for a measurement with a crowd
PLAYERS = [("111111111111111111", "smptester"), ("222222222222222222", "smpalt"), ("333333333333333333", "smpthird")]
# Season 0 museum server (docs/QOL3-PLAN.md M): runs only when the gitignored fixture exists (a slice of the real old
# world around its spawn, from the homelab's prepared copy). Its own visitor, so nobody is on two servers at once.
SEASON0_FIXTURE = stack_mod.STACK / "fixtures" / "season0"
MUSEUM_PLAYER = ("444444444444444444", "smpmuseum")
SEASON0_OWNER = ("aaaaaaaa-0000-3000-8000-000000000001", "oldfriend")
# name, old world, x, y, z: inside the fixture's regions (overworld r.-1..0 / r.-1..0, nether r.0.0)
SEASON0_WARPS = [("spawnhall", "world", 160.5, 70, -170.5), ("farm", "world", 300.5, 80, -300.5),
                 ("farm_2", "world", 310.5, 80, -300.5), ("netherhub", "world_nether", 20.5, 70, 20.5)]
# KitPvP arena server (docs/KITPVP-PLAN.md): runs only when the gitignored fixture exists (the owner's map, converted
# once like ./ops.sh kitpvp-install does). Two fighters of its own.
KITPVP_FIXTURE = stack_mod.STACK / "fixtures" / "kitpvp"
KITPVP_PLAYERS = [("555555555555555555", "smpfighter"), ("666666666666666666", "smprival")]
# The FPS deathmatch server (docs/GUNS-PLAN.md): started only when a test asks (start_fps); it needs no map, the plugin
# builds its placeholder arena. Two players of its own.
FPS_PLAYERS = [("777777777777777777", "smpgunner"), ("888888888888888888", "smpsniper")]
# The racing server (docs/RACING-PLAN.md): started only when a test asks (start_race); a void world, the plugin builds
# the lobby and the tracks. Two drivers of its own.
RACE_PLAYERS = [("121212121212121212", "smpdriver"), ("343434343434343434", "smprivalcar"), ("565656565656565656", "smpthirdcar")]
KITPVP_BOX = "-1026 -176 -854 -4"
# flat world: bedrock y=-64, dirt -63..-62, grass -61, so players stand at y=-60
GROUND = -60
# Brand palette (docs/BRANDING.md, smp-polish Brand.java) + the Discord blurple used by the bridge line.
PALETTE = {"#8fd19e", "#4f7a52", "#9aa3a8", "#e9ecef", "#c8a24a", "#c0504d"}
# lucky block rarity tiers (owner 2026-12-21, CS2-like), allowed only inside lucky-tier-* labels
TIER_COLOURS = {"#b0c3d9", "#4b69ff", "#8847ff", "#d32ce6", "#ffd700"}

# Production hides Bukkit commands with LuckPerms (`ops.sh perms`); the QoL stack mirrors that for the command-tree
# test. Same version as production, sha256-pinned. Removed again on stop (the other suites share the plugins dir).
QOL_JARS = {
    "LuckPerms.jar": ("https://cdn.modrinth.com/data/Vebnzrzj/versions/b0mk8uS6/LuckPerms-Bukkit-5.5.71.jar",
                      "49cecb66fa1fd22a133039a490e9c1e5095a238e7cd66eb9d2a16fe6c897550d"),
    # the web map, same pinned build as MODRINTH_PROJECTS (squaremap:YqUtyFYN)
    "squaremap.jar": ("https://cdn.modrinth.com/data/PFb7ZqK6/versions/YqUtyFYN/squaremap-paper-mc26.3-1.4.4.jar",
                      "a7cd30acfb3898ad26fce4f23fcd1e301f4b172e5bd5f96bec01e99cece03e53"),
}


def install_tab(plugins: Path) -> None:
    """The tab list like production (owner 2026-12-23): TAB + PlaceholderAPI (the pinned jars the smp gets) and the ONE
    shared TAB config (smp/plugins/TAB) on every server, side servers included."""
    for jar in ("TAB.jar", "PlaceholderAPI.jar"):
        shutil.copy(stack_mod.STACK / "jars" / jar, plugins / jar)
    shutil.copytree(SMP / "smp" / "plugins" / "TAB", plugins / "TAB", dirs_exist_ok=True)


def ops_perm_nodes() -> list[str]:
    """The node list `./ops.sh perms` negates for the default group (read from ops.sh, so they never drift)."""
    src = (SMP / "ops.sh").read_text()
    block = re.search(r"cmd_perms\(\) \{\n  local nodes=\((.*?)\)", src, re.S).group(1)
    return block.split()


QOL_PRIVATE_EXTRA = """\
qol:
  worlds: [{world}, {world}_nether, {world}_the_end]
guns:
  enabled: true
  infinite-reserve: false
cars:
  enabled: true
"""


class QolStack(stack_mod.Stack):
    """stack.Stack with a fresh survival world, three players and the test hooks on."""

    def write_configs(self):
        self.ports.setdefault("map", stack_mod.free_port())
        super().write_configs()
        paper = stack_mod.STACK / "paper"
        props = (paper / "server.properties").read_text()
        props = re.sub(r"(?m)^max-players=.*$", f"max-players={MAX_PLAYERS}", props) + f"level-name={WORLD}\n"
        (paper / "server.properties").write_text(props)
        for suffix in ("", "_nether", "_the_end"):  # fresh, deterministic world every run
            shutil.rmtree(paper / f"{WORLD}{suffix}", ignore_errors=True)
        self.members.write_text("\n".join(uid for uid, _ in PLAYERS + [MUSEUM_PLAYER] + KITPVP_PLAYERS + FPS_PLAYERS + RACE_PLAYERS) + "\n")
        self.write_museum()
        self.write_kitpvp()
        self.write_fps()
        self.write_race()
        # RCON on every game server, like production (the bot relays chat through it; the cross-chat e2e runs the real bot)
        self.rcon_password = "rcon-" + self.forwarding
        self.rcon_ports = {}
        for name, folder in (("smp", "paper"), ("museum", "museum"), ("kitpvp", "kitpvp"), ("fps", "fps"), ("race", "race")):
            self.rcon_ports[name] = stack_mod.free_port()
            props = stack_mod.STACK / folder / "server.properties"
            if props.is_file():
                props.write_text(props.read_text() + f"enable-rcon=true\nrcon.port={self.rcon_ports[name]}\n"
                                                     f"rcon.password={self.rcon_password}\nbroadcast-rcon-to-ops=false\n")
        stack_mod.JARS.update(QOL_JARS)
        stack_mod.fetch_jars()
        plugins = paper / "plugins"
        shutil.rmtree(plugins / "LuckPerms", ignore_errors=True)
        shutil.rmtree(plugins / "squaremap", ignore_errors=True)
        ours = SMP / "smp" / "plugins" / "squaremap"
        if ours.is_dir():
            shutil.copytree(ours, plugins / "squaremap")
            cfg = plugins / "squaremap" / "config.yml"
            # test port instead of the container's 8080
            text = cfg.read_text().replace("port: 8080", f"port: {self.ports['map']}")
            cfg.write_text(text)
        for jar in QOL_JARS:
            shutil.copy(stack_mod.STACK / "jars" / jar, plugins / jar)
        # cars: the invented test geometry (tools/cars_test_geometry.py) beside the private config, never the real one
        shutil.copy(SMP / "smp" / "polish" / "src" / "test" / "resources" / "cars-geometry-test.json", self.private.parent / "cars-geometry.json")
        for f in (paper / "plugins" / "SmpPolish").glob("cars*.yml"):   # (one registry per level: cars-<level>.yml)
            f.unlink()
        # merged as YAML (appending a second top-level key would silently replace the first one)
        cfg = yaml.safe_load(self.private.read_text()) or {}
        cfg.update(yaml.safe_load(QOL_PRIVATE_EXTRA.format(world=WORLD)))
        # Mutation checks: QOL_MUTATE="crops.enabled=false,crops.trample-protection=false" switches features off, and
        # the tests that guard them must then FAIL (proves the tests can see the feature). See docs/QOL-PLAN.md.
        import os
        for kv in filter(None, os.environ.get("QOL_MUTATE", "").split(",")):
            path, val = kv.split("=", 1)
            *parents, leaf = path.split(".")
            node = cfg
            for part in parents:
                node = node.setdefault(part, {})
            node[leaf] = yaml.safe_load(val)
        self.private.write_text(yaml.safe_dump(cfg, sort_keys=False, allow_unicode=True))

    def write_museum(self):
        """The Season 0 museum server, laid out like ./ops.sh season0-install does in production."""
        self.ports.setdefault("museum", stack_mod.free_port())
        v = stack_mod.STACK / "velocity" / "velocity.toml"
        v.write_text(v.read_text().replace('museum = "museum:25565"', f'museum = "127.0.0.1:{self.ports["museum"]}"'))
        m = stack_mod.STACK / "museum"
        shutil.rmtree(m, ignore_errors=True)
        if not SEASON0_FIXTURE.is_dir():
            return
        (m / "config").mkdir(parents=True)
        (m / "eula.txt").write_text("eula=true\n")
        (m / "server.properties").write_text("\n".join([
            f"server-port={self.ports['museum']}", "server-ip=127.0.0.1", "online-mode=false", "enforce-secure-profile=false",
            "level-name=season0", "gamemode=spectator", "force-gamemode=true", "difficulty=peaceful",
            "generate-structures=false", "spawn-monsters=false", "view-distance=4", "simulation-distance=4",
            "spawn-protection=0", "motd=season 0 test", "max-players=5", "white-list=false",
            "enforce-whitelist=false"]) + "\n")
        glob = (SMP / "museum" / "config" / "config" / "paper-global.yml").read_text()
        (m / "config" / "paper-global.yml").write_text(glob.replace("${CFG_FORWARDING_SECRET}", self.forwarding))
        shutil.copytree(SEASON0_FIXTURE, m / "season0")
        import subprocess, sys
        subprocess.run([sys.executable, str(SMP / "tools" / "season0_void.py"), str(m / "season0")], check=True,
                       capture_output=True)                 # like ./ops.sh season0-upgrade: missing chunks = void
        plugins = m / "plugins"
        plugins.mkdir()
        shutil.copy(stack_mod.build_polish(), plugins / "smp-polish.jar")
        install_tab(plugins)
        meta = plugins / "SmpPolish" / "season0"
        (meta / "warps").mkdir(parents=True)
        for name, world, x, y, z in SEASON0_WARPS:
            (meta / "warps" / f"{name}.yml").write_text(
                f"world-name: {world}\nx: {x}\ny: {y}\nz: {z}\nyaw: 90.0\npitch: 10.0\nname: {name}\n"
                f"lastowner: {SEASON0_OWNER[0]}\n")
        names = [{"uuid": SEASON0_OWNER[0], "name": SEASON0_OWNER[1]}]
        real = stack_mod.STACK / "fixtures" / "season0-usercache.json"     # last year's real names (private, local)
        if real.exists():
            names += json.loads(real.read_text())
        (meta / "usercache.json").write_text(json.dumps(names))
        (meta / "spawn.txt").write_text("160 68 -176\n")
        (meta / "logs.txt").write_text("2026-02-21-1.log.gz\n2026-03-07-2.log.gz\nlatest.log\n")
        # one of last year's ImageFrame pictures (1×1 on map id 9): a solid red 256² source image
        import struct, zlib
        raw = b"".join(b"\x00" + b"\xff\x00\x00\xff" * 256 for _ in range(256))
        def chunk(t, d):
            return struct.pack(">I", len(d)) + t + d + struct.pack(">I", zlib.crc32(t + d) & 0xffffffff)
        pic = meta / "imageframe" / "data" / "0"
        pic.mkdir(parents=True)
        (pic / "0.png").write_bytes(b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 256, 256, 8, 6, 0, 0, 0))
                                    + chunk(b"IDAT", zlib.compress(raw)) + chunk(b"IEND", b""))
        (pic / "data.json").write_text(json.dumps({"type": "imageframe:url_static", "index": 0, "name": "red",
                                                   "width": 1, "height": 1, "mapdata": [{"mapid": 9, "image": "0.png", "markers": {}}]}))
        # an animated one (map id 10): per-tick image list, red twice then blue twice → 2 frames of 100 ms
        def png128(rgb):
            row = b"\x00" + bytes(rgb + (255,)) * 128
            return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 128, 128, 8, 6, 0, 0, 0))
                    + chunk(b"IDAT", zlib.compress(row * 128)) + chunk(b"IEND", b""))
        anim = meta / "imageframe" / "data" / "1"
        anim.mkdir(parents=True)
        (anim / "0.png").write_bytes(png128((255, 0, 0)))
        (anim / "1.png").write_bytes(png128((0, 0, 255)))
        (anim / "data.json").write_text(json.dumps({"type": "imageframe:url_animated", "index": 1, "name": "blink",
                                                    "width": 1, "height": 1, "mapdata": [{"mapid": 10, "markers": {},
                                                    "images": ["0.png", "0.png", "1.png", "1.png"]}]}))
        # a 2×1 one (maps 11 + 12): ImageFrame keeps one PNG PER MAP, each bigger than 128² (green | blue, 256² each);
        # map 12 already has (wrong) pixels from the first import, which the one-time tiles-v2 re-import must replace
        def png256(rgb):
            row = b"\x00" + bytes(rgb + (255,)) * 256
            return (b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", struct.pack(">IIBBBBB", 256, 256, 8, 6, 0, 0, 0))
                    + chunk(b"IDAT", zlib.compress(row * 256)) + chunk(b"IEND", b""))
        wide = meta / "imageframe" / "data" / "2"
        wide.mkdir(parents=True)
        (wide / "0.png").write_bytes(png256((0, 255, 0)))
        (wide / "1.png").write_bytes(png256((0, 0, 255)))
        (wide / "data.json").write_text(json.dumps({"type": "imageframe:url_static", "index": 2, "name": "wide",
                                                    "width": 2, "height": 1, "mapdata": [
                                                        {"mapid": 11, "image": "0.png", "markers": {}},
                                                        {"mapid": 12, "image": "1.png", "markers": {}}]}))
        (plugins / "SmpPolish" / "images").mkdir(parents=True)
        (plugins / "SmpPolish" / "images" / "12.bin").write_bytes(bytes(128 * 128))
        self.museum_private = stack_mod.STACK / "museum-polish.yml"
        shutil.copy(SMP / "museum" / "polish.yml", self.museum_private)

    def write_kitpvp(self):
        """The KitPvP arena server, laid out like ./ops.sh kitpvp-install leaves it in production."""
        self.ports.setdefault("kitpvp", stack_mod.free_port())
        v = stack_mod.STACK / "velocity" / "velocity.toml"
        v.write_text(v.read_text().replace('kitpvp = "kitpvp:25565"', f'kitpvp = "127.0.0.1:{self.ports["kitpvp"]}"'))
        k = stack_mod.STACK / "kitpvp"
        shutil.rmtree(k, ignore_errors=True)
        if not KITPVP_FIXTURE.is_dir():
            return
        (k / "config").mkdir(parents=True)
        (k / "eula.txt").write_text("eula=true\n")
        (k / "server.properties").write_text("\n".join([
            f"server-port={self.ports['kitpvp']}", "server-ip=127.0.0.1", "online-mode=false", "enforce-secure-profile=false",
            "level-name=kitpvp", "gamemode=adventure", "force-gamemode=true", "difficulty=normal", "pvp=true",
            "generate-structures=false", "spawn-monsters=false", "spawn-animals=false", "view-distance=4",
            "simulation-distance=4", "spawn-protection=0", "motd=kitpvp test", "max-players=5", "white-list=false",
            "enforce-whitelist=false"]) + "\n")
        glob = (SMP / "kitpvp" / "config" / "config" / "paper-global.yml").read_text()
        (k / "config" / "paper-global.yml").write_text(glob.replace("${CFG_FORWARDING_SECRET}", self.forwarding))
        shutil.copytree(KITPVP_FIXTURE, k / "kitpvp")
        plugins = k / "plugins"
        (plugins / "SmpPolish").mkdir(parents=True)
        shutil.copy(stack_mod.build_polish(), plugins / "smp-polish.jar")
        install_tab(plugins)
        (plugins / "SmpPolish" / "kitpvp-arena.txt").write_text(KITPVP_BOX + "\n")
        self.kitpvp_private = stack_mod.STACK / "kitpvp-polish.yml"
        shutil.copy(SMP / "kitpvp" / "polish.yml", self.kitpvp_private)
        # the tests fight with the same two accounts again and again: no repeat-kill window (production has it off too since 2026-12-09; pinned here in case it comes back)
        import yaml as _yaml
        d = _yaml.safe_load(self.kitpvp_private.read_text()) or {}
        d.setdefault("kitpvp", {}).setdefault("streaks", {})["repeat-kill-minutes"] = 0
        d["kitpvp"].setdefault("duels", {})["enabled"] = True       # the switch the owner flips to open them (off in config.yml)
        import os
        for kv in filter(None, os.environ.get("KITPVP_MUTATE", "").split(",")):     # like QOL_MUTATE: "spawn-edge=false" = the old rules
            path, val = kv.split("=", 1)
            *parents, leaf = path.split(".")
            node = d["kitpvp"]
            for part in parents:
                node = node.setdefault(part, {})
            node[leaf] = _yaml.safe_load(val)
        self.kitpvp_private.write_text(_yaml.safe_dump(d, sort_keys=False, allow_unicode=True))

    def write_fps(self):
        """The FPS deathmatch server like production (compose service fps), no map: the placeholder arena."""
        self.ports.setdefault("fps", stack_mod.free_port())
        v = stack_mod.STACK / "velocity" / "velocity.toml"
        v.write_text(v.read_text().replace('fps = "fps:25565"', f'fps = "127.0.0.1:{self.ports["fps"]}"'))
        k = stack_mod.STACK / "fps"
        shutil.rmtree(k, ignore_errors=True)
        (k / "config").mkdir(parents=True)
        (k / "eula.txt").write_text("eula=true\n")
        (k / "server.properties").write_text("\n".join([
            f"server-port={self.ports['fps']}", "server-ip=127.0.0.1", "online-mode=false", "enforce-secure-profile=false",
            "level-name=fps", "level-type=minecraft\\:flat", "gamemode=adventure", "force-gamemode=true", "difficulty=normal",
            "pvp=true", "generate-structures=false", "spawn-monsters=false", "spawn-animals=false", "view-distance=4",
            "simulation-distance=4", "spawn-protection=0", "motd=fps test", "max-players=5", "white-list=false",
            "enforce-whitelist=false"]) + "\n")
        glob = (SMP / "fps" / "config" / "config" / "paper-global.yml").read_text()
        (k / "config" / "paper-global.yml").write_text(glob.replace("${CFG_FORWARDING_SECRET}", self.forwarding))
        (k / "help.yml").write_text((SMP / "fps" / "config" / "help.yml").read_text())   # production: synced from /config
        plugins = k / "plugins"
        (plugins / "SmpPolish").mkdir(parents=True)
        shutil.copy(stack_mod.build_polish(), plugins / "smp-polish.jar")
        install_tab(plugins)
        self.fps_private = stack_mod.STACK / "fps-polish.yml"
        import yaml as _yaml
        d = _yaml.safe_load((SMP / "fps" / "polish.yml").read_text()) or {}
        d.setdefault("fps", {})["spawn-protection-ms"] = 6000   # long enough for a test to aim inside it (production: 2 s)
        d["fps"]["deploy-seconds"] = 60     # the respawn screen outlasts a second browser loading (production: 10 s)
        self.fps_private.write_text(_yaml.safe_dump(d, sort_keys=False, allow_unicode=True))

    def start_fps(self):
        """Lazily: only the deathmatch tests pay for a fourth Paper. Returns its Console."""
        import os
        if getattr(self, "fps", None) is not None and self.procs["fps"].p.poll() is None:
            return self.fps
        self.procs["fps"] = stack_mod.Proc(
            "fps", [stack_mod.JAVA, "-Xms512M", "-Xmx1G", "-jar", str(stack_mod.STACK / "jars" / "paper.jar"), "--nogui"],
            stack_mod.STACK / "fps", env=dict(os.environ, SMP_POLISH_PRIVATE=str(self.fps_private), SMP_POLISH_TEST="1",
                                                 SMP_BOT_URL=f"http://127.0.0.1:{self.ports['bot']}",
                                                 SMP_BOT_SECRET=self.bot_secret + "-fps",
                                              SMP_VOICE_URL=f"http://127.0.0.1:{self.ports['gateway']}/internal/voice/positions",
                                              SMP_STATS_URL=f"http://127.0.0.1:{self.ports['gateway']}/internal/stats"),
            stdin=True)
        self.procs["fps"].wait_for("Done (", timeout=600)
        self.fps = Console(self.procs["fps"])
        return self.fps

    def write_race(self):
        """The racing server like production (compose service race): a flat void world, cars on with the invented test
        geometry (never the private one), the tracks from race/tracks."""
        self.ports.setdefault("race", stack_mod.free_port())
        v = stack_mod.STACK / "velocity" / "velocity.toml"
        v.write_text(v.read_text().replace('race = "race:25565"', f'race = "127.0.0.1:{self.ports["race"]}"'))
        k = stack_mod.STACK / "race"
        shutil.rmtree(k, ignore_errors=True)
        (k / "config").mkdir(parents=True)
        (k / "eula.txt").write_text("eula=true\n")
        void = '{"layers":[{"block":"minecraft:air","height":1}],"biome":"minecraft:the_void"}'
        (k / "server.properties").write_text("\n".join([
            f"server-port={self.ports['race']}", "server-ip=127.0.0.1", "online-mode=false", "enforce-secure-profile=false",
            "level-name=race", "level-type=minecraft\\:flat", "generator-settings=" + void.replace(":", "\\:"),
            "gamemode=adventure", "force-gamemode=true", "difficulty=peaceful", "pvp=false", "generate-structures=false",
            "spawn-monsters=false", "spawn-animals=false", "spawn-npcs=false", "allow-nether=false", "view-distance=10",
            "simulation-distance=6", "spawn-protection=0", "motd=race test", f"max-players={os.environ.get('SMP_MAX_PLAYERS', '5')}", "white-list=false",
            "enforce-whitelist=false"]) + "\n")
        glob = (SMP / "race" / "config" / "config" / "paper-global.yml").read_text()
        (k / "config" / "paper-global.yml").write_text(glob.replace("${CFG_FORWARDING_SECRET}", self.forwarding))
        (k / "help.yml").write_text((SMP / "race" / "config" / "help.yml").read_text())   # production: synced from /config
        plugins = k / "plugins"
        (plugins / "SmpPolish").mkdir(parents=True)
        shutil.copy(stack_mod.build_polish(), plugins / "smp-polish.jar")
        install_tab(plugins)
        self.race_private = stack_mod.STACK / "race-polish.yml"
        shutil.copy(SMP / "race" / "polish.yml", self.race_private)
        # the race menu's dialogs, which every race test presses through: what a client without the picture cards gets. The cards have
        # their own tests (test_race_cards), which switch them on
        self.race_config({"menus": {"cards": False}})

    def race_config(self, more: dict) -> None:
        """Merges settings into the racing server's race: block; before start_race."""
        import yaml
        conf = yaml.safe_load(self.race_private.read_text()) or {}

        def merge(a, b):
            for k, v in b.items():
                a[k] = merge(a.get(k) or {}, v) if isinstance(v, dict) else v
            return a
        merge(conf.setdefault("race", {}), more)
        self.race_private.write_text(yaml.safe_dump(conf))

    def start_race(self, geometry=None, tracks=None):
        """Lazily: only the racing tests pay for another Paper. Returns its Console. geometry: another cars geometry than
        the invented test one (a drive by hand on the owner's machine: the real, private one). tracks: another folder than race/tracks."""
        import os
        if getattr(self, "race", None) is not None and self.procs["race"].p.poll() is None:
            return self.race
        self.procs["race"] = stack_mod.Proc(
            "race", [stack_mod.JAVA, "-Xms512M", "-Xmx1536M", "-jar", str(stack_mod.STACK / "jars" / "paper.jar"), "--nogui"],
            stack_mod.STACK / "race", env=dict(os.environ, SMP_POLISH_PRIVATE=str(self.race_private), SMP_POLISH_TEST="1",
                                               SMP_CARS_GEOMETRY=str(geometry or SMP / "smp" / "polish" / "src" / "test" / "resources" / "cars-geometry-test.json"),
                                               SMP_RACE_TRACKS=str(tracks or SMP / "race" / "tracks"),
                                               SMP_RACE_SHARED=str(stack_mod.STACK / "race-shared.yml"),   # (the smp's private file: none, but where a test writes it)
                                               SMP_BOT_URL=f"http://127.0.0.1:{self.ports['bot']}",
                                               SMP_BOT_SECRET=self.bot_secret + "-race",
                                               SMP_VOICE_URL=f"http://127.0.0.1:{self.ports['gateway']}/internal/voice/positions",
                                               SMP_STATS_URL=f"http://127.0.0.1:{self.ports['gateway']}/internal/stats"),
            stdin=True)
        self.procs["race"].wait_for("Done (", timeout=600)
        self.race = Console(self.procs["race"])
        return self.race

    def start_kitpvp(self):
        import os
        if not KITPVP_FIXTURE.is_dir():
            return
        self.procs["kitpvp"] = stack_mod.Proc(
            "kitpvp", [stack_mod.JAVA, "-Xms512M", "-Xmx1G", "-jar", str(stack_mod.STACK / "jars" / "paper.jar"), "--nogui"],
            stack_mod.STACK / "kitpvp", env=dict(os.environ, SMP_POLISH_PRIVATE=str(self.kitpvp_private), SMP_POLISH_TEST="1",
                                                 SMP_BOT_URL=f"http://127.0.0.1:{self.ports['bot']}",
                                                 SMP_BOT_SECRET=self.bot_secret + "-kitpvp",   # its own, like production
                                                 SMP_STATS_URL=f"http://127.0.0.1:{self.ports['gateway']}/internal/stats",
                                                 # like production: arena voice + input badges ride on these posts
                                                 SMP_VOICE_URL=f"http://127.0.0.1:{self.ports['gateway']}/internal/voice/positions"),
            stdin=True)
        self.procs["kitpvp"].wait_for("Done (", timeout=600)

    def start_museum(self):
        import os
        if not SEASON0_FIXTURE.is_dir():
            return
        self.procs["museum"] = stack_mod.Proc(
            "museum", [stack_mod.JAVA, "-Xms512M", "-Xmx1536M", "-jar", str(stack_mod.STACK / "jars" / "paper.jar"), "--nogui"],
            stack_mod.STACK / "museum", env=dict(os.environ, SMP_POLISH_PRIVATE=str(self.museum_private), SMP_POLISH_TEST="1",
                                                 SMP_BOT_URL=f"http://127.0.0.1:{self.ports['bot']}",
                                                 SMP_BOT_SECRET=self.bot_secret + "-museum",   # its own, like production
                                                 SMP_STATS_URL=f"http://127.0.0.1:{self.ports['gateway']}/internal/stats"),
            stdin=True)
        self.procs["museum"].wait_for("Done (", timeout=600)

    def start_real_bot(self):
        """The real bot (bot/smpbot, see realbot.py: only Discord itself is stubbed) takes the fake bot's place.
        Returns a RealBot; stop_real_bot() puts the fake one back."""
        import os
        if self.fake_bot is not None:
            self.fake_bot.shutdown()
            self.fake_bot.server_close()
            self.fake_bot = None
        ctl = stack_mod.free_port()
        cfg = {"port": self.ports["bot"], "ctl": ctl, "secret": self.bot_secret, "db": str(stack_mod.STACK / "gateway.db"),
               "side": {self.bot_secret + "-kitpvp": "kitpvp", self.bot_secret + "-fps": "deathmatch",
                        self.bot_secret + "-museum": "season 0"},
               "rcon_password": self.rcon_password, "rcon": self.rcon_ports}
        py = SMP / "bot" / ".venv" / "bin" / "python"
        self.procs["realbot"] = stack_mod.Proc("realbot", [str(py), str(Path(__file__).with_name("realbot.py")), json.dumps(cfg)],
                                               SMP / "bot", env=dict(os.environ))
        self.procs["realbot"].wait_for("realbot ready", timeout=30)
        return RealBot(self.procs["realbot"], ctl)

    def stop_real_bot(self, fake: bool = True):
        """fake=False: nothing listens on the bot's port afterwards (the bot is down)."""
        proc = self.procs.pop("realbot", None)
        if proc is not None:
            proc.stop()
        if fake and self.fake_bot is None:
            self.start_fake_bot()

    def start_paper(self):
        museum = self.procs.get("museum")
        if museum is None or museum.p.poll() is not None:   # an SMP restart (restart_server) leaves the museum running
            self.start_museum()
        kit = self.procs.get("kitpvp")
        if kit is None or kit.p.poll() is not None:          # ... and the arena
            self.start_kitpvp()
        # same as Stack.start_paper, plus SMP_POLISH_TEST=1
        import os
        p = self.ports
        self.procs["paper"] = stack_mod.Proc(
            "paper", [stack_mod.JAVA, "-Xms1G", "-Xmx3G", "-jar", str(stack_mod.STACK / "jars" / "paper.jar"), "--nogui"],
            stack_mod.STACK / "paper",
            env=dict(os.environ, SMP_POLISH_PRIVATE=str(self.private), SMP_POLISH_TEST="1",
                     SMP_BOT_URL=f"http://127.0.0.1:{p['bot']}", SMP_BOT_SECRET=self.bot_secret,
                     SMP_VOICE_URL=f"http://127.0.0.1:{p['gateway']}/internal/voice/positions",
                     SMP_STATS_URL=f"http://127.0.0.1:{p['gateway']}/internal/stats"),
            stdin=True)
        self.procs["paper"].wait_for("Done (", timeout=600)

    def start(self):
        super().start()
        from smpgate.db import DB
        db = DB(str(stack_mod.STACK / "gateway.db"))
        for uid, name in PLAYERS[1:] + [MUSEUM_PLAYER] + KITPVP_PLAYERS + FPS_PLAYERS + RACE_PLAYERS:
            db.login(uid, name)
        self.museum = Console(self.procs["museum"]) if "museum" in self.procs else None
        self.kitpvp = Console(self.procs["kitpvp"]) if "kitpvp" in self.procs else None
        con = Console(self.procs["paper"])
        for cmd in QUIET_WORLD + ("kill @e[type=!player]",):
            con.run(cmd)
        con.test("echo")  # proves the hooks are on before any test starts
        for node in ops_perm_nodes():               # exactly what ./ops.sh perms does in production
            con.run(f"lp group default permission set {node} false")
        # LuckPerms fetches its translations in the background at start and reloads them: an answer printed in that
        # moment is the bare message key (full suite 2026-12-22: 194 setup errors from this one line). Both mean "set".
        con.run("lp group default permission set bukkit.command.help true",
                expect=r"bukkit.command.help|luckperms\.command\.generic\.permission\.(set|already-has)")
        self.console = con

    def stop(self):
        if "realbot" in self.procs:
            self.procs.pop("realbot").stop()
        # Stack.stop only knows its own processes. Every other server we started goes too, whatever its name: a leaked one
        # held memory and the next stack's world lock (12-27: the race server was missing from a list of names here).
        own = ("velocity", "paper", "limbo", "web", "gateway", "discord")
        side = [p for n, p in self.procs.items() if n not in own]
        with ThreadPoolExecutor(max(1, len(side))) as pool:
            list(pool.map(lambda p: p.stop("stop" if p.p.stdin else None, timeout=60), side))
        super().stop()
        plugins = stack_mod.STACK / "paper" / "plugins"
        for jar in QOL_JARS:
            (plugins / jar).unlink(missing_ok=True)
        shutil.rmtree(plugins / "LuckPerms", ignore_errors=True)
        shutil.rmtree(plugins / "squaremap", ignore_errors=True)


ANSI = re.compile(r"\x1b\[[0-9;]*m")


class RealBot:
    """The running real bot: what it posted to (stubbed) Discord, and a way to write a Discord message to it."""

    def __init__(self, proc: stack_mod.Proc, ctl: int):
        self.proc, self.ctl = proc, ctl

    def posts(self) -> list[str]:
        import urllib.request
        with urllib.request.urlopen(f"http://127.0.0.1:{self.ctl}/posts", timeout=5) as r:
            return json.loads(r.read())

    def discord(self, uid: int | str, name: str, content: str) -> None:
        """Someone writes `content` in the bridged Discord channel."""
        import urllib.request
        req = urllib.request.Request(f"http://127.0.0.1:{self.ctl}/discord", method="POST",
                                     data=json.dumps({"id": str(uid), "name": name, "content": content}).encode(),
                                     headers={"Content-Type": "application/json"})
        urllib.request.urlopen(req, timeout=5).close()


class HarnessError(AssertionError):
    pass


# a quiet, predictable survival world: no natural mobs, no day/night or weather drift, normal difficulty
QUIET_WORLD = ("difficulty normal", "gamerule spawn_mobs false", "gamerule advance_time false",
               "gamerule advance_weather false", "time set 1000", "weather clear")


class Console:
    """Paper console: plain commands, and test-hook requests matched by id."""

    def __init__(self, proc: stack_mod.Proc):
        self.proc = proc

    @property
    def mark(self) -> int:
        return len(self.proc.lines)

    def run(self, cmd: str, expect: str | None = None, timeout: float = 15) -> re.Match | None:
        """Send a console command; with `expect` (regex), wait for a matching output line and return the match."""
        since = self.mark
        self.proc.send(cmd)
        if expect is None:
            return None
        rx = re.compile(expect)
        deadline = time.time() + timeout
        while time.time() < deadline:
            for line in self.proc.lines[since:]:
                m = rx.search(ANSI.sub("", line))
                if m:
                    return m
            time.sleep(0.1)
        raise HarnessError(f"{cmd!r}: no line matching {expect!r} in {timeout}s; got: {self.proc.lines[since:][-10:]}")

    def test(self, sub: str, *args, timeout: float = 20):
        """smppolish test <sub> <id> <args...> → parsed JSON answer. Raises on an {"error": ...} answer."""
        rid = uuid.uuid4().hex[:10]
        line = f"smppolish test {sub} {rid} " + " ".join(str(a) for a in args)
        m = self.run(line.strip(), expect=rf"SMPTEST {rid} (.*)$", timeout=timeout)
        data = json.loads(m.group(1))
        if isinstance(data, dict) and "error" in data:
            raise HarnessError(f"{line}: {data['error']}")
        return data

    def logs(self, kind: str, since: int = 0) -> list[dict]:
        """Every `<kind> {json}` line smp-polish logged since a mark (e.g. kind="SMPMSG")."""
        out = []
        for line in self.proc.lines[since:]:
            i = line.find(f"[SmpPolish] {kind} ")
            if i >= 0:
                out.append(json.loads(line[i + len(f"[SmpPolish] {kind} "):]))
        return out

    # convenience queries
    def block(self, x, y, z, world=WORLD) -> dict:
        return self.test("block", world, x, y, z)

    def container(self, x, y, z, world=WORLD) -> dict:
        return self.test("container", world, x, y, z)

    def inv(self, player) -> dict:
        return self.test("inv", player)

    def player(self, player) -> dict:
        return self.test("player", player)

    def food(self, player, level: int, saturation: int = 0) -> dict:
        """Vanilla tells the client its saturation only when hunger or health changes (or it reaches 0): with a saturation
        given, hunger moves first, so the client has the new number."""
        if saturation:
            self.test("food", player, level - 1 if level else 1)
            time.sleep(0.2)
        return self.test("food", player, level, saturation)

    def count(self, box: "Box", match: str) -> int:
        return self.test("count", *box.args(), match)["total"]

    def clock(self, seconds: int) -> dict:
        return self.test("clock", int(seconds))


@dataclass(frozen=True)
class Box:
    x1: int
    y1: int
    z1: int
    x2: int
    y2: int
    z2: int
    world: str = WORLD

    def args(self):
        return [self.world, self.x1, self.y1, self.z1, self.x2, self.y2, self.z2]


class Ledger:
    """Item totals in a region (+ every online player + plugin-held items). Compare before/after to catch dupes."""

    def __init__(self, con: Console, box: Box):
        self.con, self.box = con, box

    def snapshot(self) -> dict:
        return self.con.test("ledger", *self.box.args())

    def totals(self) -> dict[str, int]:
        return self.snapshot()["total"]

    @staticmethod
    def diff(before: dict[str, int], after: dict[str, int]) -> dict[str, int]:
        keys = set(before) | set(after)
        return {k: after.get(k, 0) - before.get(k, 0) for k in sorted(keys) if after.get(k, 0) != before.get(k, 0)}

    def assert_conserved(self, before: dict[str, int], allowed: dict[str, int] | None = None, ignore=()):
        """No item appeared or vanished, except the expected changes in `allowed` (item → delta)."""
        d = {k: v for k, v in self.diff(before, self.totals()).items() if k not in ignore}
        exp = {k: v for k, v in (allowed or {}).items() if v}
        assert d == exp, f"item totals changed: {d} (expected {exp})"


class Brand:
    """Checks every SMPMSG smp-polish logged: known key, brand palette only, [SMP] tag in chat, no raw tags."""

    def __init__(self, private_overrides: dict[str, str] | None = None):
        cfg = yaml.safe_load(CONFIG.read_text())
        self.messages = dict(cfg.get("messages") or {})
        self.messages.update(private_overrides or {})

    def check(self, msgs: list[dict]) -> list[str]:
        problems = []
        for m in msgs:
            key = m.get("key")
            if m.get("missing"):
                problems.append(f"{key}: missing message key")
                continue
            if key not in self.messages:
                problems.append(f"{key}: not a config.yml message")
            plain, mm = m.get("plain", ""), m.get("mm", "")
            if not plain.strip():
                problems.append(f"{key}: empty")
            if re.search(r"<[a-z#/][^>]*>", plain):
                problems.append(f"{key}: raw tag in plain text: {plain!r}")
            if m.get("channel") == "CHAT" and not plain.startswith("[SMP] "):
                problems.append(f"{key}: chat line without the [SMP] tag: {plain!r}")
            for colour in re.findall(r"<(#[0-9a-fA-F]{6})>", mm):
                if colour.lower() not in PALETTE and not (colour.lower() in TIER_COLOURS and str(key).startswith("lucky-")):
                    problems.append(f"{key}: off-palette colour {colour}")
            for named in re.findall(r"<(black|dark_\w+|gray|grey|blue|green|aqua|red|light_purple|yellow|white|gold)>", mm):
                problems.append(f"{key}: named colour <{named}>")
        return problems

    def assert_ok(self, msgs: list[dict]):
        problems = self.check(msgs)
        assert not problems, "brand check failed:\n  " + "\n  ".join(problems)


# chat text the vanilla server/Bukkit would show if one of our features leaked a default message
FORBIDDEN_CHAT = ("You do not have permission", "An internal error occurred", "Exception", "null",
                  "Unknown or incomplete command")


GUN_NEWS = "[smp] gun pack ready before the game started"   # SmpPacks: a first visit's pack arrived before boot (info)


def gun_errors(console) -> list[str]:
    """The client's gun error lines ("[smp] gun <what>: <error>", "[smp] guns: ...") and broken-model lines in a
    console. The first-visit info line starts the same way and is not one."""
    return [c for c in console if ("[smp] gun" in c and GUN_NEWS not in c) or "INVALID" in c]


def chat_lines(g, since=0) -> list[str]:
    return [c.split("[CHAT] ", 1)[1] for c in g.console[since:] if "[CHAT] " in c]


class Scene:
    """Exact setups with vanilla commands in the QoL world (overworld = the stack's main world)."""

    def __init__(self, con: Console):
        self.con = con

    FILL_MAX = 32768                       # vanilla /fill's limit per command

    def fill(self, x1, y1, z1, x2, y2, z2, block):
        """/fill, split into boxes under vanilla's 32768-block limit, each command's answer checked: a refused fill
        raises (until 2026-12-22 a too-big clear_area was refused every time and nobody saw it)."""
        x1, x2 = sorted((x1, x2))
        y1, y2 = sorted((y1, y2))
        z1, z2 = sorted((z1, z2))
        layer = (x2 - x1 + 1) * (z2 - z1 + 1)
        xs = [(x1, x2)]
        if layer > self.FILL_MAX:                          # one layer is too big: strips along x
            w = max(1, self.FILL_MAX // (z2 - z1 + 1))
            xs = [(x, min(x2, x + w - 1)) for x in range(x1, x2 + 1, w)]
        for xa, xb in xs:
            per = (xb - xa + 1) * (z2 - z1 + 1)
            h = max(1, self.FILL_MAX // per)
            for ya in range(y1, y2 + 1, h):
                yb = min(y2, ya + h - 1)
                cmd = f"fill {xa} {ya} {z1} {xb} {yb} {z2} {block}"
                m = self.con.run(cmd, expect=r"(Successfully filled|No blocks were filled|Too many blocks|not loaded|"
                                             r"Unknown|Incorrect|Invalid|Expected|out of the world)")
                if m.group(1) not in ("Successfully filled", "No blocks were filled"):
                    raise HarnessError(f"{cmd!r} refused: {m.group(0)}")

    def set(self, x, y, z, block):
        self.con.run(f"setblock {x} {y} {z} {block}")

    def clear_area(self, x, z, r=8, h=24):
        """Air above the ground in a square, ground restored, items and non-players removed. The chunks are
        force-loaded first: setblock/fill/place silently do nothing in unloaded chunks (no player nearby)."""
        self.con.run(f"forceload add {x - r - 16} {z - r - 16} {x + r + 16} {z + r + 16}", expect=r"(?i)chunk|force")
        self.fill(x - r, GROUND, z - r, x + r, GROUND + h, z + r, "air")
        self.fill(x - r, GROUND - 1, z - r, x + r, GROUND - 1, z + r, "grass_block")
        self.con.run(f"kill @e[type=!player,x={x - r},y={GROUND - 2},z={z - r},dx={2 * r},dy={h + 4},dz={2 * r}]")

    def give(self, player, item, count=1):
        """item may carry components, e.g. 'diamond_pickaxe[enchantments={fortune:3}]'."""
        self.con.run(f"give {player} {item} {count}")
        time.sleep(0.25)  # vanilla /give spawns a fake item entity for one tick (pickup animation); let it vanish

    def clear_inv(self, player):
        self.con.run(f"clear {player}")

    def tp(self, player, x, y, z, facing=None):
        f = f" facing {facing[0]} {facing[1]} {facing[2]}" if facing else ""
        self.con.run(f"tp {player} {x} {y} {z}{f}")

    def effect(self, player, effect, seconds=60, amp=0):
        self.con.run(f"effect give {player} {effect} {seconds} {amp} true")


# ---------------------------------------------------------------------------------------------- browser driver
GUI_SCALE = 3      # vanilla auto GUI scale at the 1280x720 test viewport
VIEW = (1280, 720)


class Driver:
    """Real player input in the browser client. Aiming is done server-side (tp ... facing) for precision."""

    def __init__(self, game, name: str, con: Console):
        self.g, self.name, self.con = game, name, con

    @property
    def page(self):
        return self.g.page

    def locked(self) -> bool:
        return bool(self.g.js("() => !!document.pointerLockElement"))

    def grab(self):
        """Make the game capture the mouse (pointer lock) WITHOUT moving it: in pointer lock every mouse move turns
        the camera, so in-world input never moves the mouse. A click is needed once, and again after a screen closed."""
        if self.locked():
            return
        self.page.mouse.click(*self._pos)
        self.page.wait_for_timeout(400)
        if not self.locked():
            raise AssertionError(f"{self.name}: the game didn't capture the mouse; screens {self.g.screens[-6:]}, "
                                 f"in world {self.g.in_world}; console {self.g.console[-4:]}")

    _pos = (VIEW[0] / 2, VIEW[1] / 2)

    def aim(self, x, y, z, at, stand_y=None, sneaking=False, dy=0.5):
        """Stand at block (x, y, z) (feet) and look at block `at` (dy = height inside it, 0.5 = centre). Yaw/pitch are computed from the EYES
        (vanilla `tp ... facing` aims from the feet). Grab first: grabbing the mouse can turn the view."""
        import math
        self.grab()
        fx, fy, fz = x + 0.5, (y if stand_y is None else stand_y), z + 0.5
        eye = fy + (1.27 if sneaking else 1.62)
        dx, dy, dz = at[0] + 0.5 - fx, at[1] + dy - eye, at[2] + 0.5 - fz
        yaw = -math.degrees(math.atan2(dx, dz))
        pitch = -math.degrees(math.atan2(dy, math.hypot(dx, dz)))
        self.con.run(f"tp {self.name} {fx} {fy} {fz} {yaw:.3f} {pitch:.3f}")
        self.page.wait_for_timeout(500)

    def sneak(self, down: bool):
        if down:
            self.grab()  # keys pressed before the game has focus are lost
        (self.page.keyboard.down if down else self.page.keyboard.up)("Shift")
        self.page.wait_for_timeout(250)

    def attack_hold(self, ms: int):
        self.grab()
        self.page.mouse.down(button="left")
        self.page.wait_for_timeout(ms)
        self.page.mouse.up(button="left")
        self.page.wait_for_timeout(300)

    def mine_until_gone(self, block, world=None, timeout=8.0) -> float:
        """Hold attack until `block` (x, y, z) is air, then release at once: a fixed hold either stops too early or
        keeps mining whatever is behind. Returns the seconds it took."""
        self.grab()
        t0 = time.time()
        self.page.mouse.down(button="left")
        try:
            while time.time() - t0 < timeout:
                if self.con.block(*block)["type"].endswith("air"):
                    return time.time() - t0
                time.sleep(0.03)
            raise AssertionError(f"{self.name}: {block} still there after {timeout}s of mining")
        finally:
            self.page.mouse.up(button="left")
            self.page.wait_for_timeout(150)

    def plays_with(self, device: str):
        """"kbm", "pad" or "touch": the report the client itself sends (smp-guard.js), all the way to smp-polish. The gateway takes
        one every 2 s and hands it on with the next voice positions."""
        for _ in range(10):
            status = self.g.js("""(mode) => fetch("/input", {method: "POST", credentials: "same-origin",
                headers: {"Content-Type": "application/json"}, body: JSON.stringify({mode})}).then(r => r.status)""", device)
            assert status in (204, 429), status                   # (429: too soon after the last one, asked again)
            self.page.wait_for_timeout(600)
            if device == self.con.test("state", "input", self.name)["mode"]:
                return
        raise AssertionError(f"{self.name} never counted as {device}")

    def use(self):
        self.grab()
        self.page.mouse.down(button="right")
        self.page.wait_for_timeout(120)
        self.page.mouse.up(button="right")
        self.page.wait_for_timeout(400)

    def walk(self, key="w", ms=600):
        self.grab()
        self.page.keyboard.down(key)
        self.page.wait_for_timeout(ms)
        self.page.keyboard.up(key)
        self.page.wait_for_timeout(200)

    def jump(self, times=1):
        for _ in range(times):
            self.page.keyboard.press("Space", delay=120)  # (held over two ticks: the game looks at the key once a tick)
            self.page.wait_for_timeout(700)

    def key(self, k):
        self.page.keyboard.press(k)
        self.page.wait_for_timeout(300)

    def chat(self, text):
        self.page.keyboard.press("t")
        self.page.wait_for_timeout(600)
        self.page.keyboard.type(text)
        self.page.wait_for_timeout(200)
        self.page.keyboard.press("Enter")
        self.page.wait_for_timeout(500)

    def close_any_screen(self):
        """Teardown helper: a failed test may leave a GUI open, which would break the next test's setup."""
        if self.con.player(self.name)["open"] != "CRAFTING":
            self.close_screen()

    def close_screen(self):
        self.page.keyboard.press("Escape")
        self.page.wait_for_timeout(400)

    # ---- inventory geometry (vanilla layout, GUI pixels → screen pixels)
    def container_slot_xy(self, rows: int, slot: int) -> tuple[float, float]:
        """Screen centre of a slot in a chest-style screen with `rows` container rows.
        Slots 0..rows*9-1 = container, then 27 player main slots, then 9 hotbar slots."""
        _, _, w, h = self.gui()
        img_h = 114 + rows * 18
        left, top = (w - 176) // 2, (h - img_h) // 2
        if slot < rows * 9:
            sx, sy = 8 + (slot % 9) * 18, 18 + (slot // 9) * 18
        elif slot < rows * 9 + 27:
            s = slot - rows * 9
            sx, sy = 8 + (s % 9) * 18, rows * 18 + 31 + (s // 9) * 18
        else:
            s = slot - rows * 9 - 27
            sx, sy = 8 + s * 18, rows * 18 + 89
        return self.gui_xy(left + sx + 8, top + sy + 8)

    def player_inv_slot_xy(self, slot: int) -> tuple[float, float]:
        """Screen centre of a slot in the player's own inventory screen (E). Slots: 9..35 main, 0..8 hotbar."""
        _, _, w, h = self.gui()
        left, top = (w - 176) // 2, (h - 166) // 2
        if 9 <= slot <= 35:
            s = slot - 9
            sx, sy = 8 + (s % 9) * 18, 84 + (s // 9) * 18
        elif 0 <= slot <= 8:
            sx, sy = 8 + slot * 18, 142
        else:
            raise ValueError(slot)
        return self.gui_xy(left + sx + 8, top + sy + 8)

    def open_screen(self, action, name="ContainerScreen", timeout=10):
        """Run `action` (e.g. a chat command or use()) and wait until the CLIENT shows a new `name` screen: an older
        entry of the same name (a screen from before) doesn't count."""
        n = len(self.g.screens)
        action()
        deadline = time.time() + timeout
        while not any(sc == name for sc in self.g.screens[n:]):
            if time.time() > deadline:
                raise AssertionError(f"{self.name}: no new {name} after the action; screens {self.g.screens[-6:]}")
            self.page.wait_for_timeout(100)
        self.page.wait_for_timeout(300)

    def move(self, src_xy, dst_xy):
        """Pick up from one slot and put down in another with two plain clicks (more dependable under load than a
        shift-click, whose modifier the slow software-rendered client can miss right after a screen opens)."""
        self.click(src_xy)
        self.click(dst_xy)

    def click_until(self, xy, done, tries=3, **kw):
        """A setup click that must land (slow frames under load can swallow one): click, check `done()`, retry."""
        for _ in range(tries):
            self.click(xy, **kw)
            # many clicks toggle (pick up / put down): only retry once this one surely didn't land
            for _ in range(15):
                if done():
                    return
                self.page.wait_for_timeout(100)
        raise AssertionError(f"{self.name}: click at {xy} had no effect after {tries} tries")

    def gui(self) -> tuple[int, float, int, int]:
        return gui_geometry(self.g)

    def gui_xy(self, gx, gy) -> tuple[float, float]:
        """Page (CSS) coordinates of GUI pixel (gx, gy)."""
        scale, density, _, _ = self.gui()
        return (gx * scale / density, gy * scale / density)

    def screen_xy(self, px, py, w=176, h=166) -> tuple[float, float]:
        """Screen centre of the slot whose top-left is (px, py) in a w×h vanilla container screen."""
        _, _, gw, gh = self.gui()
        left, top = (gw - w) // 2, (gh - h) // 2
        return self.gui_xy(left + px + 8, top + py + 8)

    ANVIL_SLOTS = {0: (27, 47), 1: (76, 47), 2: (134, 47)}          # first, second, result

    def anvil_xy(self, slot: int) -> tuple[float, float]:
        """0/1 = inputs, 2 = result; 3.. = player main (3+i, i=0..26), then hotbar (30+i)."""
        if slot in self.ANVIL_SLOTS:
            return self.screen_xy(*self.ANVIL_SLOTS[slot])
        i = slot - 3
        return self.screen_xy(8 + (i % 9) * 18, 84 + (i // 9) * 18) if i < 27 else self.screen_xy(8 + (i - 27) * 18, 142)

    def click(self, xy, button="left", shift=False, double=False):
        """A click in a GUI screen. Waits until the game has released the mouse (pointer lock): right after a screen
        opens the lock can linger for a frame or two, and a click then goes to the game, not the GUI."""
        # the server may have opened the screen before the (slow, software-rendered) client shows it: wait for the
        # client's own screen, or the click lands in the world
        deadline = time.time() + 8
        while time.time() < deadline:
            cur = self.g.screens[-1] if self.g.screens else "-"
            if cur not in ("-", "ChatScreen"):
                break
            self.page.wait_for_timeout(50)
        stable = 0
        for i in range(60):                       # released AND still released 100 ms later
            stable = stable + 1 if not self.locked() else 0
            if stable >= 2:
                break
            if i == 10:
                # a GUI is open but the page still holds pointer lock (seen after reopening a screen from chat in
                # headless Chromium): a click would land outside the window (slot -999). Release it like a user would
                # by moving the mouse out of the lock. Tracked as a client check in docs/QOL2-PLAN.md § E.
                self.g.js("() => document.exitPointerLock && document.exitPointerLock()")
            self.page.wait_for_timeout(50)
        self._pos = xy
        if shift:
            # the client samples key state per frame (software rendering = slow frames): hold Shift across frames
            self.page.keyboard.down("Shift")
            self.page.wait_for_timeout(600)
        # after the game had the mouse locked, its cursor only follows absolute moves again once it sees a few:
        # move, nudge, move back (else the click can land at the old/centre position, outside the GUI: slot -999)
        self.page.mouse.move(*xy)
        self.page.wait_for_timeout(100)
        self.page.mouse.move(xy[0] + 2, xy[1] + 1)
        self.page.wait_for_timeout(60)
        self.page.mouse.move(*xy)
        self.page.wait_for_timeout(100)
        if double:
            self.page.mouse.dblclick(*xy, button=button)
        else:
            self.page.mouse.click(*xy, button=button)
        if shift:
            self.page.wait_for_timeout(600)
            self.page.keyboard.up("Shift")
        self.page.wait_for_timeout(350)

    def screenshot(self, name: str) -> Path:
        out = stack_mod.STACK / "shots"
        out.mkdir(exist_ok=True)
        p = out / f"{name}.png"
        self.page.screenshot(path=str(p))
        return p


# Test pages draw at most ~30 frames a second. Headless Chromium composites every page's frames in software in its one
# browser process: two game pages animating at full rate (a gun in hand animates every frame) outran it, the frame
# backlog grew by ~15 MB/s and the browsers stopped answering input (found 2026-12-15, bisected with a rAF throttle).
# Players never run two game pages on a software compositor, so this is a test-machine limit, not a game one.
# Every loop on the page runs in the frames the cap lets through (t === last): with one shot per frame for all of them, a
# second loop (a test's frame counter) took every frame once the game came back from its idle limit, and the game stood
# still for good (12-27; test_harness_frame_cap.py).
FRAME_CAP_JS = """(() => { const raf = window.requestAnimationFrame.bind(window); let last = 0;
  const capped = cb => raf(t => { if (t !== last && t - last < 30) { capped(cb); return; } last = t; cb(t); });
  window.requestAnimationFrame = capped; })();"""


def cap_frames(ctx):
    if os.environ.get("SMP_UNCAP") in ("1", "2"):     # frame-time measurements (TV spike): one page, no cap
        return ctx
    ctx.add_init_script(FRAME_CAP_JS)
    return ctx


SLOW_JS = """(ms) => { window.__burn = ms; window.__slowFrames = 0; if (window.__slowed) return; window.__slowed = true;
  const raf = window.requestAnimationFrame;
  window.requestAnimationFrame = f => raf.call(window, t => { const end = performance.now() + window.__burn;
    while (performance.now() < end); window.__slowFrames++; f(t); }); }"""


def slow_frames(page, ms: float) -> float:
    """Every frame of the game takes at least this many ms more, until the page is reloaded or this is called with 0.
    Returns the frames a second measured over 1.5 s, and fails when they aren't as slow as asked: a loop beside the
    game's (as this was at first) shares FRAME_CAP_JS's one slot with it and at times never got a turn, unnoticed
    (12-27). Not the browser's CPU throttle: with it at 6x a tab was at 9 GB when the PC ran out of memory."""
    page.evaluate(SLOW_JS, ms)
    page.wait_for_timeout(300)
    n0, t0 = page.evaluate("() => [window.__slowFrames, performance.now()]")
    page.wait_for_timeout(1500)
    n1, t1 = page.evaluate("() => [window.__slowFrames, performance.now()]")
    fps = (n1 - n0) / (t1 - t0) * 1000
    assert fps > 0, "the game draws no frames through this"
    assert not ms or fps <= 1050 / ms, f"asked for {ms} ms more a frame (at most {1000 / ms:.1f} a second), measured {fps:.1f}"
    return round(fps, 1)


def gui_geometry(g) -> tuple[int, float, int, int]:
    """(GUI scale, canvas pixels per CSS px, GUI width, GUI height) from a page's live canvas. Vanilla's automatic GUI
    scale is picked from the canvas' real pixels, and webcraft draws a weak GPU's canvas below 1 px per CSS px
    (7852f0e: 1182x665 for a 1280x720 page, so GUI scale 2): fixed GUI_SCALE maths clicked the wrong slots."""
    cw, ch, css = g.js("() => { const c = document.getElementById('game_frame');"
                       " return c ? [c.width, c.height, c.clientWidth || c.width] : [0, 0, 0]; }")
    if not cw:
        return GUI_SCALE, 1.0, VIEW[0] // GUI_SCALE, VIEW[1] // GUI_SCALE
    scale = 1
    while scale < cw and scale < ch and cw // (scale + 1) >= 320 and ch // (scale + 1) >= 240:
        scale += 1
    return scale, cw / css, -(-cw // scale), -(-ch // scale)


class QolEnv:
    """What a QoL test gets: the stack, console, scene builder, brand checker, and players booted on first use."""

    def __init__(self, stack: QolStack, browser):
        self.stack, self.browser = stack, browser
        self.con = stack.console
        self.scene = Scene(self.con)
        self.brand = Brand()
        self._drivers: dict[str, Driver] = {}
        self._contexts = []

    def player(self, name: str) -> Driver:
        """A logged-in browser player, in the world (booted once per session)."""
        if name in self._drivers:
            try:
                st = self.con.player(name)          # still on the server? (a kick would fail every later test)
                if st.get("dead"):
                    self._respawn(name)             # killed by an earlier test (a stray shot, a blast)
                return self._drivers[name]
            except (HarnessError, AssertionError):
                self.forget(name)                   # dropped (timed out, kicked) or stuck dead: boot them again
        from conftest import Game
        uid = next(u for u, n in PLAYERS if n == name)
        # software-rendered clients sometimes stall while booting next to two others: one retry in a fresh context
        for attempt in (1, 2):
            ctx = cap_frames(self.browser.new_context(viewport={"width": VIEW[0], "height": VIEW[1]}))
            ctx.add_cookies([self.stack.cookie(uid)])
            g = Game(ctx.new_page(), self.stack.base)
            g.open()
            try:
                g.wait_until(lambda: g.in_world, f"{name} being in the world")
                self._contexts.append(ctx)
                break
            except AssertionError:
                ctx.close()
                if attempt == 2:
                    raise
        g.page.wait_for_timeout(2500)
        d = Driver(g, name, self.con)
        self._drivers[name] = d
        self.con.test("state", "card", name, "known")   # no how-it-works card over an unrelated test (test_howto.py wants them)
        return d

    def _respawn(self, name: str) -> None:
        """Press Respawn on the death screen (vanilla: it enables after a second), then wait until they're alive."""
        d = self._drivers[name]
        scale, dens, gw, gh = gui_geometry(d.g)
        deadline = time.time() + 15
        while self.con.player(name).get("dead"):
            if time.time() > deadline:
                raise AssertionError(f"{name} stayed dead")
            d.page.mouse.click(gw / 2 * scale / dens, (gh / 4 + 72 + 10) * scale / dens)
            d.page.wait_for_timeout(700)
        d.page.wait_for_timeout(1500)

    def park_all(self) -> None:
        """Close every booted smp player (they come back on the next player(name)): the deathmatch tests boot their
        own browsers, and five game pages on one software compositor starved a gun pack reload into a time-out kick."""
        for name in list(self._drivers):
            self.forget(name)

    def forget(self, name: str) -> None:
        """Close a booted player's browser (a test that logs the same account in elsewhere, e.g. as a phone, takes the
        session over); the next player(name) boots a fresh one."""
        d = self._drivers.pop(name, None)
        if d is None:
            return
        ctx = d.g.page.context
        if ctx in self._contexts:
            self._contexts.remove(ctx)
        try:
            ctx.close()
        except Exception:
            pass

    def restart_server(self, timeout=180, hard=False, between=None):
        """Stop and start Paper with the same world (persistence tests). Browser players fall back to the limbo and
        smp-return brings them back, like in production. Waits until every booted player is back.
        hard=True: kill -9 instead of /stop (a power cut: no save on the way down).
        between: called with the server's folder while it is down (a file as an older version left it)."""
        if hard:
            self.stack.procs["paper"].p.kill()
            self.stack.procs["paper"].p.wait(30)
        else:
            self.stack.procs["paper"].stop("stop", timeout=90)
        if between:
            from stack import STACK
            between(STACK / "paper")
        self.stack.start_paper()
        self.con = Console(self.stack.procs["paper"])
        self.stack.console = self.con
        self.scene.con = self.con
        for d in self._drivers.values():
            d.con = self.con
        self.con.test("echo")
        if hard:
            # nothing was saved on the way down, so the world is as old as its last autosave: the difficulty and game
            # rules set at stack start were gone (the template world is peaceful), and three gun tests later in the
            # same shard could not summon a husk (full suite 2026-12-22)
            for cmd in QUIET_WORLD:
                self.con.run(cmd)
        deadline = time.time() + timeout
        while True:
            m = self.con.run("list", expect=r"There are (\d+) of a max")
            if int(m.group(1)) >= len(self._drivers):
                break
            if time.time() > deadline:
                raise AssertionError("players didn't come back after the restart")
            time.sleep(2)
        time.sleep(2)

    def override(self, settings: dict):
        """Context manager: merge {"a.b": value} into the test private config, `smppolish reload`, restore after."""
        import contextlib

        @contextlib.contextmanager
        def cm():
            priv = self.stack.private
            original = priv.read_text()
            cfg = yaml.safe_load(original) or {}
            for path, value in settings.items():
                *parents, leaf = path.split(".")
                node = cfg
                for part in parents:
                    node = node.setdefault(part, {})
                node[leaf] = value
            priv.write_text(yaml.safe_dump(cfg, sort_keys=False, allow_unicode=True))
            self.con.run("smppolish reload", expect="reloaded")
            try:
                yield
            finally:
                priv.write_text(original)
                self.con.run("smppolish reload", expect="reloaded")
        return cm()

    def ledger(self, box: Box) -> Ledger:
        return Ledger(self.con, box)

    def close(self):
        for c in self._contexts:
            try:
                c.close()
            except Exception:
                pass
