# Server plugins

Jars and folders here are synced by itzg/minecraft-server into `/data/plugins` (= `data/smp/plugins` on the host).
Plugins available on Modrinth go in `MODRINTH_PROJECTS` in docker-compose.yml instead, pinned to a version id.

| Plugin | Source | Why |
|---|---|---|
| LuckPerms, Chunky | Modrinth | permissions (hiding commands), world pre-generation |
| TAB 6.2.1 | Modrinth `tab-was-taken:HlsRTW5F` | branded tab list + numbers under name tags, on EVERY server; config in `TAB/` here |
| PlaceholderAPI 2.12.3 | Modrinth `placeholderapi:pIvQcXW8` | carries smp-polish's `%smppolish_*%` values into TAB (every server) |
| smp-polish | `smp/polish/` (ours) → `./ops.sh build-polish` → `smp-polish.jar` here (gitignored) | chat format + flair, /stats, milestones, day counter |

`TAB/*.yml` is TAB's stock 6.2.1 config with our edits (see the header comment in `TAB/config.yml`): diff against the new stock
file when upgrading. The sync does not overwrite a file that is newer in `data/<server>/plugins`, so after editing one here,
delete the copies in `data/{smp,kitpvp,fps,museum,race,plots,brawl}/plugins/TAB/` before restarting those servers.

## The tab list on every server (owner 2026-12-23)
The smp, the KitPvP arena (kitpvp), the deathmatch (fps), Season 0 (museum), the racing server (race), the plots and Brawl (brawl) all run TAB + PlaceholderAPI (same pinned
Modrinth versions, `MODRINTH_PROJECTS` of each service) with **one shared config**: docker-compose mounts this `TAB/` folder
on every server (`./smp/plugins/TAB:/plugins/TAB:ro`), so they can never drift apart. Never copy it per server: what
differs comes from smp-polish placeholders (`TabLines.java`), which know which server they run on:

| Placeholder | smp | kitpvp | fps (deathmatch) | museum (Season 0) | race | brawl |
|---|---|---|---|---|---|---|
| `%smppolish_tab_info%` (footer) | day N | ⚔ kitpvp · kills · K/D · best streak | time left · your score · the leader | last year's world · N visitors so far | the track · your best lap, race lap or drift run there; in the lobby races · wins · podiums | brawl · wins · fights · knocked off |
| `%smppolish_tab_suffix%` (after names) | ☠ deaths ⏱ playtime | ⚔ kills ☠ deaths | ⚔ kills ☠ deaths (this round) | nothing | 🏆 wins; on a drift map their best run | ♥ lives in a fight, else 🏆 wins |
| `%smppolish_below%` / `_below_fancy%` | ☠ deaths | ⚔ kills | ⚔ kills (this round) | off (`disable-condition`) | off | off |
| `%smppolish_network%` (footer) | "6 online: 3 smp · 1 kitpvp · 1 deathmatch · 1 brawl" on all of them | | | | | |
| `%smppolish_server%` | `smp` | `kitpvp` | `fps` | `museum` (for TAB conditions) | `race` | `brawl` |

Brawl (`brawl`): the footer has your wins, fights and how many you knocked off; after a name ♥ lives in a fight, else 🏆 wins; nothing
under names.

The shared parts are the same everywhere: header (wordmark + brand line), ping column, input badge before names
(`%smppolish_input%`), AFK mark.

**Network line.** Velocity knows who is where: our Velocity plugin `velocity-return/` (smp-return) sends every backend
with players on it the count per server over plugin messaging (channel `smp:network`, `NetworkCounts.java`) right after
anyone joins, hops or leaves, and every 5 s regardless (a restarted backend has it again within seconds). It drops any
message a client sends on that channel, so the counts can't be forged. smp-polish renders the line (`core/NetworkLine`;
labels, order and hidden servers in its config.yml `tab.network`; the waiting room shows as "reconnecting"; the server
you are on is drawn in the glow colour). No counts for 20 s (an old smp-return) = "N online" for that server alone.

**A new server**: give it smp-polish (and a line in `TabLines.serverName`), TAB + PlaceholderAPI in `MODRINTH_PROJECTS`, the `TAB/`
mount, a label in `tab.network.labels` keyed by its Velocity name, and its own numbers through `TabLines.source(...)`; without a
source it shows just its name. `test_configs.py` fails for a server with our plugin and no tab list (racing opened without one, 12-29).
Commands stay hidden on their own (see below: side servers allow-list the command tree).

Side servers have no LuckPerms: TAB's and PlaceholderAPI's commands are hidden there by smp-polish alone (`hide-commands`
puts `/tab` and `/papi` behind `smppolish.admin` on every server; the side servers send a non-op an allow-listed
command tree; Bukkit's own commands are denied per player). `qol/test_hidden_commands.py` types the hidden list on
the servers and pins each one's tree.

smp-polish reads its private overrides (season start, inside-joke lines, extra blocked flair words) from `smp/private/polish.yml`
(gitignored, mounted at `/private`). Every key in `smp/polish/src/main/resources/config.yml` can be overridden there.

Every new plugin needs:
1. its commands hidden from players: add LuckPerms negations to `ops.sh perms`; if the plugin declares a command without a
   permission (TAB, PlaceholderAPI do), add it to `hide-commands` in smp-polish's config,
2. a command audit as a non-op player,
3. a line in docs/DECISIONS.md (why it was added).
