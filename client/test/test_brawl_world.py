"""tools/brawl_world.py on a tiny made-up 1.4.7 world (the real map never comes into the repo)."""
import io
import json
import struct
import subprocess
import sys
import tempfile
import unittest
import zlib
from pathlib import Path

ROOT = Path(__file__).resolve().parents[2]
sys.path.insert(0, str(ROOT / "tools"))
import brawl_world as bw  # noqa: E402
from season0_void import write  # noqa: E402


def chunk(cx, cz, blocks, tiles=(), entities=(), biomes=None):
    """blocks: {(x, y, z): id}, one section per 16 heights. biomes: 256 bytes, one a column."""
    secs = {}
    for (x, y, z), b in blocks.items():
        ids, data = secs.setdefault(y >> 4, (bytearray(4096), bytearray(b"\x33" * 2048)))
        ids[(y & 15) << 8 | (z & 15) << 4 | (x & 15)] = b
    comp = lambda d: ("c", d)
    s = lambda v: (8, ("str", v))
    i = lambda v: (3, ("i", v))
    level = {
        "xPos": i(cx), "zPos": i(cz),
        "Sections": (9, ("list", 10, [comp({"Y": (1, ("b", y)), "Blocks": (7, ("ba", bytes(a))), "Data": (7, ("ba", bytes(d)))})
                                      for y, (a, d) in sorted(secs.items())])),
        "TileEntities": (9, ("list", 10, [comp({"id": s(n), "x": i(x), "y": i(y), "z": i(z), "Items": (9, ("list", 10, [comp({"id": i(1)})]))})
                                          for n, x, y, z in tiles])),
        "Entities": (9, ("list", 10, [comp({"id": s(n)}) for n in entities])),
        "TileTicks": (9, ("list", 10, [comp({"i": i(1)})])),
    }
    if biomes:
        level["Biomes"] = (7, ("ba", biomes))
    f = io.BytesIO()
    f.write(b"\x0a\0\0")
    write(f, 10, comp({"Level": (10, comp(level))}))
    return cx, cz, f.getvalue()


def region(path, *cs):
    table, out, sector = bytearray(8192), b"", 2
    for cx, cz, nbt in cs:
        body = zlib.compress(nbt)
        rec = struct.pack(">IB", len(body) + 1, 2) + body
        rec += b"\0" * (-len(rec) % 4096)
        k = (cz & 31) * 32 + (cx & 31)
        table[k * 4:k * 4 + 4] = struct.pack(">I", sector << 8 | len(rec) // 4096)
        out += rec
        sector += len(rec) // 4096
    path.write_bytes(bytes(table) + out)


def load(world):
    got, tiles, ents, ticks = {}, [], [], 0
    for p in (world / "region").glob("*.mca"):
        for _, nbt in bw.chunks(p.read_bytes()):
            lv = bw.parse(nbt)[2][1]["Level"][1][1]
            ox, oz = lv["xPos"][1][1] * 16, lv["zPos"][1][1] * 16
            for sec in lv["Sections"][1][2]:
                d = sec[1]
                for i, b in enumerate(d["Blocks"][1][1]):
                    if b:
                        meta = d["Data"][1][1][i >> 1]
                        got[ox + (i & 15), d["Y"][1][1] * 16 + (i >> 8), oz + (i >> 4 & 15)] = b, (meta >> 4 if i & 1 else meta & 15)
            tiles += [(t[1]["id"][1][1], t[1]["x"][1][1], len(t[1]["Items"][1][2])) for t in lv["TileEntities"][1][2]]
            ents += [e[1]["id"][1][1] for e in lv["Entities"][1][2]]
            ticks += "TileTicks" in lv
    return got, tiles, ents, ticks


class BrawlWorld(unittest.TestCase):
    def setUp(self):
        self.tmp = tempfile.TemporaryDirectory()
        self.addCleanup(self.tmp.cleanup)
        self.w = Path(self.tmp.name)
        (self.w / "region").mkdir()
        region(self.w / "region/r.-1.-1.mca",
               chunk(-1, -2, {(-7, 65, -17): 70, (-8, 65, -17): 1, (-3, 64, -20): 70, (-4, 64, -20): 137, (-5, 64, -20): 23},
                     [("Control", -4, 64, -20), ("Trap", -5, 64, -20)], ["ItemFrame", "Item"]))
        # Tower Control: machine room (x 5990), lamps (6005), arena
        region(self.w / "region/r.11.0.mca",
               chunk(374, 0, {(5990, 70, 3): 137, (5991, 70, 3): 55, (5992, 70, 3): 77, (5993, 70, 3): 1, (5994, 90, 3): 52},
                     [("MobSpawner", 5994, 90, 3)]),
               chunk(375, 0, {(6005, 78, 3): 124}),
               chunk(377, 0, {(6040, 64, 3): 70, (6041, 64, 3): 33, (6042, 64, 3): 23, (6043, 64, 3): 76, (6044, 64, 3): 124},
                     [("Trap", 6042, 64, 3), ("Chest", 6045, 64, 3)], ["Villager"]))

    def biomes(self, name):
        return [bytes(bw.parse(nbt)[2][1]["Level"][1][1]["Biomes"][1][1]) for _, nbt in bw.chunks((self.w / "region" / name).read_bytes())]

    def run_tool(self, *args):
        return subprocess.run([sys.executable, "-I", str(ROOT / "tools/brawl_world.py"), *args, str(self.w)], capture_output=True, text=True)

    def test_machines_go_and_the_picture_stays(self):
        self.assertEqual(1, self.run_tool("--check").returncode)
        r = self.run_tool()
        self.assertEqual((0, ""), (r.returncode, r.stderr))
        got, tiles, ents, ticks = load(self.w)
        self.assertEqual({
            (-7, 65, -17): (70, 3), (-8, 65, -17): (1, 3), (-4, 64, -20): (42, 0), (-5, 64, -20): (42, 0),   # plate stays, the hidden one goes
            (5990, 70, 3): (42, 0), (5993, 70, 3): (1, 3), (6005, 78, 3): (123, 0),
            (6040, 64, 3): (70, 3), (6041, 64, 3): (33, 3), (6042, 64, 3): (23, 3), (6044, 64, 3): (124, 3)}, got)
        self.assertEqual([("Trap", 6042, 0), ("Chest", 6045, 1)], sorted(tiles, reverse=True), "healing dispensers are empty, chests as they were")
        self.assertEqual(["ItemFrame"], ents)
        self.assertEqual(0, ticks)

    def test_a_second_time_changes_nothing(self):
        self.run_tool()
        before = load(self.w)
        r = self.run_tool("--check")
        self.assertEqual((0, "left: nothing\n"), (r.returncode, r.stdout))
        self.run_tool()
        self.assertEqual(before, load(self.w))

    def test_not_a_world(self):
        with tempfile.TemporaryDirectory() as d:
            self.w = Path(d)
            self.assertEqual(1, self.run_tool().returncode)

    def test_no_nether_fog_in_the_fortress(self):
        """The Fortress' columns say Nether (8) or nothing yet (255). In the original the sky there is blue all the same;
        today the Nether brings its dark fog along. The End's (9) stay."""
        region(self.w / "region/r.2.0.mca", chunk(64, 0, {(1030, 64, 3): 112}, biomes=bytes([8] * 100 + [255] * 100 + [1] * 56)))
        region(self.w / "region/r.9.0.mca", chunk(313, 0, {(5010, 64, 3): 121}, biomes=bytes([9] * 200 + [1] * 56)))
        self.assertEqual(self.run_tool("--check").returncode, 1)
        self.assertEqual(self.run_tool().returncode, 0)
        self.assertEqual(self.biomes("r.2.0.mca"), [bytes([1] * 256)])
        self.assertEqual(self.biomes("r.9.0.mca"), [bytes([9] * 200 + [1] * 56)])
        self.assertEqual(self.run_tool("--check").returncode, 0)

    def test_the_end_keeps_its_black_sky(self):
        """In 1.4.7 the End's biome had a black sky in any world, so the arena looked grey instead of blue. Today only the End
        itself is dark: the map brings a datapack that says so for the biome."""
        self.assertEqual(self.run_tool("--check").returncode, 1)
        self.assertEqual(list(self.w.glob("datapacks/*")), [], "--check changes nothing")
        self.assertEqual(self.run_tool().returncode, 0)
        pack = self.w / "datapacks/brawl-sky"
        biome = json.loads((pack / "data/minecraft/worldgen/biome/the_end.json").read_text())
        self.assertEqual(biome["attributes"]["minecraft:visual/sky_color"], "#000000")
        self.assertEqual(biome["effects"]["water_color"], "#3f76e4", "the fountain's water stays")
        self.assertEqual(json.loads((pack / "pack.mcmeta").read_text())["pack"]["min_format"], [121, 0])


if __name__ == "__main__":
    unittest.main()
