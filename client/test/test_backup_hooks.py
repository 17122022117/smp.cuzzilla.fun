"""Chest shops: the backup's freeze/thaw hooks (tools/backup-hooks, docs/CHEST-SHOPS-PLAN.md § 3.8). No server.

itzg/mc-backup (pinned in docker-compose.yml) runs, per backup: save-off, save-all flush, PRE_BACKUP_SCRIPT_FILE (a
non-zero exit ends the whole run under `set -e`: no copy, the EXIT trap turns saving back on, the post-script does NOT
run), the copy (its failure is captured), save-on, POST_BACKUP_SCRIPT_FILE <status> <log>. `run_backup` below replays
exactly that order against the real hook scripts, with a fake rcon-cli that behaves like the plugin's console command
(Shops.adminNode: freeze <reason> <lease> answers "shops frozen: …", thaw answers "shops thawed: …", a lease thaws on
its own). The plugin side of the lease is covered end to end in qol/test_shops_hard.py.
"""
import os
import re
import subprocess
import time
from pathlib import Path

import pytest
import yaml

SMP = Path(__file__).resolve().parents[2]
HOOKS = SMP / "tools" / "backup-hooks"

FAKE_RCON = r"""#!/bin/bash
# a stand-in for `rcon-cli` talking to the plugin: state in $STATE (frozen reasons, lease end), log in $STATE.log
echo "$*" >>"$STATE.log"
[[ -f "$STATE.down" ]] && { echo "dial tcp: connection refused" >&2; exit 1; }
[[ -f "$STATE.mute" ]] && { echo ""; exit 0; }          # answers, but not with the acknowledgement
now=$(date +%s)
frozen=$(cat "$STATE" 2>/dev/null || true)
if [[ "$1 $2 $3" == "smppolish shops freeze" ]]; then
  echo "$4 $(( now + ${5:-0} ))" >"$STATE"
  echo "shops frozen: $4 (lease ${5:-0} s) [$4]"
elif [[ "$1 $2 $3" == "smppolish shops thaw" ]]; then
  rm -f "$STATE"
  echo "shops thawed: $4"
else
  echo "Unknown command"
fi
"""


@pytest.fixture
def env(tmp_path):
    rcon = tmp_path / "rcon-cli"
    rcon.write_text(FAKE_RCON)
    rcon.chmod(0o755)
    e = dict(os.environ, SHOPS_RCON=str(rcon), STATE=str(tmp_path / "state"),
             SHOPS_RENEWER_PID=str(tmp_path / "renewer.pid"), SHOPS_FREEZE_RENEW="1", SHOPS_FREEZE_LEASE="30")
    e["_tmp"] = str(tmp_path)
    return e


def frozen(env) -> bool:
    return Path(env["STATE"]).exists()


def log(env) -> list[str]:
    p = Path(env["STATE"] + ".log")
    return p.read_text().splitlines() if p.exists() else []


def run_backup(env, copy) -> dict:
    """mc-backup's do_backup order (see the module docstring). `copy()` returns the copy's exit status and records
    whether the shops were frozen while it ran."""
    out = {"copied": False, "post": None}
    pre = subprocess.run([str(HOOKS / "pre-backup.sh")], env=env, capture_output=True, text=True, timeout=30)
    out["pre"] = pre
    if pre.returncode != 0:                 # set -e: the run ends here, no copy, no post-script
        return out
    status = copy()
    out["copied"] = True
    out["post"] = subprocess.run([str(HOOKS / "post-backup.sh"), str(status), "/tmp/log"], env=env,
                                 capture_output=True, text=True, timeout=60)
    return out


def renewer_alive(env) -> bool:
    p = Path(env["SHOPS_RENEWER_PID"])
    if not p.exists():
        return False
    try:
        os.kill(int(p.read_text()), 0)
        return True
    except ProcessLookupError:
        return False


def test_the_copy_runs_frozen_and_the_shops_thaw_after(env):
    seen = {}

    def copy():
        seen["frozen"] = frozen(env)
        return 0

    r = run_backup(env, copy)
    assert r["pre"].returncode == 0, r["pre"].stderr
    assert seen["frozen"], "the copy ran while the shops traded"
    assert not frozen(env), "post-backup did not thaw"
    assert r["post"].returncode == 0
    assert not renewer_alive(env), "the renewer outlived the backup"


def test_a_failed_copy_still_thaws(env):
    r = run_backup(env, lambda: 3)
    assert r["copied"] and not frozen(env)
    assert "status 3" in r["post"].stdout


def test_no_acknowledgement_means_no_backup_and_no_freeze_left(env):
    Path(env["STATE"] + ".mute").touch()
    r = run_backup(env, lambda: 0)
    assert r["pre"].returncode != 0 and not r["copied"], "fail closed: no ack, no copy"
    assert "thaw backup" in " ".join(log(env)), "the pre-script thaws what it may have frozen"
    assert not renewer_alive(env)


def test_server_unreachable_means_no_backup(env):
    Path(env["STATE"] + ".down").touch()
    r = run_backup(env, lambda: 0)
    assert r["pre"].returncode != 0 and not r["copied"]
    assert not frozen(env)


def test_the_renewer_keeps_the_lease_alive_during_a_long_copy(env):
    def copy():
        before = len([l for l in log(env) if "freeze" in l])
        time.sleep(2.6)
        after = len([l for l in log(env) if "freeze" in l])
        assert after >= before + 2, log(env)
        assert frozen(env)
        return 0

    run_backup(env, copy)
    assert not frozen(env)


def test_the_renewer_gives_up_after_the_maximum(env):
    env["SHOPS_FREEZE_MAX"] = "1"

    def copy():
        time.sleep(3.5)
        assert not renewer_alive(env), "a hung backup must not freeze the shops forever"
        return 0

    run_backup(env, copy)


def test_post_backup_retries_a_busy_server_then_leaves_it_to_the_lease(env):
    subprocess.run([str(HOOKS / "pre-backup.sh")], env=env, check=True, timeout=30)
    Path(env["STATE"] + ".down").touch()
    t = time.time()
    r = subprocess.run([str(HOOKS / "post-backup.sh"), "0", "/tmp/log"], env=env, capture_output=True, text=True, timeout=60)
    assert r.returncode == 0 and "lease" in r.stderr
    assert sum("thaw" in l for l in log(env)) == 5 and time.time() - t >= 12
    assert not renewer_alive(env), "the renewer is stopped even when the thaw doesn't get through"


def test_compose_wires_the_hooks_and_the_plugin_answers_what_they_wait_for():
    c = yaml.safe_load((SMP / "docker-compose.yml").read_text())["services"]["backup"]
    assert c["environment"]["PRE_BACKUP_SCRIPT_FILE"] == "/hooks/pre-backup.sh"
    assert c["environment"]["POST_BACKUP_SCRIPT_FILE"] == "/hooks/post-backup.sh"
    assert "./tools/backup-hooks:/hooks:ro" in c["volumes"]
    for f in ("pre-backup.sh", "post-backup.sh"):
        assert os.access(HOOKS / f, os.X_OK), f + " must be executable (mc-backup runs it directly)"
    src = (SMP / "smp/polish/src/main/java/fun/cuzzilla/smp/polish/Shops.java").read_text()
    # say() prefixes "shops " -> "shops frozen: <reason>" / "shops thawed: <reason>"
    assert 'Component.text("shops " + text' in src
    assert re.search(r'say\(to, "frozen: " \+ reason', src) and '"thawed: " + reason' in src
    assert 'Commands.literal("freeze")' in src and 'Commands.literal("thaw")' in src
