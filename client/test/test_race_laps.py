"""tools/race_laps.py: the operator's list of really driven laps beside the medal times, from the racing server's own files. No names in it."""
import gzip
import json
import subprocess
import sys
from pathlib import Path

TOOL = Path(__file__).parents[2] / "tools" / "race_laps.py"


def line(kind, track, car, who, lap):
    return f"[12:00:00 INFO]: [SmpPolish] race: {kind} {track} {car} {who} {lap:.3f} (1.080 × reference)\n"


def test_first_laps_and_bests_beside_the_times(tmp_path):
    own, logs = tmp_path / "plugins" / "SmpPolish", tmp_path / "logs"
    own.mkdir(parents=True)
    logs.mkdir()
    (own / "race-medal-times.json").write_text(json.dumps({"foundry": {"diplomat": [38.2, 39.4, 41.6], "highwayman": [39.2, 40.3, 42.7]}}))
    (own / "race-records.json").write_text(json.dumps({"format": 1, "medals": {"foundry": {"diplomat": {"u1": "SILVER", "u2": "BRONZE", "u3": "BRONZE"}}}}))
    # before the board started over: not counted
    with gzip.open(logs / "2026-12-29-2.log.gz", "wt") as f:
        f.write(line("time trial record", "foundry", "diplomat", "amy", 30.0) + "[12:00:01 INFO]: [SmpPolish] race: foundry × diplomat: new layout, the old board is archived\n"
                + line("time trial record", "foundry", "diplomat", "amy", 43.231))
    with gzip.open(logs / "2026-12-29-10.log.gz", "wt") as f:       # (after -2, by number)
        f.write(line("time trial record", "foundry", "diplomat", "amy", 39.0) + line("race lap record", "foundry", "diplomat", "amy", 35.0))
    (logs / "latest.log").write_text(line("time trial best", "foundry", "diplomat", "bob", 41.0) + line("time trial record", "ridgeway", "vandal", "bob", 50.0))
    before = {p: p.read_bytes() for p in tmp_path.rglob("*") if p.is_file()}
    out = subprocess.run([sys.executable, str(TOOL), str(tmp_path)], capture_output=True, text=True, check=True).stdout
    print(out)
    rows = {tuple(l.split()[:2]): l for l in out.splitlines()[2:]}
    assert set(rows) == {("foundry", "diplomat"), ("foundry", "highwayman"), ("ridgeway", "vandal")}
    parts = [p.split() for p in rows["foundry", "diplomat"].split("|")]
    assert parts[0][2:] == ["38.2", "39.4", "41.6"]
    assert parts[1] == ["2", "42.12", "0", "0", "1", "1"], "first laps 43.231 (none) and 41.0 (bronze)"
    assert parts[2] == ["39.00", "40.00", "0", "1", "1", "0"], "bests 39.0 (silver) and 41.0 (bronze)"
    assert " ".join(parts[3]) == "1 silver, 2 bronze"
    assert "amy" not in out and "bob" not in out and "u1" not in out
    assert before == {p: p.read_bytes() for p in tmp_path.rglob("*") if p.is_file()}, "it only reads"
    empty = tmp_path / "new"
    empty.mkdir()
    assert subprocess.run([sys.executable, str(TOOL), str(empty)], capture_output=True, text=True).returncode == 0
