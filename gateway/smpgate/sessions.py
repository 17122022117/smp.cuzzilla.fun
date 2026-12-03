"""Tiny HMAC-signed tokens for cookies (session + OAuth state). No external deps."""
from __future__ import annotations

import base64
import hashlib
import hmac
import json
import time


def _b64(data: bytes) -> str:
    return base64.urlsafe_b64encode(data).rstrip(b"=").decode()


def _unb64(s: str) -> bytes:
    return base64.urlsafe_b64decode(s + "=" * (-len(s) % 4))


def sign(secret: str, purpose: str, payload: dict) -> str:
    body = dict(payload, _p=purpose, _t=int(time.time()))
    raw = _b64(json.dumps(body, separators=(",", ":")).encode())
    mac = hmac.new(secret.encode(), raw.encode(), hashlib.sha256).digest()
    return raw + "." + _b64(mac)


def verify(secret: str, purpose: str, token: str | None, max_age: int) -> dict | None:
    if not token or token.count(".") != 1:
        return None
    raw, mac = token.split(".")
    expected = hmac.new(secret.encode(), raw.encode(), hashlib.sha256).digest()
    try:
        if not hmac.compare_digest(_unb64(mac), expected):
            return None
        body = json.loads(_unb64(raw))
    except (ValueError, TypeError):
        return None
    if not isinstance(body, dict) or body.get("_p") != purpose:
        return None
    issued = body.get("_t")
    if not isinstance(issued, int) or time.time() - issued > max_age or issued > time.time() + 60:
        return None
    return body
