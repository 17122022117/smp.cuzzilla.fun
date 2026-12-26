"""The work folder: the one holding the main checkout and its siblings (webcraft-build, webcraft-sites, smp-* worktrees).
Found from git, so it works from any worktree; SMP_WORKDIR overrides. Same rule as tools/workdir.sh."""
import os
import subprocess
from pathlib import Path

_HERE = Path(__file__).resolve().parent


def workdir() -> Path:
    if os.environ.get("SMP_WORKDIR"):
        return Path(os.environ["SMP_WORKDIR"])
    try:
        common = subprocess.run(["git", "-C", str(_HERE), "rev-parse", "--path-format=absolute", "--git-common-dir"],
                                capture_output=True, text=True, check=True).stdout.strip()
        return Path(common).parent.parent
    except (OSError, subprocess.CalledProcessError):
        return _HERE.parents[2]


WORKDIR = workdir()
WEBCRAFT_BUILD = WORKDIR / "webcraft-build"
WEBCRAFT_SITES = WORKDIR / "webcraft-sites"
