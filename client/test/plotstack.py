"""The plot server for tests (docs/PLOTWORLD-PLAN.md): a real Paper with the settings of docker-compose.yml's `plots` service,
the real smp-polish and the pinned FastAsyncWorldEdit, behind the real Velocity. `PlotStack` adds the real gateway's upload
code (buildgate.py), so /build save goes all the way."""
from __future__ import annotations

import json
import os
import shutil
import time
import urllib.request
from pathlib import Path

import yaml

import stack as stack_mod
from mcclient import McClient
from qol_fixtures import Console, install_tab

SMP = Path(__file__).resolve().parents[2]
SECRET = "p" * 40
HOST = "plots.build"
FAWE_URL = "https://cdn.modrinth.com/data/z4HZZnLr/versions/lmHhJ4ZF/FastAsyncWorldEdit-Paper-2.16.3.jar"
FAWE_SHA256 = "ee8c30a18bfc0909cb708f45a6d33c64c3e47b48b5b10d98673987b2cbdc3bce"   # (the compose file pins the sha512)
G, PITCH, SIZE = 63, 144, 128                       # PlotGrid: the grass, plot + road, plot


def compose_env() -> dict[str, str]:
    env = yaml.safe_load((SMP / "docker-compose.yml").read_text())["services"]["plots"]["environment"]
    return {k: str(v) for k, v in env.items()}


# itzg's names for server.properties (the ones the service sets)
PROPS = {"MOTD": "motd", "LEVEL": "level-name", "SEED": "level-seed", "LEVEL_TYPE": "level-type", "GENERATOR_SETTINGS": "generator-settings",
         "ENFORCE_SECURE_PROFILE": "enforce-secure-profile", "MODE": "gamemode", "FORCE_GAMEMODE": "force-gamemode",
         "DIFFICULTY": "difficulty", "GENERATE_STRUCTURES": "generate-structures", "SPAWN_MONSTERS": "spawn-monsters",
         "SPAWN_ANIMALS": "spawn-animals", "SPAWN_NPCS": "spawn-npcs", "ALLOW_NETHER": "allow-nether", "ALLOW_FLIGHT": "allow-flight",
         "PVP": "pvp", "MAX_PLAYERS": "max-players", "VIEW_DISTANCE": "view-distance", "SIMULATION_DISTANCE": "simulation-distance",
         "SPAWN_PROTECTION": "spawn-protection", "ENABLE_WHITELIST": "white-list", "ONLINE_MODE": "online-mode"}


def write_plots(folder: Path, port: int, forwarding: str, fresh: bool = True) -> None:
    """The server folder, the way the container builds it from docker-compose.yml and plots/config."""
    stack_mod.JARS["FastAsyncWorldEdit.jar"] = (FAWE_URL, FAWE_SHA256)
    stack_mod.fetch_jars()
    if fresh:
        shutil.rmtree(folder, ignore_errors=True)
    (folder / "config").mkdir(parents=True, exist_ok=True)
    (folder / "eula.txt").write_text("eula=true\n")
    env = compose_env()
    props = {PROPS[k]: v.lower() if v in ("TRUE", "FALSE") else v for k, v in env.items() if k in PROPS}
    props.update({"server-port": str(port), "server-ip": "127.0.0.1"})
    (folder / "server.properties").write_text("".join(f"{k}={v.replace(':', chr(92) + ':')}\n" for k, v in props.items()))
    conf = SMP / "plots" / "config"
    (folder / "config" / "paper-global.yml").write_text(
        (conf / "config" / "paper-global.yml").read_text().replace("${CFG_FORWARDING_SECRET}", forwarding))
    for f in ("help.yml", "bukkit.yml", "spigot.yml"):
        (folder / f).write_text((conf / f).read_text())
    private = yaml.safe_load((SMP / "plots" / "polish.yml").read_text())
    # the bots type faster than anyone could (12 commands in 4 s is the limit for people: season-guard, its own tests)
    private["season-guard"] = {"commands": {"commands": 100000}}
    (stack_mod.STACK / "plots-polish.yml").write_text(yaml.safe_dump(private))
    plugins = folder / "plugins"
    plugins.mkdir(exist_ok=True)
    install_tab(plugins)
    shutil.copytree(conf / "plugins", plugins, dirs_exist_ok=True)
    shutil.copy(stack_mod.STACK / "jars" / "FastAsyncWorldEdit.jar", plugins / "FastAsyncWorldEdit-Paper-2.16.3.jar")
    shutil.copy(stack_mod.build_polish(), plugins / "smp-polish.jar")


def java_env(ports: dict, **more: str) -> dict[str, str]:
    env = dict(os.environ, SMP_POLISH_PRIVATE=str(stack_mod.STACK / "plots-polish.yml"), SMP_POLISH_TEST="1", SMP_BOT_SECRET=SECRET,
               SMP_BUILDS_URL=f"http://127.0.0.1:{ports['gateway']}/internal/schematics/save", SMP_PLOTS_IDLE_MINUTES="0")
    env.update(more)
    return env


def java_args() -> list[str]:
    mem = compose_env()["MEMORY"].split(":-")[-1].rstrip("}")
    return [stack_mod.JAVA, f"-Xms{mem}", f"-Xmx{mem}", "-XX:+UseG1GC", "-jar", str(stack_mod.STACK / "jars" / "paper.jar"), "--nogui"]


class PlotStack(stack_mod.Stack):
    def __init__(self, site: Path):
        super().__init__(site)
        self.ports["plots"] = stack_mod.free_port()
        self.folder = stack_mod.STACK / "plots"

    def write_configs(self):
        super().write_configs()
        v = stack_mod.STACK / "velocity" / "velocity.toml"
        v.write_text(v.read_text().replace('plots = "plots:25565"', f'plots = "127.0.0.1:{self.ports["plots"]}"'))
        write_plots(self.folder, self.ports["plots"], self.forwarding)

    def start_plots(self, **env: str) -> Console:
        old = stack_mod.STACK / "plots.log"
        if old.exists():                                       # every start keeps its own log
            old.rename(stack_mod.STACK / f"plots-before-{time.time():.0f}.log")
        self.procs["plots"] = stack_mod.Proc("plots", java_args(), self.folder, env=java_env(self.ports, **env), stdin=True)
        self.procs["plots"].wait_for("Done (", timeout=600)
        self.console = Console(self.procs["plots"])
        return self.console

    def start(self):
        stack_mod.STACK.mkdir(exist_ok=True)
        stack_mod.fetch_jars()
        for f in [*stack_mod.STACK.glob("builds.db*"), *stack_mod.STACK.glob("plots*.log")]:
            f.unlink()
        shutil.rmtree(stack_mod.STACK / "schematics", ignore_errors=True)
        self.write_configs()
        self.procs["gateway"] = stack_mod.Proc("gateway", [
            str(SMP / "gateway/.venv/bin/python"), str(Path(__file__).with_name("buildgate.py")), str(self.ports["gateway"]),
            str(stack_mod.STACK / "builds.db"), SECRET], stack_mod.STACK)
        self.procs["gateway"].wait_for("Running on", 30)
        self.start_plots()
        self.start_velocity()

    def ctl(self, what: str, uid: str, name: str) -> None:
        url = f"http://127.0.0.1:{self.ports['gateway']}/ctl/{what}?uid={uid}&name={name}"
        assert json.load(urllib.request.urlopen(urllib.request.Request(url, method="POST"), timeout=10))["name"] == name

    def join(self, name: str) -> McClient:
        c = McClient(self.ports["velocity"], name, host=HOST)
        assert c.loaded.wait(60), f"{name} did not get in: {c.kicked}"
        time.sleep(1.5)
        return c
