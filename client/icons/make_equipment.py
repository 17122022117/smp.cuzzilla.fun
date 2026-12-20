#!/usr/bin/env python3
"""Worn look of an armored elytra (smp-polish ArmoredElytra): each vanilla chestplate's layers plus the elytra's wings.
Only texture references, no Mojang files. Run after a game update that adds an armour material."""
import json
from pathlib import Path

OUT = Path(__file__).resolve().parent / "assets/smp/equipment"
OUT.mkdir(parents=True, exist_ok=True)
for m in ("leather", "copper", "chainmail", "iron", "gold", "diamond", "netherite"):
    body = [{"texture": f"minecraft:{m}"}]
    if m == "leather":
        body = [{"dyeable": {"color_when_undyed": -6265536}, "texture": "minecraft:leather"}, {"texture": "minecraft:leather_overlay"}]
    d = {"layers": {"humanoid": body, "humanoid_baby": body, "wings": [{"texture": "minecraft:elytra", "use_player_texture": True}]}}
    if m not in ("leather", "chainmail"):       # like vanilla: a trim of the armour's own material is a shade darker
        d["trim_overrides"] = [{"palette": f"minecraft:trim/{m}_darker", "when": {"material": f"minecraft:{m}"}}]
    (OUT / f"winged_{m}.json").write_text(json.dumps(d, indent=2) + "\n")
