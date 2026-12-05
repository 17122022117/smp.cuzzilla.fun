# Season 0 museum server

Last year's world, open forever, spectators only, on its own small Paper server (compose service `museum`), never
inside the SMP (owner: no escape hatch where people play). docs/QOL3-PLAN.md package M; smp-polish `Season0.java`
runs in museum mode here (`polish.yml`: `season0.server: true`).

- Reached from the site: `/season0/` serves the same client as `/game/`; its page guard connects to `/connect/season0`;
  the gateway puts `season0.museum` in the handshake; Velocity's forced host sends that to this server.
- World: `$SMP_DATA_DIR/museum/season0` (copied by `./ops.sh season0-install` from the prepared, untouched copy).
  Auto-save is off: nothing is ever written back. Missing chunks stay air (every dimension's generator was set to an
  empty flat one by `tools/season0_void.py` in `./ops.sh season0-upgrade`).
- Web map: squaremap here, published on 127.0.0.1:8125, nginx `/season0-map/` behind the login. Rendered once.
