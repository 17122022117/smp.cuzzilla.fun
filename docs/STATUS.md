# Status

_Last updated: 2026-12-03 (gateway written)_

## Phase 0: Planning ✅
- [x] Viability research (webcraft chosen, see DECISIONS.md)
- [x] Architecture + network design around the ISP blocking 80/443
- [x] Project directory created

## Phase 1: Owner prerequisites (see SETUP.md), blocked on owner
- [ ] SSH access to the homelab + Docker/CPU/RAM/nginx info
- [ ] Domain name chosen (`play.` + `mc.` subdomains), static or dynamic IP known
- [ ] Router: forward TCP 8443 → homelab; confirm reachable from mobile data
- [ ] Cloudflare API token (Zone.DNS:Edit, single zone)
- [ ] Discord application + bot invited to the server; client ID/secret, bot token, guild ID
- [ ] Official launcher installed on this PC, 26.3 launched once

## Phase 2: Gateway (`gateway/`) ✅ code done, not yet run against real Discord/Velocity
- [x] Discord OAuth login + membership check (bot token, optional role) + signed cookie sessions
- [x] Username sanitiser + SQLite binding (locked, case-insensitive unique) + admin CLI (`python -m smpgate.cli`)
- [x] `/_auth` for nginx auth_request (204 + `X-SMP-Player`, else 401)
- [x] `/connect` WS↔TCP bridge: Origin check, Eaglercraft-probe close → raw mode, handshake host rewrite,
      Login Start name/UUID rewrite, PROXY v2 header
- [x] Periodic revocation (leavers/banned are kicked within RECHECK_SECONDS)
- [x] pytest: 41 tests incl. end-to-end with fake Discord + fake Velocity (`cd gateway && .venv/bin/python -m pytest`)
- [ ] Verify the Login Start layout against a real 26.3 client (assumed unchanged since 1.20.2: String name + UUID;
      the gateway fails closed with "unexpected login start layout" if it differs)
- [ ] Docker image build (no Docker on the dev PC; build on homelab)

## Phase 3: Server stack
- [ ] docker-compose.yml (velocity, smp, limbo, gateway)
- [ ] Velocity config (offline, modern forwarding, haproxy, announce-proxy-commands=false, limbo fallback)
- [ ] Paper config (anti-xray mode 2, vanilla-parity toggles, view/sim distance)
- [ ] LuckPerms on both: hide non-vanilla commands
- [ ] NanoLimbo container
- [ ] Chunky pre-generation (~5k radius)
- [ ] ops.sh (backup/wipe)

## Phase 4: Client
- [ ] Build webcraft @ 50c8314 on this PC (JDK 17 + 25)
- [ ] Disable the auto-updater
- [ ] Deploy `site/` to homelab `/var/www/mc/game/`

## Phase 5: nginx + TLS
- [ ] certbot DNS-01 cert for `play.<domain>`
- [ ] nginx `mc.conf` on 8443
- [ ] Cloudflare Redirect Rule `mc.<domain>` → `https://play.<domain>:8443/`

## Phase 6: Verification (see PLAN.md § Verification)
- [ ] All 9 checks pass
- [ ] Every friend has tested in their own browser (Chromium/Safari, no Firefox)

## Blockers / notes
- Waiting on owner for Phase 1 items.
