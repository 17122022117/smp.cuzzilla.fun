# Batch 3: proximity voice chat + "Season 0" museum (old SMP world)

## Context
Batch 2 (QoL packages 0, A–H) is done and live. The owner asked two questions (answered in chat: the trade
re-confirmation and the /image materials check already exist and are tested) and requested two new features:
1. **Proximity voice chat**: client-heavy, looks good (status icons over heads like DonutSMP: talking / muted /
   deafened / no voice), with settings in the in-game options. The owner's ISP is strict about voice traffic.
2. **Old SMP showcase**: last year's server (old server dir on the homelab, path in docs/HOMELAB.local.md; MC 1.21.11, ~3 GB, 737 overworld regions +
   nether + end, Essentials warps) as a forever-open, non-playable (spectator) world with automatic landmarks, plus
   a web map. Its files belong to another Linux user, so copying them needs one sudo step from the owner.

Multi-session work like batch 2: write this into `docs/QOL3-PLAN.md`, add a checklist to STATUS.md, record decisions
in DECISIONS.md. Each package ends with tests, mutation checks, docs, commit, push and deploy. Same rigor as before:
unit + e2e with real browser players, ledger/brand/hint checks, and a discovery path for every feature.

## Package V: proximity voice chat (about 3 sessions)

### Transport: no UDP, no WebRTC
All voice goes over one more WebSocket on the existing TLS site, `wss://play.smp.cuzzilla.fun:8443/voice`. To the ISP
it's ordinary HTTPS. It needs no new ports, no STUN/TURN, and exposes no peer IP addresses.
- **Client capture:** `getUserMedia` with echo cancellation, noise suppression and auto gain.
  - 48 kHz mono, encoded to Opus with WebCodecs `AudioEncoder` in 20 ms frames (~24 kbit/s).
  - Fallback when there's no Opus encoder: 16 kHz µ-law (~128 kbit/s).
- **Server relay:** a new `/voice` route in the **gateway** (aiohttp; it already authenticates the session cookie and
  knows each Discord member's bound in-game name, so nobody can speak as someone else).
  - nginx `location = /voice` → gateway, the same way `/connect` is proxied.
  - The relay forwards each frame **only to players within range in the same world**. Positions come from smp-polish:
    - it posts names + world + x/y/z + gamemode 5 times a second to the gateway's internal port (shared secret, like
      the bot events).
    - range 48 blocks, with hysteresis; spectators hear but aren't heard by survival players; dead players stay silent.
  - Server-side gating means a modified client can't listen in from across the map.
  - Caps: one voice socket per player, frame size and rate limits, max ~10 listeners per frame.
- **Client playback:** WebCodecs `AudioDecoder` → a small jitter buffer (60–120 ms) → WebAudio `PannerNode` (HRTF)
  per speaker.
  - Positions come from the client's own entity data every frame, exposed from the TeaVM side (`SmpVoice.java` hands
    JS the listener pose + nearby player positions), so panning and distance fade are smooth and local.
  - Volume: full up to 8 blocks, fading to 0 at 48.
- **Status messages** on the same socket: `talking / muted / deafened / no-mic / off` per player. The relay rebroadcasts
  them to players in range.

### Client UI (overlay, all ours)
- **Icons over heads:**
  - Drawn on a transparent HTML canvas layered above the game canvas.
  - Head positions are projected with the camera's view/projection (exposed from `SmpVoice.java`).
  - Styles: a sound-wave icon pulsing with level while talking, struck mic when muted, struck headset when deafened,
    grey when voice is off. Fades with distance; hidden when F1 hides the HUD, in menus and for players out of view.
  - No Mojang-class patch needed.
- **Settings:** an Options → **"Voice..."** button (next to "Skins...", same `OptionsScreen` hook pattern as
  `SmpSkins.optionsButton`) opens `SmpVoiceScreen`:
  - on/off, and mode: **push-to-talk / voice activation / always on** (owner: players choose; default push-to-talk).
  - push-to-talk key (default V, rebindable in that screen), mute and deafen keys.
  - activation threshold with a live mic level meter, mic volume, voice volume, per-player volume (list of
    nearby players).
  - Saved in localStorage.
- **HUD:** a small mic-state badge in a corner while in the world; a one-time hint the first time: "press V to talk
  (Options → Voice to change)".
- **Mic permission:** asked only when the player turns voice on or first presses the talk key (needs a user gesture).
  Denied → state `no-mic`; they can still listen.

### Files
- **Client overlay:**
  - `client/overlay/.../smp/SmpVoice.java`: state, key handling, pose export.
  - `SmpVoiceScreen.java`.
  - A JS module `client/smp-voice.js`, inlined like `smp-guard.js` through `apply_smp.py`: capture, codec, socket,
    WebAudio and the icon canvas.
  - Anchored edits in `apply_smp.py` (`SmpLock.install` wires it up).
- **CSP:** `nginx/smp-csp.conf` needs `connect-src` for `/voice` (same origin; mic permission comes from the
  `Permissions-Policy` header if one is set).
- **Gateway:** `gateway/smpgate/voice.py` (relay, range index, limits) + routes in `app.py` + tests.
- **smp-polish:** `VoicePositions.java` (5 Hz POST of positions + world + mode; reuses the `DiscordRelay` HTTP client
  pattern).
- **Docs:** DECISIONS (why WebSocket/TCP), README untouched (no feature lists there).

### Tests
- **Gateway unit tests:**
  - range gating with hysteresis, worlds, spectators.
  - cannot spoof another name.
  - limits; dropping a socket.
- **Browser e2e:**
  - Two Playwright players with fake mics (`--use-fake-device-for-media-stream` + a WAV file as the mic).
  - A talks: B receives frames at 10 blocks, not at 60 and not in another world.
  - B's playback level falls with distance (WebAudio analyser).
  - Each talk mode works; mute/deafen states appear in the other client's icon state.
  - The overlay draws the right icon at the projected head position (screenshot + state hook).
- **Perf:** relay CPU at 10 simulated talkers; client frame time with voice on.
- **Mutation:** voice range gating off → tests fail.

## Package M: "Season 0" museum (separate server + web map) (about 2 sessions)
Owner (2026-12-05, after a first in-SMP version): Season 0 must be SEPARATE from the SMP (a /museum command where
people play is an escape hatch from fights). So: its own small server + the web map; nothing in the SMP.

Done so far:
- [x] `deploy/import-old-smp.sh` (owner ran it): read-only copy → `$SMP_DATA_DIR/season0-import/{world,world_nether,
      world_the_end,meta/{warps,usercache.json,imageframe,logs.txt}}` (3.1 GB).
- [x] `./ops.sh season0-upgrade`: Paper 26 has NO --forceUpgrade ("not yet implemented"); a throwaway Paper (same jar,
      no network) starts once on a copy and migrates the legacy layout → `$DATA/season0-upgrade/season0/` = a standalone
      26.x world (level.dat + dimensions/minecraft/{overworld 737 regions, the_nether 32, the_end}). Chunks convert on
      first load (DataConverter). Old spawn 160 68 -176; season dates 21 feb – (last log) 2026; 128 old maps.
- [x] `core/Landmarks` (+ tests): 86 warps → landmarks (same base name + within 64 blocks merge; any warp name works).
- [x] `Season0.java` museum-server mode (`season0.server: true` only there): all worlds auto-save off + frozen
      (time, weather, mobs, random ticks, fire), everyone but ops spectator (mode changes refused), portals off,
      labels (TextDisplay, non-persistent, spawned on chunk load, "name / set by <old player>"), `/go [place]`
      (spawn or landmark, tab list), SEASON 0 title + dates on join. `getDefaultWorldGenerator` = void (bukkit.yml
      `worlds.season0*.generator: SmpPolish`) so missing chunks stay air.
- Learned: on a normal server Paper 26 keeps extra worlds as dimensions of the main level (it MOVED ./season0 into
  <level>/dimensions/minecraft/season0) → another reason for a separate server where season0 IS the main level.

Done (session 2):
- [x] compose service `museum` (itzg Paper, LEVEL season0, spectator forced, peaceful, 1.5 GB, squaremap on
      127.0.0.1:8125) + `museum/` (paper-global forwarding, polish.yml museum mode, squaremap config). `./ops.sh
      season0-install [--force]` copies the prepared world + meta (warps, usercache, logs, spawn.txt, ImageFrame data),
      starts it, renders the map once.
- [x] Void: Paper only takes a plugin generator for the default world at load STARTUP (smp-polish is POSTWORLD), so
      instead `tools/season0_void.py` rewrites every dimension's world_gen_settings.dat to an empty flat generator
      (no layers, the_void, no structures): missing chunks are air at the engine level.
- [x] Nothing written back: auto-save off is NOT enough (unloads and the shutdown save still write): chunk unloads
      are marked no-save and Season0.shutdown() unloads every chunk unsaved before Paper's final save (tested).
- [x] Routing: client page `/season0/` (same files; smp-guard picks `/connect/season0`), gateway `/connect/season0`
      → handshake host `season0.museum`, Velocity forced host → museum. nginx `/season0/`, `/connect/season0`,
      `/season0-map/` (all behind auth_request). SMP server links: map, season 0, repo; welcome + /help mention it.
- [x] SMP commands hidden + refused on the museum; `/go` only there.
- [x] Last year's ImageFrame pictures (15, some animated → first frame) restored onto their old map ids with the
      /image renderer (`season0.imageframe`, `imageframe-skip` to leave pictures out).
- [x] Tests: gateway route test; `qol/test_season0.py` 7/7 with a second Paper in the e2e stack (real browser on
      /season0/: lands on the museum not the SMP, spectator at the old spawn, mode change refused, /go + labels +
      nether, SMP commands gone, void beyond old chunks, ImageFrame picture back, nothing saved across a restart);
      mutation (museum mode off) → 6/7 fail.

Still to do:
- [ ] Deploy: client push, homelab pull + build-polish, `./ops.sh season0-install`, `docker compose up -d velocity`,
      owner re-runs deploy/homelab-root.sh (nginx /season0/ + /connect/season0 + /season0-map/).
- [ ] `./ops.sh archive season0` download link announced (optional).

## Done (2026-12-05): animated GIF image maps (was "Later")
After voice chat: `/image` accepts animated GIFs (like the old server's ImageFrame): decode every frame (ImageIO GIF
reader, frame delays, disposal), per-frame dithered tiles, a renderer that switches frames on a shared clock (only
sends changed maps; frame/size caps so it can't lag: e.g. ≤ 4×4 maps, ≤ 64 frames, ≥ 50 ms per frame), persisted
like static pictures. Season 0 needs this too (owner, 2026-12-05: last year's animated GIF maps currently show only
their first frame): the ImageFrame import then restores every frame (url_animated pictures: per-map frame lists in
meta/imageframe/data/<n>/data.json, frame PNGs already 128²) instead of frame one.

## Order
M first (import + prepare done), then V.
H (season-end museum) stays as built; Season 0 reuses its read-only ideas but is spectator-only.

## Owner steps (to list in STATUS)
- [x] import-old-smp.sh (done 2026-12-05).
- Nothing for voice (no ports, no .env values).

## Verification (end to end)
- Gateway + plugin unit suites and the new e2e suites, plus a full regression before each deploy.
- Live, after deploy:
  - `/museum` as a non-op (spectator, labels, leave restores).
  - The old world on the web map.
  - Two real browsers on the live site talking at different distances, with icons over heads.
