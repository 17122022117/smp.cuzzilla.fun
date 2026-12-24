"""tools/chunkgen_bench.py (cars plan § World loading): the car-side numbers and Chunky's output parsing."""
import sys
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parents[2] / "tools"))
import chunkgen_bench as cb  # noqa: E402


def test_a_straight_drive_needs_a_new_row_of_chunks_every_16_blocks():
    assert cb.need_cps(16, view=10) == 21                 # 21 chunks wide, one row per second
    assert round(cb.need_cps(30), 1) == 39.4
    assert round(cb.need_cps(30, diagonal=True), 1) == 55.7


def test_chunky_progress_lines_are_read():
    lines = ["[12:03:28] [Server thread/INFO]: [Chunky] Task running for minecraft:overworld. Processed: 684 chunks "
             "(58.31%), ETA: 0:00:01, Rate: 319.2 cps, Current: 52, 2", "noise",
             "[Chunky] Task running for minecraft:overworld. Processed: 1,063 chunks (90.62%), ETA: 0:00:00, Rate: 338.0 cps"]
    assert cb.parse_rates(lines) == [319.2, 338.0]
    done = "[Chunky] Task finished for minecraft:overworld. Processed: 1,173 chunks (100.00%), Total time: 0:00:04"
    assert cb.DONE.search(done).group(1) == "1,173"
