"""A memory kill after a heavy settings change (owner 12-24, iPhone Safari: maxed graphics + a heavy shader pack ran it out
of memory, the tab was killed and reloaded with the heavy settings still saved). No frame fails in a memory kill, so the
frame-loop safety net (SmpRecover) never acted; overlay SmpCrashRecover does, at the next boot, from smp-crash.js's
verdict (the last page died without closing). And a phone asks before High or a shader pack (overlay SmpHeavy).

The kill is the real thing: the page's renderer process gets SIGKILL (no pagehide, no unload handlers, like iOS killing a
tab for memory), then a new page in the same browser profile loads the game.
- desktop: a proven Medium + pack survives an unrelated crash untouched; High then a crash: rolled back to Medium (step 1);
  crash again: pack off (step 2); again: Low (step 3); again: nothing changes (no loop); proven again, then a crash with no
  change: untouched. High and a pack go on without a question on a desktop.
- phone (iPhone, touch, 844x390): High and a pack each ask first (no keeps it, yes turns it on); then a kill: both undone
  back to what the phone had proven, one line inside the crash card."""
import json
import os
import signal
import time

import pytest

from conftest import Game
from qol_fixtures import PLAYERS, chat_lines, gui_geometry, stack_mod

UID, NAME = PLAYERS[2]
SHOTS = stack_mod.STACK / "shots" / "oom"
OPTIONS_KEY = "mc:/options.txt"
IPHONE_UA = ("Mozilla/5.0 (iPhone; CPU iPhone OS 18_0 like Mac OS X) AppleWebKit/605.1.15 (KHTML, like Gecko) "
             "Version/18.0 Mobile/15E148 Safari/604.1")
PROVEN_MS = 20000                      # tests: "proven" after 20 s in a world (the game: 10 min)
PRESET_NOTCH = {"fast": 0, "fancy": 1, "fabulous": 2}
PRESET_NOTCHES = 4
# the player dismisses the crash card at once (in the same task it appears in: before the game can write into it)
HIDE_CARD = """new MutationObserver((ms, o) => { if (document.getElementById('smp-crash') && window.__smpCrash) {
  window.__smpCrash.hide(); window.__smpCardHidden = true; o.disconnect(); } }).observe(document, { childList: true, subtree: true });"""


# the iPhone home-screen tip (smp-touch.js), watched all the time: it must never overlap one of our cards, and never show
# over a menu (the Shader Packs search box sits right under it), nor over the touch layer's top buttons. window.__tipBad: what went wrong.
TIP_CARDS = ["smp-crash", "smp-perf", "smp-open", "smp-voice-choice"]
WATCH_TIP = """(() => { const cards = %s; window.__tipBad = [];
  const hit = (a, b) => a.left < b.right && b.left < a.right && a.top < b.bottom && b.top < a.bottom;
  setInterval(() => { const t = document.getElementById('st-home-tip'); if (!t) { return; }
    const r = t.getBoundingClientRect();
    cards.forEach((id) => { const c = document.getElementById(id); if (c && hit(r, c.getBoundingClientRect())) {
      window.__tipBad.push('over #' + id); } });
    const bar = document.querySelector('#smp-touch .st-top'), br = bar && bar.getBoundingClientRect();
    if (br && br.height > 0 && hit(r, br)) { window.__tipBad.push('over the touch top buttons'); }
    const touch = document.getElementById('smp-touch');
    if (touch && !touch.classList.contains('st-playing')) { window.__tipBad.push('over a menu'); } }, 100); })();""" % json.dumps(TIP_CARDS)


def first_pack(qol) -> str:
    manifest = json.loads((qol.stack.site / "smp-packs" / "manifest.json").read_text())
    return manifest["shaderpacks"][0]["file"]


def _renderers() -> dict:
    """This test process's Chromium renderer processes and their resident memory (Chromium rewrites its process title
    into one space-separated string, so the flag is matched as a substring)."""
    me, out = os.getpid(), {}
    for pid in os.listdir("/proc"):
        if not pid.isdigit():
            continue
        try:
            if b"--type=renderer" not in open(f"/proc/{pid}/cmdline", "rb").read():
                continue
            chain = int(pid)
            while chain > 1 and chain != me:
                st = open(f"/proc/{chain}/stat").read()
                chain = int(st[st.rindex(")") + 2:].split()[1])
            if chain == me:
                out[int(pid)] = int(open(f"/proc/{pid}/statm").read().split()[1]) * os.sysconf("SC_PAGE_SIZE")
        except (OSError, ValueError, IndexError):
            pass
    return out


def kill_renderer(page) -> int:
    """SIGKILL the renderer of `page`: found as the one whose memory grows when this page touches 256 MB right now (other
    players' pages live in other renderers and don't grow by 100 MB within the same half second). Asked twice at most."""
    for attempt in range(3):
        before = _renderers()
        page.evaluate("() => { const a = new Uint8Array(256 << 20); for (let i = 0; i < a.length; i += 4096) { a[i] = 1; }"
                      " (window.__smpKillMark = window.__smpKillMark || []).push(a); }")
        time.sleep(0.3)
        after = _renderers()
        grown = [p for p in after if p in before and after[p] - before[p] > 100 << 20]
        if len(grown) == 1:
            os.kill(grown[0], signal.SIGKILL)
            return grown[0]
    raise AssertionError(f"can't tell this page's renderer: {before} -> {after}")

class Browser:
    """One browser profile (desktop or phone); pages come and go in it like reloads after a kill."""

    def __init__(self, qol, phone=False, proven_ms=PROVEN_MS):
        self.qol = qol
        qol.forget(NAME)
        if phone:
            self.ctx = qol.browser.new_context(viewport={"width": 844, "height": 390}, is_mobile=True, has_touch=True,
                                               user_agent=IPHONE_UA)
        else:
            self.ctx = qol.browser.new_context(viewport={"width": 1280, "height": 720})
        self.ctx.add_cookies([qol.stack.cookie(UID)])
        self.ctx.add_init_script(f"window.__smpCrashTest = true; window.__smpRecoverStableMs = {int(proven_ms)};")
        self.ctx.add_init_script(WATCH_TIP)
        self.phone = phone
        self.g = None
        manifest = json.loads((qol.stack.site / "smp-packs" / "manifest.json").read_text())
        self.packs = [x["file"] for x in manifest["shaderpacks"]]

    def boot(self):
        """A new page (after a kill: the reload), in the world, the boot check done."""
        self.g = Game(self.ctx.new_page(), self.qol.stack.base)
        self.g.open()
        self.g.wait_until(lambda: self.g.in_world, f"{NAME} in the world", 240000)
        self.g.wait_until(lambda: self.logged("[smp] crash recover: boot check"), "the boot check", 30000)
        if self.phone:                                   # first time on a phone: voice asks how it should work
            self.g.page.wait_for_timeout(2500)
            r = self.g.js("""() => { const b = document.querySelector('#smp-voice-choice [data-mode=vad]');
                if (!b) { return null; } const r = b.getBoundingClientRect(); return [r.left + r.width / 2, r.top + r.height / 2]; }""")
            if r:
                self.g.page.touchscreen.tap(r[0], r[1])
                self.g.wait_until(lambda: self.g.js("() => !document.getElementById('smp-voice-choice')"), "the choice closes", 5000)
        return self

    def kill(self):
        """The renderer process dies (SIGKILL, what a memory kill does): no pagehide, no unload handlers, the alive record
        stays. (CDP's Page.crash never answers, so Playwright would wait forever.)"""
        kill_renderer(self.g.page)
        deadline = time.time() + 10
        while not self.g.crashed and time.time() < deadline:   # (the page's own timers died with it; any call on the
            self.ctx.cookies()                                  # context lets Playwright deliver the crash event)
            time.sleep(0.2)
        assert self.g.crashed, "the page didn't crash"
        try:
            self.g.page.close()
        except Exception:
            pass

    def close(self):
        self.ctx.close()

    # ---- state
    def logged(self, text) -> bool:
        return any(text in c for c in self.g.console)

    def steps(self):
        return [c for c in self.g.console if "[smp] crash recover step" in c]

    def options(self) -> dict:
        t = self.g.js(f"() => localStorage.getItem('{OPTIONS_KEY}')") or ""
        return dict(l.split(":", 1) for l in t.splitlines() if ":" in l)

    def pack(self) -> str:
        return self.g.js("() => localStorage.getItem('minecraft.shaderpack.selected')") or ""

    def record(self) -> dict:
        return json.loads(self.g.js("() => localStorage.getItem('smp.recover')") or "null") or {}

    def card(self):
        """(card shown, the recovery line in it or None)."""
        return self.g.js("""() => { const c = document.getElementById('smp-crash'), f = document.getElementById('smp-crash-fixed');
            return [!!c, f && f.style.display !== 'none' ? f.textContent : null]; }""")

    def tip(self):
        """The home-screen tip's CSS rect (None: not showing)."""
        return self.g.js("""() => { const t = document.getElementById('st-home-tip'); if (!t) { return null; }
            const r = t.getBoundingClientRect(); return [r.left, r.top, r.right, r.bottom]; }""")

    def tip_bad(self):
        return self.g.js("() => window.__tipBad || []")

    def shot(self, name):
        SHOTS.mkdir(parents=True, exist_ok=True)
        self.g.page.wait_for_timeout(2000)               # the shell's splash fades out after the world is up
        if not self.g.crashed:
            self.settle()                                # (and a texture reload's overlay covers screens)
        self.g.page.screenshot(path=str(SHOTS / f"{'phone' if self.phone else 'desktop'}-{name}.png"))

    # ---- screens, by widget rects (GUI px, SmpHud's __smpHud.widgets)
    def widgets(self):
        return json.loads(self.g.js("() => window.__smpHud || '{}'")).get("widgets") or []

    def widget(self, pred, what, timeout_ms=10000):
        found = []

        def look():
            found[:] = [w for w in self.widgets() if pred(w)]
            return bool(found)
        self.g.wait_until(look, what, timeout_ms)
        return found[0]

    def settle(self):
        """A preset with other mipmaps reloads the textures (a loading overlay eats clicks): wait it out."""
        self.g.page.wait_for_timeout(1000)
        self.g.wait_until(lambda: not self.g.overlay, "the resource reload to finish", 60000)

    def click(self, w, gx=None):
        self.settle()
        gs, dens, _, _ = gui_geometry(self.g)
        x = (gx if gx is not None else w["x"] + w["w"] / 2) * gs / dens
        y = (w["y"] + w["h"] / 2) * gs / dens
        self.g.page.mouse.click(x, y)
        self.g.page.wait_for_timeout(600)

    def screen(self):
        return self.g.screens[-1] if self.g.screens else ""

    def wait_screen(self, name, timeout_ms=10000):
        self.g.wait_until(lambda: self.screen() == name, f"screen {name}", timeout_ms)

    def open_video(self):
        self.g.js("() => { window.__smpHudCmd = 'options video'; }")
        self.wait_screen("VideoSettingsScreen")
        self.g.page.wait_for_timeout(800)

    def close_screens(self):
        for _ in range(4):
            if self.screen() in ("-", ""):
                break
            self.g.page.keyboard.press("Escape")
            self.g.page.wait_for_timeout(700)
        self.g.page.wait_for_timeout(1500)

    def pick_preset(self, name):
        w = self.widget(lambda w: "preset" in w["label"].lower() and w["y"] >= 0, "the Preset slider")
        self.click(w, w["x"] + 4 + PRESET_NOTCH[name] * (w["w"] - 8) / (PRESET_NOTCHES - 1))

    def pick_pack(self, pack):
        """Video Settings → Shader Packs... → the pack's row → Done. The list's rows are 26 GUI px from its top + 4: "Off"
        first, then the packs by name (ShaderPacks.list). (Rows, not the search box: typing on a phone needs the keyboard.)"""
        self.click(self.widget(lambda w: w["label"].startswith("Shader Packs"), "Shader Packs..."))
        self.wait_screen("ShaderPackScreen")
        self.g.page.wait_for_timeout(2500)               # a texture reload that High's mipmaps queued starts about now
        self.settle()
        names = sorted(self.packs, key=str.lower)
        row = 1 + names.index(pack)
        lst = self.widget(lambda w: w["label"] == "" and w["y"] > 30 and w["h"] > 26 * (row + 1), "the pack list")
        y = lst["y"] + 4 + 26 * row + 11
        self.click({"x": lst["x"], "y": y - 10, "w": lst["w"], "h": 20})
        self.g.page.wait_for_timeout(500)
        self.click(self.widget(lambda w: w["label"] == "Done", "Done"))

    def answer(self, label):
        self.wait_screen("ConfirmScreen")
        self.g.page.wait_for_timeout(600)
        self.click(self.widget(lambda w: w["label"] == label, f"'{label}'"))


def assert_vsync(b):
    assert b.options().get("enableVsync") == "true", "V-Sync stays forced"


def test_desktop_a_memory_kill_is_undone_step_by_step_never_loops_and_spares_unrelated_crashes(qol):
    pack = first_pack(qol)
    b = Browser(qol).boot()
    try:
        assert not b.steps()
        rec = b.record()
        assert rec.get("step") == 0 and rec["stable"]["pack"] == "", f"first boot: what they had is proven: {rec}"
        # Medium + a pack, picked like a player does: a desktop is never asked
        b.open_video()
        b.pick_preset("fancy")
        b.pick_pack(pack)
        b.g.page.wait_for_timeout(1500)
        assert b.screen() != "ConfirmScreen" and not b.logged("[smp] heavy:"), "a desktop never asks"
        b.close_screens()
        assert b.options().get("graphicsPreset") == '"fancy"' and b.pack() == pack, (b.options().get("graphicsPreset"), b.pack())
        b.g.wait_until(lambda: b.logged("[smp] crash recover: settings proven"), "Medium + pack proven", PROVEN_MS + 60000)
        rec = b.record()
        assert rec["step"] == 0 and rec["stable"]["pack"] == pack and rec["stable"]["o"]["graphicsPreset"] == "FANCY", rec

        # 1. an unrelated crash (nothing changed since it was proven): settings untouched, the crash tip as before
        before = b.options()
        b.kill()
        b.boot()
        assert b.logged("the last page died"), "the kill was seen as a crash"
        assert not b.steps(), b.steps()
        assert b.options().get("graphicsPreset") == before.get("graphicsPreset") and b.options().get("renderDistance") == before.get("renderDistance")
        assert b.pack() == pack
        shown, line = b.card()
        assert shown and line is None, (shown, line)
        b.shot("1-unrelated-crash-untouched")
        b.g.js("() => window.__smpCrash.hide()")       # (it sits over the canvas: the clicks below)

        # 2. High (no question on a desktop), then killed before it proved itself: back to Medium, the pack stays
        b.open_video()
        b.pick_preset("fabulous")
        assert b.screen() == "VideoSettingsScreen", b.g.screens[-4:]
        b.close_screens()
        assert b.options().get("graphicsPreset") == '"fabulous"' and b.options().get("renderDistance") == "12"
        b.g.page.wait_for_timeout(3000)
        b.kill()
        b.boot()
        assert any("step 1" in s for s in b.steps()), b.steps()
        o = b.options()
        assert o.get("graphicsPreset") == '"fancy"' and o.get("renderDistance") == "6", o
        assert b.pack() == pack, "only what got heavier is undone"
        assert_vsync(b)
        shown, line = b.card()
        assert shown and line and "undone" in line, (shown, line)
        assert b.record()["step"] == 1
        b.shot("2-step1-rolled-back")
        b.g.js("() => window.__smpCrash.hide()")

        # 3. killed again soon (what was undone didn't help): the pack goes off
        b.kill()
        b.boot()
        assert any("step 2" in s for s in b.steps()), b.steps()
        assert b.pack() == "", b.pack()
        assert b.options().get("graphicsPreset") == '"fancy"'
        shown, line = b.card()
        assert shown and line and "switched off" in line, (shown, line)
        b.shot("3-step2-pack-off")

        # 4. again: Low. The card is dismissed before the game knows: the line comes in chat instead (one message each)
        b.kill()
        page = b.ctx.new_page()
        page.add_init_script(HIDE_CARD)
        b.g = Game(page, qol.stack.base)
        b.g.open()
        b.g.wait_until(lambda: b.g.in_world, "in the world", 240000)
        assert b.g.js("() => window.__smpCardHidden === true"), "the card came and was dismissed"
        b.g.wait_until(lambda: b.steps(), "step 3", 30000)
        assert any("step 3" in s for s in b.steps()), b.steps()
        o = b.options()
        assert o.get("graphicsPreset") == '"fast"' and o.get("renderDistance") == "4", o
        assert_vsync(b)
        b.g.wait_until(lambda: any("went back to Low" in c for c in chat_lines(b.g)), "the line in chat", 20000)
        b.g.page.wait_for_timeout(500)
        assert b.card()[0] is False
        b.shot("4-step3-low-in-chat")

        # 5. again: nothing is left to change, nothing changes (no loop)
        before = b.options()
        b.kill()
        b.boot()
        assert not b.steps(), b.steps()
        assert b.logged("nothing to do with settings") or b.logged("nothing left"), b.g.console[-20:]
        after = b.options()
        assert {k: after.get(k) for k in ("graphicsPreset", "renderDistance", "mipmapLevels")} == \
            {k: before.get(k) for k in ("graphicsPreset", "renderDistance", "mipmapLevels")}
        assert b.record()["step"] == 3
        shown, line = b.card()
        assert shown and line is None, (shown, line)

        # 6. proven again (step back to 0), then a crash with no change: untouched
        b.g.wait_until(lambda: b.logged("[smp] crash recover: settings proven"), "Low proven", PROVEN_MS + 60000)
        assert b.record()["step"] == 0
        b.kill()
        b.boot()
        assert not b.steps(), b.steps()
        assert b.options().get("graphicsPreset") == '"fast"'
    finally:
        b.close()


def test_a_clean_reload_after_a_heavy_change_changes_nothing(qol):
    """Only a page that died counts: a heavy change, then a normal reload (pagehide), keeps it."""
    pack = first_pack(qol)
    b = Browser(qol).boot()
    try:
        b.g.js("(n) => window.__shaderPack(n)", pack)
        b.g.page.wait_for_timeout(10000)                 # the browser file system is written every 120 frames
        b.g.page.reload()
        b.g.in_world = False
        b.g.wait_until(lambda: b.g.in_world, "back in the world", 240000)
        b.g.wait_until(lambda: sum("boot check" in c for c in b.g.console) >= 2, "the boot check", 30000)
        assert not b.steps()
        assert b.pack() == pack
        assert b.card()[0] is False
    finally:
        b.close()


def test_phone_asks_before_high_and_a_pack_and_a_kill_undoes_both(qol):
    pack = first_pack(qol)
    b = Browser(qol, phone=True, proven_ms=10 * 60_000).boot()
    try:
        assert b.record().get("step") == 0
        # High asks; "keep it as it is" keeps Low
        b.open_video()
        b.pick_preset("fabulous")
        b.answer("keep it as it is")
        b.wait_screen("VideoSettingsScreen")
        b.g.page.wait_for_timeout(800)
        label = b.widget(lambda w: "preset" in w["label"].lower(), "the Preset slider")["label"]
        assert "Low" in label, label
        assert b.logged("[smp] heavy: High asks first")
        # asked again, "use High anyway"
        b.pick_preset("fabulous")
        b.wait_screen("ConfirmScreen")
        b.shot("ask-high")
        b.answer("use High anyway")
        b.wait_screen("VideoSettingsScreen")
        # a shader pack asks too; "not now" keeps it off
        b.pick_pack(pack)
        b.answer("not now")
        b.wait_screen("VideoSettingsScreen")             # (Done had gone back to Video Settings; the question opened over it)
        assert b.pack() == "", b.pack()
        assert b.logged("[smp] heavy: shader pack")
        b.pick_pack(pack)
        b.wait_screen("ConfirmScreen")
        b.shot("ask-pack")
        b.answer("turn it on anyway")
        b.g.page.wait_for_timeout(800)
        b.close_screens()
        o = b.options()
        assert o.get("graphicsPreset") == '"fabulous"' and o.get("renderDistance") == "12", o
        assert b.pack() == pack
        b.g.page.wait_for_timeout(4000)                  # the pack choice reaches the browser's storage
        # the kill: both undone, back to the proven Low without a pack; one line in the crash card
        b.kill()
        b.boot()
        assert any("step 1" in s for s in b.steps()), b.steps()
        o = b.options()
        assert o.get("graphicsPreset") == '"fast"' and o.get("renderDistance") == "4", o
        assert b.pack() == ""
        assert_vsync(b)
        shown, line = b.card()
        assert shown and line and "undone" in line, (shown, line)
        assert b.tip() is None, "the home-screen tip waits while the crash card is open"
        b.shot("killed-undone-card")
        assert b.tip_bad() == [], b.tip_bad()
    finally:
        b.close()


def overlap(a, b) -> bool:
    return a[0] < b[2] and b[0] < a[2] and a[1] < b[3] and b[1] < a[3]


def test_phone_home_tip_never_covers_a_card_or_a_menu(qol):
    """Owner's iPhone screenshot (12-24): the "Add to Home Screen" tip covered the crash card's heading, and on a phone it
    sits on the Shader Packs search box. It waits for the world with no card open, and a menu ends it for the page."""
    b = Browser(qol, phone=True).boot()                 # (boot taps the voice choice away: the tip waited under it)
    try:
        b.g.wait_until(lambda: b.tip() is not None, "the tip in the world, no card open", 15000)
        assert b.tip_bad() == [], b.tip_bad()
        # a menu: the tip goes at once, and Shader Packs' search box is free
        b.open_video()
        assert b.tip() is None, "no tip over a menu"
        b.click(b.widget(lambda w: w["label"].startswith("Shader Packs"), "Shader Packs..."))
        b.wait_screen("ShaderPackScreen")
        b.g.page.wait_for_timeout(1500)
        assert b.tip() is None, "no tip over Shader Packs"
        ws = b.widgets()
        lst = max(ws, key=lambda w: w["h"])
        search = min((w for w in ws if w is not lst and w["y"] < lst["y"]), key=lambda w: w["y"])
        gs, dens, _, _ = gui_geometry(b.g)
        box = [search["x"] * gs / dens, search["y"] * gs / dens, (search["x"] + search["w"]) * gs / dens,
               (search["y"] + search["h"]) * gs / dens]
        b.shot("tip-shader-packs-free")
        assert b.tip() is None or not overlap(b.tip(), box), (b.tip(), box)
        # back in the world: it doesn't come back on this page (a menu ended it)
        b.close_screens()
        b.g.page.wait_for_timeout(3500)
        assert b.tip() is None, "a menu ended the tip for this page"
        # a crash: the card is up, the tip waits; OK closes the card, then the tip shows (and never over the card)
        b.kill()
        b.boot()
        assert b.card()[0], "the crash card"
        b.g.page.wait_for_timeout(3500)
        assert b.tip() is None, "the tip waits while the crash card is open"
        b.g.page.locator("#smp-crash button").click()
        b.g.wait_until(lambda: b.tip() is not None, "the tip after the card", 15000)
        b.shot("tip-after-card")
        assert b.tip_bad() == [], b.tip_bad()
    finally:
        b.close()


@pytest.mark.parametrize("phone", [False, True])
def test_no_question_without_a_player_choice(qol, phone):
    """A pack turned on by code (tests, support) and presets applied at boot never ask, on a phone either."""
    pack = first_pack(qol)
    b = Browser(qol, phone=phone).boot()
    try:
        b.g.js("(n) => window.__shaderPack(n)", pack)
        b.g.page.wait_for_timeout(2000)
        assert b.pack() == pack and b.screen() != "ConfirmScreen" and not b.logged("[smp] heavy:")
    finally:
        b.close()
