"""Which transmission (teaser reveal) to announce. State persists across restarts; the first run seeds silently."""
from __future__ import annotations

import json
import os


class RevealTracker:
    def __init__(self, path: str):
        self.path = path
        try:
            with open(path) as f:
                d = json.load(f)
        except (OSError, ValueError):
            d = {}
        self.seeded = bool(d.get("seeded"))
        self.announced = d.get("announced")

    def _save(self) -> None:
        tmp = self.path + ".tmp"
        with open(tmp, "w") as f:
            json.dump({"seeded": self.seeded, "announced": self.announced}, f)
        os.replace(tmp, self.path)

    def update(self, state: dict) -> int | None:
        """Feed a /api/state response. Returns the transmission number to announce, or None. Nothing is recorded until
        done() is called after the post went out (a failed post is retried next round)."""
        cur = state.get("current") if isinstance(state, dict) else None
        key = cur.get("key") if isinstance(cur, dict) else None
        if not self.seeded:
            self.seeded, self.announced = True, key
            self._save()
            return None
        if key is None or key == self.announced:
            return None
        archive = state.get("archive")
        self.pending = key
        return 1 + (len(archive) if isinstance(archive, list) else 0)

    def done(self) -> None:
        """The announcement for the last update() went out: remember it."""
        if getattr(self, "pending", None) is not None:
            self.announced, self.pending = self.pending, None
            self._save()
