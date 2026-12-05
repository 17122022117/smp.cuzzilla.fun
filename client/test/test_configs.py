"""Fast checks on shipped config files (no server): a YAML typo silently disables a whole file in Bukkit/Paper."""
from pathlib import Path

import yaml

SMP = Path(__file__).resolve().parents[2]


def test_help_yml_parses_and_advertises_every_feature():
    d = yaml.safe_load((SMP / "smp" / "config" / "help.yml").read_text())
    default = d["index-topics"]["Default"]
    pre = d["general-topics"]["Features"]["fullText"]
    assert "Features" in default["commands"] and len(default["preamble"]) < 100, "keep the index on one page"
    for words in ("graves", "sneak while mining", "right-click grown crops", "empty slot sorts", "skip the night",
                  "sneaking next to crops", "too-expensive", "Mending + Infinity", "treasure", "/image", "map"):
        assert words in pre, words
    assert {"/flair", "/stats", "/warp", "/vault", "/trade", "/image"} <= set(default["commands"])
    assert default["permission"] == "bukkit.command.help"


def test_plugin_configs_parse():
    for p in [SMP / "smp" / "polish" / "src" / "main" / "resources" / "config.yml",
              *SMP.glob("smp/plugins/**/*.yml"), *SMP.glob("smp/config/**/*.yml")]:
        yaml.safe_load(p.read_text())


# ---------------------------------------------------------------- Package F: seed protection
def test_seed_protection_is_wired_and_secret():
    import re
    import subprocess
    spigot = (SMP / "smp" / "config" / "spigot.yml").read_text()
    salts = yaml.safe_load(spigot)["world-settings"]["default"]
    compose = (SMP / "docker-compose.yml").read_text()
    example = (SMP / ".env.example").read_text()
    ops = (SMP / "ops.sh").read_text()
    assert len(salts) >= 20
    for key, val in salts.items():
        assert key.startswith("seed-")
        var = re.fullmatch(r"\$\{(CFG_SEED_[A-Z]+)\}", str(val))
        assert var, f"{key} must come from the private .env, not a literal in the public repo: {val!r}"
        var = var.group(1)
        assert re.search(rf"(?m)^\s+{var}: \$\{{{var}:-\d+\}}$", compose), f"{var} not passed (with a default) to smp"
        assert f"\n{var}=\n" in example, f"{var} missing from .env.example (or has a value!)"
        assert var.removeprefix("CFG_SEED_") in ops.split("SEED_SALTS=")[1].split("\n")[0], f"ops.sh seeds misses {var}"
    paper = yaml.safe_load((SMP / "smp" / "config" / "config" / "paper-world-defaults.yml").read_text())
    assert paper["feature-seeds"]["generate-random-seeds-for-all"] is True
    assert "SEED: ${SMP_SEED:-}" in compose and "\nSMP_SEED=\n" in example
    # nothing secret is tracked: no .env, no literal seed values in tracked config
    tracked = subprocess.run(["git", "ls-files"], cwd=SMP, capture_output=True, text=True, check=True).stdout.split()
    assert ".env" not in tracked


def test_ops_seeds_fills_only_empty_values_and_guards_the_season(tmp_path):
    """Run ./ops.sh seeds against a scratch copy (.env.example) and check what it writes."""
    import shutil
    import subprocess
    shutil.copy(SMP / "ops.sh", tmp_path / "ops.sh")
    shutil.copy(SMP / ".env.example", tmp_path / ".env")
    env = (tmp_path / ".env").read_text().replace("CFG_SEED_SLIME=\n", "CFG_SEED_SLIME=42\n")
    (tmp_path / ".env").write_text(env)
    out = subprocess.run(["bash", "ops.sh", "seeds"], cwd=tmp_path, capture_output=True, text=True)
    assert out.returncode == 0, out.stderr
    vals = dict(l.split("=", 1) for l in (tmp_path / ".env").read_text().splitlines() if l.startswith(("SMP_SEED=", "CFG_SEED_")))
    assert vals["CFG_SEED_SLIME"] == "42", "an existing value was overwritten"
    assert all(v.lstrip("-").isdigit() for v in vals.values()), vals
    assert len({v for k, v in vals.items() if k != "CFG_SEED_SLIME"}) == len(vals) - 1, "salts should all differ"
    first = (tmp_path / ".env").read_text()
    subprocess.run(["bash", "ops.sh", "seeds"], cwd=tmp_path, capture_output=True, text=True, check=True)
    assert (tmp_path / ".env").read_text() == first, "re-running changed the secrets"
    # the season phase refuses without them (fails before touching docker)
    (tmp_path / ".env").write_text(first.replace(f"CFG_SEED_VILLAGE={vals['CFG_SEED_VILLAGE']}", "CFG_SEED_VILLAGE="))
    out = subprocess.run(["bash", "ops.sh", "phase", "season"], cwd=tmp_path, capture_output=True, text=True)
    assert out.returncode != 0 and "ops.sh seeds" in (out.stdout + out.stderr)
