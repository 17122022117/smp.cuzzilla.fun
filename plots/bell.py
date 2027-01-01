#!/usr/bin/env python3
"""The bell of a server that sleeps (plots/run.sh starts this beside itself, for the plots and for Brawl).

The gateway rings it over Docker's network, on the same computer or from another one (race/SECOND-COMPUTER.md). No port is published.

    POST /wake    somebody wants to play: touches one file, whose time run.sh looks at. Answers like /state
    GET  /state   run.sh's line: "<asleep|starting|running|stopping|backup|broken|full> <since> <why>"

Both only with the secret this server shares with the gateway (X-SMP-Secret); whoever has it can do these two things and no more.
Nothing that is sent is read, kept or passed on. It runs as nobody, who owns that one file.

    bell.py serve <port> <wake file> <state file>          bell.py state <port>   (asks the one on this computer, without waking)
"""
from __future__ import annotations

import hmac
import os
import sys
import threading
import urllib.request
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer

AT_ONCE = 16             # more callers than this at a time are hung up on
NOBODY = 65534


def handler(secret: str, wake: str, state: str):
    class Bell(BaseHTTPRequestHandler):
        timeout = 3              # seconds a caller may take to say what it wants

        def answer(self, code: int, text: str) -> None:
            body = text.encode()
            self.send_response_only(code)
            self.send_header("Content-Type", "text/plain; charset=utf-8")
            self.send_header("Content-Length", str(len(body)))
            self.end_headers()
            self.wfile.write(body)

        def asked(self, what: str) -> None:
            given = self.headers.get("X-SMP-Secret", "")
            if not hmac.compare_digest(given.encode("latin-1", "replace"), secret.encode()):
                return self.answer(403, "no\n")
            if self.path != what:
                return self.answer(404, "no\n")
            try:
                if what == "/wake":
                    os.utime(wake, follow_symlinks=False)
                with open(state, encoding="utf-8", errors="replace") as f:
                    line = f.readline(300).strip()
            except OSError as e:
                return self.answer(500, f"{type(e).__name__}\n")
            self.answer(200, line + "\n")

        def do_GET(self) -> None:
            self.asked("/state")

        def do_POST(self) -> None:
            self.asked("/wake")

        def log_message(self, *_args) -> None:
            pass
    return Bell


class Server(ThreadingHTTPServer):
    daemon_threads = True
    allow_reuse_address = True
    room = threading.BoundedSemaphore(AT_ONCE)

    def process_request(self, request, client_address) -> None:
        if not self.room.acquire(blocking=False):
            return self.shutdown_request(request)
        super().process_request(request, client_address)

    def process_request_thread(self, request, client_address) -> None:
        try:
            super().process_request_thread(request, client_address)
        finally:
            self.room.release()

    def handle_error(self, request, client_address) -> None:
        pass                     # somebody hung up


def main() -> None:
    secret = os.environ.get("SMP_BOT_SECRET", "")
    if len(secret) < 16:
        sys.exit("no secret: nobody could be told from anybody else (./ops.sh secrets)")
    if len(sys.argv) == 3 and sys.argv[1] == "state":
        ask = urllib.request.Request(f"http://127.0.0.1:{int(sys.argv[2])}/state", headers={"X-SMP-Secret": secret})
        with urllib.request.build_opener(urllib.request.ProxyHandler({})).open(ask, timeout=3) as r:
            print(r.read().decode().strip())
        return
    if len(sys.argv) != 5 or sys.argv[1] != "serve":
        sys.exit(__doc__)
    server = Server(("0.0.0.0", int(sys.argv[2])), handler(secret, sys.argv[3], sys.argv[4]))
    if os.geteuid() == 0:
        os.chown(sys.argv[3], NOBODY, NOBODY, follow_symlinks=False)
        os.setgroups([])
        os.setgid(NOBODY)
        os.setuid(NOBODY)
    os.environ.pop("SMP_BOT_SECRET")
    server.serve_forever()


if __name__ == "__main__":
    main()
