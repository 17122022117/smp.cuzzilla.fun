"""Ports for the test servers that stay ours from the pick to the bind.

A stack picks its ports first and binds some of them 20+ seconds later. Asking the kernel (bind to port 0) gives a port
from the range every outgoing connection also uses, so with several stacks side by side another program could sit on the
stack's web port by then (gate 2026-12-27: 15 tests got ERR_EMPTY_RESPONSE from somebody else's server). These ports are
below that range, and a lock file per port keeps other test runs off it until this process ends.
"""
import fcntl
import os
import random
import socket
import tempfile
from pathlib import Path

FIRST, LAST = 20000, 31999            # below net.ipv4.ip_local_port_range (32768-60999)
LOCKS = Path(tempfile.gettempdir()) / f"smp-test-ports-{os.getuid()}"
_held: dict[int, object] = {}         # open lock files: the kernel drops the locks when the process ends


def free_port() -> int:
    LOCKS.mkdir(mode=0o700, exist_ok=True)
    for _ in range(500):
        port = random.randint(FIRST, LAST)
        if port in _held:
            continue
        f = open(LOCKS / str(port), "w")
        try:
            fcntl.flock(f, fcntl.LOCK_EX | fcntl.LOCK_NB)
            with socket.socket() as s:
                s.bind(("0.0.0.0", port))
        except OSError:
            f.close()
            continue
        _held[port] = f
        return port
    raise RuntimeError(f"no free port between {FIRST} and {LAST}")
