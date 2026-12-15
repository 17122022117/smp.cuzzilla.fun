"""Gun attachments (docs/GUNS-PLAN.md § Attachments), step 2: the gun item carries its attachments (PDC
"smppolish:attachments", which the client reads from custom_data) and both the holder (first person) and others (third
person) see them mounted: optic on the rail (iron sights folded), silencer, grip under the handguard, longer magazine.
Screenshots before/after for the visual pass; the pixel difference shows the models are drawn.
"""
from PIL import Image, ImageChops, ImageStat

from qol_fixtures import GROUND, PLAYERS

A, B = PLAYERS[0][1], PLAYERS[1][1]
X, Z = 720, 400
KIT = "scope=scope_acog_ta31;muzzle=muzzle_silencer_ursus;grip=grip_magpul_afg;laser=laser_peq15;extended_mag=extended_mag_2;stock=stock_moe"


def diff(a, b) -> float:
    return ImageStat.Stat(ImageChops.difference(Image.open(a).convert("L"), Image.open(b).convert("L"))).mean[0]


def test_attachments_are_drawn_first_and_third_person(qol):
    a, b = qol.player(A), qol.player(B)
    for p in (a, b):
        p.close_any_screen()
    qol.scene.clear_area(X, Z, r=8)
    qol.scene.clear_inv(A)
    qol.con.run(f"gamemode survival {A}")
    qol.con.test("state", "gun-give", f"{A} m4a1")
    a.key("1")
    a.aim(X, GROUND, Z, at=(X, GROUND + 3, Z + 40), stand_y=GROUND, dy=0.5)
    qol.scene.tp(B, X + 3.5, GROUND, Z + 1.5, facing=(X + 0.5, GROUND + 1.3, Z + 1.0))   # B looks at A from the side
    a.page.wait_for_timeout(2500)
    plain_1p, plain_3p = a.screenshot("attach-m4-plain"), b.screenshot("attach-m4-plain-3p")
    assert qol.con.test("state", "gun-attach", f"{A} {KIT}")["ok"]
    a.page.wait_for_timeout(1500)
    kit_1p, kit_3p = a.screenshot("attach-m4-kit"), b.screenshot("attach-m4-kit-3p")
    assert diff(plain_1p, kit_1p) > 1.0, "first person: the attachments change the gun"
    assert diff(plain_3p, kit_3p) > 0.2, "third person: B sees them on A's gun"
    # sighted in through the ACOG: the eyepiece ring blacks out the edges, the centre stays clear (the reticle)
    a.grab()
    a.page.mouse.down(button="right")
    a.page.wait_for_timeout(1500)
    aimed = a.screenshot("attach-m4-acog-ads")
    a.page.mouse.up(button="right")
    im = Image.open(aimed).convert("L")
    w, h = im.size
    edge = ImageStat.Stat(im.crop((20, h // 2 - 40, 160, h // 2 + 40))).mean[0]
    centre = ImageStat.Stat(im.crop((w // 2 - 60, h // 2 - 80, w // 2 + 60, h // 2 - 20))).mean[0]
    assert edge < 40 and centre > 80, f"scope picture: dark edge {edge:.0f}, clear centre {centre:.0f}"
    # a sniper scope gets the duplex reticle instead of the ACOG chevron
    assert qol.con.test("state", "gun-attach", f"{A} scope=scope_standard_8x")["ok"]
    a.page.wait_for_timeout(1000)
    a.grab()
    a.page.mouse.down(button="right")
    a.page.wait_for_timeout(1500)
    a.screenshot("attach-m4-8x-ads")
    a.key("z")                                                       # the 8x scope's second level: 10x
    a.page.wait_for_timeout(800)
    a.screenshot("attach-m4-10x-ads")
    a.page.mouse.up(button="right")
    errors = [c for c in a.g.console if "[smp] gun" in c]
    assert not errors, errors[-3:]


def test_the_bench_fits_an_attachment_for_its_cost(qol):
    """Survival: Gunsmith's Bench -> Attachments (the gun in hand) -> Grip -> the first grip; it costs iron + planks."""
    import time
    a = qol.player(A)
    a.close_any_screen()
    qol.scene.clear_area(X, Z, r=6)
    qol.scene.clear_inv(A)
    qol.con.run(f"gamemode survival {A}")
    qol.scene.set(X, GROUND, Z + 2, "fletching_table")
    qol.con.test("state", "gun-give", f"{A} m4a1")
    qol.scene.give(A, "iron_ingot", 1)
    qol.scene.give(A, "oak_planks", 2)
    a.key("1")
    a.aim(X, GROUND, Z, at=(X, GROUND, Z + 2), stand_y=GROUND, dy=0.5)
    mark = qol.con.mark
    a.open_screen(a.use)
    a.click(a.screen_xy(8 + 6 * 18, 18, h=222))                       # bench slot 6: Attachments
    a.page.wait_for_timeout(800)
    a.click(a.screen_xy(8 + 3 * 18, 18 + 18, h=168))                  # overview (3 rows): slot 12 = Grip
    a.page.wait_for_timeout(800)
    a.screenshot("attach-bench-grips")
    a.click(a.screen_xy(8, 18 + 18, h=222))                           # the list (6 rows): slot 9 = the first grip
    deadline = time.time() + 8
    while not qol.con.logs("SMPATTACH", mark):
        assert time.time() < deadline, "no attachment fitted"
        time.sleep(0.2)
    now = qol.con.logs("SMPATTACH", mark)[-1]["now"]
    assert now.startswith("grip="), now
    a.close_screen()
    slots = list(qol.con.inv(A)["slots"].values())
    assert [v["type"] for v in slots] == ["carrot_on_a_stick"], slots          # iron + planks paid
    assert now in slots[0]["components"], slots[0]["components"]
