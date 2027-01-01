"""/plots/ from a player's side (docs/PLOTWORLD-PLAN.md § 4): a real browser on the real gateway, and behind it the plot
server's own waiting script (plots/run.sh) with the real Paper. Nothing runs when the player opens the page.

Pictures go to $SMP_SHOTS when it is set.
"""
from __future__ import annotations

import hashlib
import json
import os
import subprocess
import sys
import tarfile
import time
from pathlib import Path

import pytest

import plotstack
import stack as stack_mod
from conftest import SITE, Game
from plotstack import G, write_plots
from qol_fixtures import Console

SMP = Path(__file__).resolve().parents[2]
pytestmark = pytest.mark.skipif(os.environ.get("SMP_SKIP_SERVER") == "1", reason="SMP_SKIP_SERVER=1")
NAME = stack_mod.PLAYER_NAME
SECRET = "p" * 40
BELL = 18599                      # plots/bell.py's port in this test

PING = """#!{py}
# mc-monitor's part: does Minecraft answer?
import asyncio, sys
sys.path.insert(0, {gateway!r})
from smpgate.plots import answers
sys.exit(0 if asyncio.run(answers("127.0.0.1", {port})) else 1)
"""
START = """#!/bin/bash
# the image's part: puts the pinned plugin in, starts Minecraft with a console
cp {fawe} {folder}/plugins/FastAsyncWorldEdit-Paper-2.16.3.jar
cd {folder} && exec {java} <>{console}
"""


class PageStack(stack_mod.Stack):
    """The plot server asleep behind the real gateway and proxy; no smp (nobody here goes there)."""

    def __init__(self, site):
        super().__init__(site)
        self.ports["plots"] = stack_mod.free_port()
        self.box = stack_mod.STACK / "plots-box"
        self.folder = stack_mod.STACK / "plots"

    def write_configs(self):
        super().write_configs()
        v = stack_mod.STACK / "velocity" / "velocity.toml"
        v.write_text(v.read_text().replace('plots = "plots:25565"', f'plots = "127.0.0.1:{self.ports["plots"]}"'))
        write_plots(self.folder, self.ports["plots"], self.forwarding)

    def start_paper(self):
        """In its place: the plot server's container."""
        subprocess.run(["rm", "-rf", str(self.box)], check=True)
        for d in ("wake", "state", "backups", "bin"):
            (self.box / d).mkdir(parents=True)
        os.mkfifo(self.box / "console")
        fawe = stack_mod.STACK / "jars" / "FastAsyncWorldEdit.jar"
        for name, text in (
                ("mc-monitor", PING.format(py=SMP / "gateway/.venv/bin/python", gateway=str(SMP / "gateway"), port=self.ports["plots"])),
                ("rcon-cli", "#!/bin/bash\nexit 1\n"),
                ("start", START.format(fawe=fawe, folder=self.folder, console=self.box / "console", java=" ".join(plotstack.java_args())))):
            (self.box / "bin" / name).write_text(text)
            (self.box / "bin" / name).chmod(0o755)
        env = plotstack.java_env(self.ports, SMP_BOT_SECRET=SECRET, SMP_PLOTS_IDLE_MINUTES="10")
        env.update(PATH=f"{self.box / 'bin'}:{env['PATH']}", PLOTS_WAKE=str(self.box / "wake/plots"), PLOTS_BELL_PORT=str(BELL), PLOTS_STATE=str(self.box / "state/state"),
                   PLOTS_DATA=str(self.folder), PLOTS_BACKUPS=str(self.box / "backups"), PLOTS_START=str(self.box / "bin/start"),
                   PLOTS_FAWE=str(fawe), FAWE_SHA512=hashlib.sha512(fawe.read_bytes()).hexdigest(), UID_GID=f"{os.getuid()}:{os.getgid()}",
                   SLEEPER_ROOM_MB="0")                  # this PC's free memory is not what is tested
        proc = self.procs["plots"] = stack_mod.Proc("plots", ["/bin/bash", str(SMP / "plots/run.sh")], stack_mod.STACK, env=env)

        def send(cmd):
            with open(self.box / "console", "w") as f:
                f.write(cmd + "\n")
        proc.send = send
        self.console = Console(proc)

    def state(self) -> str:
        return (self.box / "state/state").read_text().split(" ")[0]

    def until(self, word, timeout=120):
        end = time.time() + timeout
        while self.state() != word:
            assert time.time() < end, f"never {word}, still {self.state()}"
            time.sleep(0.2)


@pytest.fixture(scope="module")
def s():
    st = PageStack(SITE)
    env = {"PLOTS_LIVE": "1", "PLOTS_SERVER": "127.0.0.1", "PLOTS_PORT": str(st.ports["plots"]),
           "PLOTS_BELL": f"http://127.0.0.1:{BELL}", "PLOTS_EVENT_SECRET": SECRET}
    old = {k: os.environ.get(k) for k in env}
    os.environ.update(env)
    try:
        st.start()
        yield st
    finally:
        st.stop()
        st.procs["plots"].stop()                 # TERM, like docker compose stop: it saves and leaves
        for k, v in old.items():
            os.environ.pop(k) if v is None else os.environ.__setitem__(k, v)


@pytest.fixture
def tab(browser, s):
    ctx = browser.new_context(viewport={"width": 1280, "height": 720})
    ctx.add_cookies([s.cookie()])
    yield Game(ctx.new_page(), s.base)
    ctx.close()


def shot(g, name):
    if os.environ.get("SMP_SHOTS"):
        g.page.screenshot(path=f"{os.environ['SMP_SHOTS']}/{name}.png")


def waiting_page(g):
    g.open("/plots/")
    assert "waking up the plots" in g.page.inner_text("body").lower()
    g.page.wait_for_function("/^\\d+ s/.test(document.getElementById('plots-wait').textContent)", timeout=5000)


def test_opening_the_page_wakes_it_and_lets_the_player_in(s, tab):
    assert s.state() == "asleep"
    t0 = time.time()
    waiting_page(tab)
    tab.page.wait_for_timeout(3000)
    shot(tab, "1-waiting")
    s.until("starting", 10)
    tab.wait_until(lambda: tab.in_world, "being on the plot server", 400000)
    print(f"\nfrom the click to the plot: {time.time() - t0:.0f} s")
    assert s.state() == "running"
    plots = s.console.test("state", "plots")["plots"]
    assert [p["owner"] for p in plots] == [NAME]
    at = s.console.player(NAME)
    assert at["world"] == "plots" and at["gamemode"] == "CREATIVE"
    said = [m["key"] for m in s.console.logs("SMPMSG") if m["to"] == NAME]
    assert "plot-welcome" in said
    tab.page.wait_for_timeout(2500)
    shot(tab, "2-arrival")


def test_what_the_plots_look_like(s, tab):
    tab.open("/plots/")                                  # it is up: straight into the game, no waiting page
    assert "waking up" not in tab.page.inner_text("body").lower()
    tab.wait_until(lambda: tab.in_world, "being on the plot server", 400000)
    run = s.console.run
    run("gamerule random_tick_speed 0")                  # grass under the walls turns to dirt in its own time
    run(f"tp {NAME} 40 {G + 1} 40")
    tab.page.wait_for_timeout(1000)
    for line in ("//pos1 40,64,12", "//pos2 60,75,32", "//walls 70%stone_bricks,30%mossy_stone_bricks", "//desel"):
        type_line(tab, line)
        tab.page.wait_for_timeout(1500)
    n = s.console.test("state", "plot-digest", 40, 64, 12, 60, 75, 32)["blocks"]
    assert n == 80 * 12, "typed into the real chat, the walls stand"
    type_line(tab, "/gamemode spectator")                # (not hers to use: nothing happens)
    assert s.console.player(NAME)["gamemode"] == "CREATIVE"
    run(f"tp {NAME} 127.5 {G + 1} 30.5 -90 25")
    tab.page.wait_for_timeout(2500)
    shot(tab, "3-border")
    run(f"gamemode spectator {NAME}")
    run(f"tp {NAME} 75 90 -22 30 28")
    tab.page.wait_for_timeout(6000)
    shot(tab, "4-from-above")
    run(f"gamemode creative {NAME}")


def type_line(g, line):
    g.page.keyboard.press("t")
    g.page.wait_for_timeout(500)
    g.page.keyboard.type(line)
    g.page.keyboard.press("Enter")
    g.page.wait_for_timeout(500)


def test_it_goes_back_to_sleep_with_a_backup_and_wakes_again(s, tab):
    before = s.console.test("state", "plot-digest", 0, -64, 0, 127, 319, 127)
    assert s.state() == "running"
    end = time.time() + 30
    while s.console.run("list", expect=r"There are (\d+) of").group(1) != "0":
        assert time.time() < end
        time.sleep(1)
    time.sleep(7)                                        # (it looks every five seconds)
    s.console.clock(610)                                 # ten minutes with nobody on
    s.until("asleep", 60)
    file, = (s.box / "backups").glob("plots-*.tar.gz")
    subprocess.run([sys.executable, str(SMP / "tools/plots_backup.py"), "check", str(file)], check=True)
    with tarfile.open(file) as t:
        assert not [n for n in t.getnames() if n.endswith(".jar")]
        assert json.load(t.extractfile("./plugins/SmpPolish/plots.json"))
    waiting_page(tab)
    tab.wait_until(lambda: tab.in_world, "being on the plot server again", 400000)
    assert s.console.test("state", "plot-digest", 0, -64, 0, 127, 319, 127) == before
    assert len(s.console.test("state", "plots")["plots"]) == 1, "the same plot, not another one"
