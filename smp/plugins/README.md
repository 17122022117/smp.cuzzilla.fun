# Custom plugin jars

Jars dropped here are synced by itzg/minecraft-server into `/data/plugins` (= `data/smp/plugins` on the host).
Plugins available on Modrinth go in `MODRINTH_PROJECTS` in docker-compose.yml instead (auto-updated, pinned to the game version).

Every new plugin needs:
1. its commands hidden from players: add LuckPerms negations to `ops.sh perms` (players see vanilla commands only),
2. a command audit as a non-op player,
3. a line in docs/DECISIONS.md (why it was added).
