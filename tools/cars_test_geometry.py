#!/usr/bin/env python3
"""Writes smp/polish/src/test/resources/cars-geometry-test.json: an INVENTED geometry file in the shape tools/cars_pack.py
writes (docs/CARS-PLAN.md § Private geometry), so the plugin's tests and the e2e harness have cars without the private
pack. Nothing in it comes from the packs: plain boxes, round numbers, made-up paints. Run it after changing the shape."""
import json
from pathlib import Path

OUT = Path(__file__).resolve().parent.parent / "smp/polish/src/test/resources/cars-geometry-test.json"
# id: wheelbase, track, wheel radius, width, floor above the ground, belt, roof (above the ground), front/rear overhang, seats
CARS = {
    "quad": (1.4, 0.8, 0.35, 1.0, 0.4, 0.8, 0.8, 0.3, 0.3, 1),
    "cagouille": (3.0, 1.5, 0.45, 2.0, 0.3, 1.2, 1.8, 0.9, 1.2, 4),
    "crocodile": (2.6, 1.7, 0.5, 2.0, 0.4, 1.2, 2.0, 0.6, 0.8, 2),
    "prospector": (3.0, 1.8, 0.5, 2.2, 0.45, 1.3, 2.0, 0.8, 1.1, 2),
    "diplomat": (3.0, 1.7, 0.45, 2.2, 0.3, 1.1, 1.8, 0.9, 1.3, 4),
    "diplomat_estate": (3.0, 1.7, 0.45, 2.2, 0.3, 1.1, 1.8, 0.9, 1.4, 6),
    "hippo": (3.0, 1.7, 0.45, 2.2, 0.35, 1.4, 2.4, 1.2, 1.0, 6),
    "highwayman": (3.2, 1.7, 0.45, 2.2, 0.3, 1.2, 1.4, 0.8, 1.2, 2),
    "thunderclap": (3.4, 1.9, 0.45, 2.4, 0.3, 1.2, 1.8, 0.9, 1.3, 2),
    "vandal": (3.2, 1.8, 0.45, 2.2, 0.25, 1.0, 1.5, 1.2, 1.3, 4),
    "longhauler": (3.9, 1.9, 0.5, 2.4, 0.5, 1.6, 2.4, 0.8, 0.9, 2),
}
PAINTS = [("white", [235, 235, 230]), ("black", [28, 28, 30]), ("red", [170, 32, 30]), ("blue", [40, 60, 150]), ("sand", [200, 180, 130])]


def car(cid, base, track, r, width, floor, belt, roof, fo, ro, seats):
    x, w = width / 2, []
    axles = [(base, 0, True), (0.0, 1, False)] + ([(-1.4, 2, False)] if cid == "longhauler" else [])
    rear = min(z for z, _, _ in axles)
    for z, axle, steers in axles:
        for side in (-1, 1):
            for dual in (("inner", "outer") if cid == "longhauler" and not steers else (None,)):
                off = track / 2 + (0.4 if dual == "outer" else 0)
                w.append({"slot": len(w) + 1, "pos": [side * off, 0.0, z], "radius": r, "width": 0.25, "steers": steers,
                          "steer_ratio": 1.0 if steers else 0.0, "side": "left" if side > 0 else "right", "axle": axle,
                          **({"dual": dual} if dual else {})})
    y = lambda h: round(h - r, 4)                       # above the ground → the model's frame (origin at hub height)
    back, front = rear - ro, base + fo
    boxes = [{"min": [-x, y(floor), back], "max": [x, y(belt), front]}]
    if roof > belt:
        boxes.append({"min": [-x + 0.15, y(belt), back + 0.5], "max": [x - 0.15, y(roof), base - 0.6]})
    for b in boxes:
        b["pos"] = [round((p + q) / 2, 4) for p, q in zip(b["min"], b["max"])]
        b["width"], b["height"] = b["max"][2] - b["min"][2], b["max"][1] - b["min"][1]
    seat = []
    for i in range(seats):
        pos = [0.0 if seats == 1 else (0.45 if i % 2 == 0 else -0.45), y(floor + 0.35), round(base * 0.5 - (i // 2) * 0.9, 3)]
        seat.append({"slot": i + 1, "pos": pos, "driver": i == 0, "eye": [pos[0], round(pos[1] + 0.87, 4), pos[2]]})
    lo, hi = [-x, y(0), back], [x, y(roof), front]
    return {"name": cid, "display": f"Test {cid}", "frame": "test", "mass": 1500, "fuel_capacity": 15000, "health": 150,
            "drive": None, "axle_ratio": 3.5, "braking_factor": 1.0, "drag": 0.5, "max_steering_angle": None, "engine": {},
            "bbox": {"min": lo, "max": hi}, "centre_offset": [round((p + q) / 2, 4) for p, q in zip(lo, hi)], "wheels": w, "seats": seat,
            "collisions": [{"boxes": boxes, "interior": True},
                           {"boxes": [{"min": [0.1, y(belt), 1.0], "max": [0.2, y(roof + 1), 1.1]}], "animated": True}],
            "paints": [{"paint": n, "rgb": c} for n, c in PAINTS],
            # the saloons' joke place: lying in the closed trunk, behind the rear axle (never one of "seats")
            "trunk_seat": ({"slot": seats + 1, "pos": [0.0, y(floor + 0.15), round(rear - ro * 0.5, 3)], "rot": [0, 0, 90],
                            "part": "test:trunk_seat", "lid": "trunk", "lid_var": "door_trunk"}
                           if cid in ("cagouille", "diplomat") else None)}


if __name__ == "__main__":
    OUT.parent.mkdir(parents=True, exist_ok=True)
    OUT.write_text(json.dumps({"format": 1, "source": "tools/cars_test_geometry.py (invented, public)",
                               "cars": {c: car(c, *v) for c, v in CARS.items()}}, indent=1) + "\n")
    print(OUT)
