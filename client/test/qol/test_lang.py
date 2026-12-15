"""Renamed vanilla translation keys resolve (owner screenshot 2026-12-14: creative search showed raw keys such as
item.minecraft.coast_armor_trim_smithing_template). With a pack adding lang entries (our icons and guns packs always
do) webcraft applied deprecated.json twice and dropped every renamed key. Backport of upstream adac51e
(client/apply_smp.py, ClientLanguage). The client logs chat as rendered, so a translate component shows the result.
"""
import time

from qol_fixtures import chat_lines

RENAMED = {   # new key (from 26.3's lang/deprecated.json "renamed") -> its en_us text
    "item.minecraft.coast_armor_trim_smithing_template": "Coast Armor Trim",
}


def test_renamed_translation_keys_resolve(qol):
    p = qol.player("smptester")
    for key, text in RENAMED.items():
        mark, smark = len(p.g.console), qol.con.mark
        qol.con.run('tellraw %s {"translate":"%s"}' % (p.name, key))
        deadline = time.time() + 10
        while not chat_lines(p.g, mark):
            assert time.time() < deadline, ("no chat line", qol.con.proc.lines[smark:][-5:], p.g.console[-5:])
            p.page.wait_for_timeout(300)   # not time.sleep: it starves Playwright's event pump
        line = chat_lines(p.g, mark)[0]
        assert key not in line and text in line, (key, line)
