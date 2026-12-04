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
                  "sneaking next to crops", "too-expensive", "Mending + Infinity", "treasure", "map"):
        assert words in pre, words
    assert {"/flair", "/stats", "/warp", "/vault", "/trade"} <= set(default["commands"])
    assert default["permission"] == "bukkit.command.help"


def test_plugin_configs_parse():
    for p in [SMP / "smp" / "polish" / "src" / "main" / "resources" / "config.yml",
              *SMP.glob("smp/plugins/**/*.yml"), *SMP.glob("smp/config/**/*.yml")]:
        yaml.safe_load(p.read_text())
