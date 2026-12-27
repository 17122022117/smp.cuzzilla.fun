"""The harness' frame cap (qol_fixtures.FRAME_CAP_JS) lets every loop on a page run. Replayed in node: requestAnimationFrame at
60 Hz, a "game" that draws from a timer while idle and from animation frames otherwise, and a second loop beside it."""
import json
import re
import shutil
import subprocess
from pathlib import Path

import pytest

# read, not imported: GitHub's job runs this without the harness' own packages
FRAME_CAP_JS = re.search(r'^FRAME_CAP_JS = """(.*?)"""', (Path(__file__).parent / "qol_fixtures.py").read_text(), re.S | re.M).group(1)

REPLAY = """
let queue = [], timers = [], now = 0;
globalThis.window = {requestAnimationFrame: cb => { queue.push(cb); }};
%s
let game = 0, other = 0, idle = false; const out = [];
const pump = () => { game++; if (idle) timers.push([now + 33, pump]); else window.requestAnimationFrame(pump); };
const loop = () => { other++; window.requestAnimationFrame(loop); };
window.requestAnimationFrame(pump);
if (%s) loop();
for (let i = 1; i <= 1800; i++) {                       // 10 s of play, 10 s idle, 10 s back
  now = i * 1000 / 60; idle = i > 600 && i <= 1200;
  const due = timers.filter(x => x[0] <= now); timers = timers.filter(x => x[0] > now); due.forEach(x => x[1]());
  const frame = queue; queue = []; frame.forEach(cb => cb(now));
  if (i %% 600 === 0) { out.push([game, other]); game = other = 0; }
}
console.log(JSON.stringify(out));
"""


@pytest.mark.skipif(not shutil.which("node"), reason="node isn't installed")
@pytest.mark.parametrize("second_loop", [False, True])
def test_the_game_keeps_its_frames_beside_another_loop(second_loop):
    out = json.loads(subprocess.run(["node", "-e", REPLAY % (FRAME_CAP_JS, json.dumps(second_loop))], capture_output=True, text=True, check=True).stdout)
    for (game, other), when in zip(out, ("playing", "idle", "back from idle")):
        assert 290 <= game <= 310, f"{when}: {game} game frames in 10 s, not about 300 ({out})"      # capped, and never starved
        assert not second_loop or 290 <= other <= 310, f"{when}: the other loop got {other} ({out})"
