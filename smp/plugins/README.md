# Server plugins

Jars and folders here are synced by itzg/minecraft-server into `/data/plugins` (= `data/smp/plugins` on the host).
Plugins available on Modrinth go in `MODRINTH_PROJECTS` in docker-compose.yml instead, pinned to a version id.

| Plugin | Source | Why |
|---|---|---|
| LuckPerms, Chunky | Modrinth | permissions (hiding commands), world pre-generation |
| TAB 6.2.1 | Modrinth `tab-was-taken:HlsRTW5F` | branded tab list + deaths under name tags; config in `TAB/` here |
| PlaceholderAPI 2.12.3 | Modrinth `placeholderapi:pIvQcXW8` | carries smp-polish's `%smppolish_*%` values into TAB |
| smp-polish | `smp/polish/` (ours) → `./ops.sh build-polish` → `smp-polish.jar` here (gitignored) | chat format + flair, /stats, milestones, day counter |

`TAB/*.yml` is TAB's stock 6.2.1 config with our edits (see the header comment in `TAB/config.yml`): diff against the new stock
file when upgrading. The sync does not overwrite a file that is newer in `data/smp/plugins`, so after editing one here,
delete the copy in `data/smp/plugins/TAB/` before restarting.

smp-polish reads its private overrides (season start, inside-joke lines, extra blocked flair words) from `smp/private/polish.yml`
(gitignored, mounted at `/private`). Every key in `smp/polish/src/main/resources/config.yml` can be overridden there.

Every new plugin needs:
1. its commands hidden from players: add LuckPerms negations to `ops.sh perms`; if the plugin declares a command without a
   permission (TAB, PlaceholderAPI do), add it to `hide-commands` in smp-polish's config,
2. a command audit as a non-op player,
3. a line in docs/DECISIONS.md (why it was added).
