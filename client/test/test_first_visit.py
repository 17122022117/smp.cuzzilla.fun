"""First visit (owner 2026-12-21): the game waits for the gun pack before it starts, so resources load once (the pack used
to arrive in the world and reload everything: ~1 GB at the peak on a phone). The boot screen says what it's doing; a pack
that can't be downloaded never keeps anyone out (the game starts without it, as before). SmpPacks.beforeBoot."""
from conftest import Game

# every text the boot screen's stage line shows, in order (the page replaces it as the boot goes on)
STAGES = """
(() => {
  window.__smpStages = [];
  const seen = (t) => { const a = window.__smpStages; if (t && a[a.length - 1] !== t) a.push(t); };
  const hook = () => {
    const el = document.getElementById('stage');
    if (!el) return false;
    seen(el.textContent);
    new MutationObserver(() => seen(el.textContent)).observe(el, {childList: true, characterData: true, subtree: true});
    return true;
  };
  if (!hook()) document.addEventListener('DOMContentLoaded', hook);
})();
"""


def overlay_runs(g: Game) -> int:
    """How many separate loading overlays (resource loads) the frame log showed."""
    runs, on = 0, False
    for c in g.console:
        if " frame " in c and " screen=" in c:
            now = " overlay=-" not in c
            runs += now and not on
            on = now
    return runs


def stages(g: Game) -> list:
    return g.js("() => window.__smpStages || []")


def test_a_first_visit_waits_for_the_guns_then_loads_once(shared_context):
    ctx, base = shared_context
    ctx.add_init_script(STAGES)
    g = Game(ctx.new_page(), base).open()
    g.wait_until(lambda: any("gun pack ready before the game started" in c for c in g.console), "the gun pack before boot")
    g.wait_booted()
    g.page.wait_for_timeout(8000)
    s = stages(g)
    dl = [t for t in s if t.startswith("downloading the guns…")]
    assert dl and "/ 34 MB · first visit only" in dl[-1], s        # progress against the manifest's size
    assert "guns ready · starting" in s, s
    before = next(i for i, c in enumerate(g.console) if "gun pack ready before the game started" in c)
    assert any("[smp] installed resourcepacks/smp-guns.zip" in c for c in g.console[:before + 1])
    assert not any("starting without the gun pack" in c or "[smp] gun pack:" in c for c in g.console), g.console[-20:]
    assert overlay_runs(g) <= 1, [c for c in g.console if " frame " in c][-20:]
    o = g.js("() => localStorage.getItem('mc:/options.txt') || ''")
    packs = next((l for l in o.splitlines() if l.startswith("resourcePacks:")), "")
    assert "file/smp-guns.zip" in packs, packs

    # the second visit: stored, so no wait and no download
    g.page.close()
    g2 = Game(ctx.new_page(), base).open()
    g2.wait_booted()
    g2.page.wait_for_timeout(5000)
    assert not any("smp-guns" in r for r in g2.requests if "smp-packs" in r), g2.requests
    assert not any(t.startswith("downloading the guns") for t in stages(g2)), stages(g2)
    assert not any("[smp] installed" in c or "gun pack ready" in c for c in g2.console), g2.console[-20:]


def test_a_gun_pack_that_cant_download_never_keeps_anyone_out(browser, server):
    ctx = browser.new_context(viewport={"width": 1280, "height": 720})
    try:
        ctx.add_init_script(STAGES)
        ctx.route("**/smp-guns.zip", lambda route: route.abort())
        g = Game(ctx.new_page(), server).open()
        g.wait_booted()
        g.page.wait_for_timeout(3000)
        assert any("starting without the gun pack: the download failed" in c for c in g.console), g.console[-20:]
        assert "starting · the guns arrive in a moment" in stages(g), stages(g)
        assert not any("gun pack ready before the game started" in c for c in g.console)
    finally:
        ctx.close()
