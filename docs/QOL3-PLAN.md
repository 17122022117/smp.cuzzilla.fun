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

## Package M: "Season 0" museum world (about 2 sessions)
1. **Import (owner sudo, one command):** a new `deploy/import-old-smp.sh` copies (never moves or modifies)
   `<old server>/world{,_nether,_the_end}` + `plugins/Essentials/warps/` into
   `$SMP_DATA_DIR/smp/season0{,_nether,_the_end}` + `season0-warps/`, owned by the SMP user. Read-only originals.
2. **Upgrade once, offline:**
   - `./ops.sh season0-upgrade` runs a throwaway Paper 26.3 container with `--forceUpgrade` on the copy, so 1.21.11
     chunks don't get converted live while players fly around.
   - Back up the copy first (it's ~3 GB; the big disk has space).
3. **Load it in smp-polish (`Season0.java`):**
   - `WorldCreator` for the three dimensions at startup, with:
     - **a void generator** (missing chunks stay empty: the old world never grows new 26.3 terrain);
     - no mobs, no ticking, no weather, time frozen at a nice hour;
     - `keepSpawnInMemory` off, its own lower view distance.
   - Excluded from `qol.worlds`, the season guard and the archive of the new season.
4. **Visiting:** `/museum` (player command, discovery hint + /help + welcome mention).
   - The player is sent to the old spawn in **spectator**. Their spot, gamemode and health are saved and restored by
     `/museum leave` (or `/museum` again), also after a relog or restart.
   - Not within 15 s of taking damage or PvP (no escaping fights or falls); not from the creative test world.
   - Inventories untouched (spectators can't use them).
   - Entering shows a title card "SEASON 0" with the old season's dates (from the old `level.dat`/logs).
5. **Automatic landmarks:**
   - Every Essentials warp from the old server (`warps/*.yml`: name, world, x/y/z, yaw/pitch) becomes:
     - a `TextDisplay` label floating at the spot (brand colours, visible within ~96 blocks);
     - a `/museum <warp>` destination with tab completion;
     - a marker on the web map (squaremap markers API).
   - Optional, owner's choice later: old Essentials homes as "<name>'s home" labels.
6. **Old maps on walls:**
   - Map ids are global per server, so old map items would show the new season's maps.
   - At import, old `data/map_<id>.dat` pixels are converted into our ImageMaps pixel store under new ids, with a
     remap table.
   - `Season0` swaps each item frame's map item to the remapped id when its chunk loads (`EntitiesLoadEvent`).
   - Images from the old ImageFrame plugin are converted the same way, if its data is readable.
7. **Web map:**
   - Add `season0*` to squaremap's world list with a one-time full render (never re-rendered; the world doesn't
     change). Player tracker off as now.
   - The map page then shows "season 0" next to the current world.
8. **Download:** `./ops.sh archive` gets an option to also zip `season0` (forever accessible, like this season's world
   after it ends).

### Tests
- **Unit:** warp file parsing; map remap table; saved/restored visitor state.
- **e2e (QoL stack with a small fixture "old world" made by a 1.21.11-format generator, or a copy of a few regions):**
  - `/museum` puts the player in spectator at the old spawn and `/museum leave` restores spot, gamemode and health
    exactly, also across a restart.
  - Refused within 15 s of damage.
  - Warp labels exist and `/museum <warp>` teleports there.
  - No new chunks are generated beyond the old ones (void).
  - A remapped old map shows its old pixels.
  - The command tree is vanilla + ours + /museum.
- **Mutation:** the spectator switch off → tests fail.

## Order
M first (smaller; the owner's sudo copy can happen any time; the upgrade runs while V is built), then V.
H (season-end museum) stays as built; Season 0 reuses its read-only ideas but is spectator-only.

## Owner steps (to list in STATUS)
- `! ssh -t homelab 'sudo bash ~/smp/deploy/import-old-smp.sh'` (copy the old world; read-only originals).
- Nothing for voice (no ports, no .env values).

## Verification (end to end)
- Gateway + plugin unit suites and the new e2e suites, plus a full regression before each deploy.
- Live, after deploy:
  - `/museum` as a non-op (spectator, labels, leave restores).
  - The old world on the web map.
  - Two real browsers on the live site talking at different distances, with icons over heads.
