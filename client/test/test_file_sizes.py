"""Whole-file writes at the awkward sizes (phone memory fixes, 2026-12-21: WebSaves.writeFile asks for an array of
exactly the file's size; files are stored in IndexedDB in 256 KB pieces; the background pack check hashes them in
256 KB pieces). Curated packs of exactly one piece, one byte less, one byte more and a few bytes go through the real
path: download -> writeFile -> IndexedDB -> next visit -> restored -> hashed piece by piece. Every byte must survive."""
import hashlib
import io
import json
import zipfile

from conftest import SITE, Game

PIECE = 262144                    # WebSaves.PIECE and SmpPacks.VERIFY_BUF
SIZES = [PIECE - 1, PIECE, PIECE + 1, 2 * PIECE, 3 * PIECE + 7, 188]   # 188: the smallest valid pack


def pack_of(size: int) -> bytes:
    """A valid resource pack zip of exactly `size` bytes (a stored filler entry makes up the difference)."""
    def build(pad: int) -> bytes:
        buf = io.BytesIO()
        with zipfile.ZipFile(buf, "w", zipfile.ZIP_STORED) as z:
            z.writestr("pack.mcmeta", '{"pack":{"description":"size test","min_format":1,"max_format":999}}')
            if pad >= 0:
                z.writestr("pad.bin", bytes((i * 31 + size) & 255 for i in range(pad)))
        return buf.getvalue()
    if size < len(build(0)):
        data = build(-1)          # the smallest pack: no filler at all
        assert len(data) == size, len(data)
        return data
    data = build(size - len(build(0)))
    assert len(data) == size
    return data


def test_packs_of_awkward_sizes_survive_the_store_and_the_piecewise_check(browser, server):
    packs = {f"size-{n}.zip": pack_of(n) for n in SIZES}
    m = json.loads((SITE / "smp-packs" / "manifest.json").read_text())
    m["resourcepacks"] = [e for e in m["resourcepacks"] if e["file"] != "smp-guns.zip"]      # no 35 MB wait here
    for name, data in packs.items():
        m["resourcepacks"].append({"file": name, "url": f"smp-packs/resourcepacks/{name}",
                                   "sha1": hashlib.sha1(data).hexdigest(), "size": len(data)})
    ctx = browser.new_context(viewport={"width": 1280, "height": 720})
    try:
        ctx.route("**/smp-packs/manifest.json", lambda r: r.fulfill(status=200, body=json.dumps(m), content_type="application/json"))
        for name, data in packs.items():
            def serve(route, request=None, *, body=data):
                route.fulfill(status=200, body=body, content_type="application/zip")
            ctx.route(f"**/smp-packs/resourcepacks/{name}", serve)
        g = Game(ctx.new_page(), server).open()
        g.wait_booted()
        g.wait_until(lambda: all(any(f"[smp] installed resourcepacks/{n}" in c for c in g.console) for n in packs),
                     "every pack installed", 60000)
        g.page.wait_for_timeout(8000)                          # the stores flush to IndexedDB every ~2 s
        g.page.close()

        g2 = Game(ctx.new_page(), server).open()
        g2.wait_booted()
        g2.wait_until(lambda: all(any(f"[smp] checked resourcepacks/{n}" in c for c in g2.console) for n in packs)
                      or any("didn't match its checksum" in c for c in g2.console), "the background check of every pack", 90000)
        bad = [c for c in g2.console if "didn't match its checksum" in c or "could not" in c]
        assert not bad, bad
        again = [r for r in g2.requests if "/size-" in r]
        assert not again, f"stored packs were downloaded again: {again}"
    finally:
        ctx.close()
