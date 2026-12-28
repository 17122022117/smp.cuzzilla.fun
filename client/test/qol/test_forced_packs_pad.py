"""Our own resource packs can't be switched off with a controller (test_forced_packs.py has mouse, touch, keyboard and the
rest). In the world: on the start screen the controller does nothing, so this is its only way into that menu."""
from test_forced_packs import OURS, RIGHT, S, loads, row, written

from .test_friends_client import middle
from .test_gamepad import A, pad  # noqa: F401 (a fixture)
from .test_mailbox_inputs import wake_cursor


def test_the_controller_cant_switch_our_packs_off(qol, pad):  # noqa: F811
    p = pad.p
    before = [c for c in p.g.console if "Reloading ResourceManager" in c][-1]
    assert all(o in before for o in OURS), before
    p.open_screen(lambda: p.key("Escape"), "PauseScreen")
    for label, screen in (("Options...", "OptionsScreen"), ("Resource Packs...", "PackSelectionScreen")):
        p.open_screen(lambda: p.page.mouse.click(*middle(p, label)), screen)
    p.page.wait_for_timeout(800)
    n = len(loads(p.g))
    assert wake_cursor(pad), "the controller's cursor"
    p.screenshot("forced-packs-pad")
    for i in (0, 0, 0, 1, 1, 2):                                           # the arrow that switches it off, on every row
        pad.steer_to(((RIGHT + 2 + 6) * S, row(i) * S))
        pad.tap(A)
    p.screenshot("forced-packs-pad-after")
    p.open_screen(lambda: p.page.mouse.click(*middle(p, "Done")), "OptionsScreen")
    p.page.wait_for_timeout(1500)
    p.g.wait_until(lambda: not p.g.overlay, "loaded")
    assert loads(p.g)[-1][-2:] == OURS and written(p.g)[-2:] == OURS, (loads(p.g), written(p.g))
    assert len(loads(p.g)) == n, "nothing to load again"
