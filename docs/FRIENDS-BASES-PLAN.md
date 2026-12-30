# Friends + bases (approved by the owner 2026-12-26; friends LIVE since 2026-12-27, bases since 2026-12-28; raids and protection as built: BASE-PROTECTION.md)

Decided by the owner 12-26: mutual friends; perks = base access, seeing each other on the map, no friendly fire, join
pings + shared elevators. A base = a base block; it decides who may put shops, mailboxes and turrets there and where the
alarm watches. Blocks and chests stay breakable (still no land claims). Shops at spawn: only their owner can remove them.
A base block can be raided, slowly, and only while its owner or one of their friends is online. The owner
said yes to every proposal, with one change: breaking a base block takes 8 minutes, not 2.

## 1. Friends
- **Adding someone.** Sneak + right-click a player with an empty hand, or the Friends page in SMP Settings (list, requests,
  add by name; same page on phone and controller). `/friend <name>` works too, hidden like `/trade`.
- A request waits 7 days, also for someone offline (they see it at login). Refused = that person can't ask
  again for 24 h. If both ask, they're friends at once.
- **Ending it** needs no consent. Both see one line. Friendly fire comes back **10 s later**, so nobody can unfriend and
  hit in the same second.
- No limit on friends. Friends of friends get nothing.
- Friendship belongs to the season worlds. Deathmatch, the KitPvP arena and racing ignore it (you must be able to shoot friends).
- Stored in `friends.yml` through SafeYaml; every rule is decided on the server.

## 2. Perks
- **Map:** friends show as heads on the minimap and world map, in the same dimension. This is the one exception to "no
  players on the minimap" (DECISIONS § Client mods). The server sends positions only between mutual friends, once a second,
  so a modified client learns nothing more. "Hide me" switch in SMP Settings. The web map keeps showing nobody.
- **No friendly fire:** melee, arrows, guns, grenades, wind charges, cars, TNT, crystals and beds set off by a friend, tamed
  wolves. Off only while **both** switched it off. A trap built from lava or falling blocks can't be attributed and still hurts.
- **Join ping:** a soft sound and one line, also when a friend joins a side server. Nothing within 60 s of a relog. Own switch.
- **Elevators:** yours link with friends' elevators in the same column. Unfriending splits them at once.

## 3. The base block
- Crafted, one per player. Recipe: 4 iron blocks, 4 obsidian, 1 ender pearl.
- Its area is a square around the block, full height: 48 blocks each way (97 x 97). Holding or clicking it shows the border.
- **Not** within 150 blocks of spawn, and not overlapping another base. Bases of friends may touch.
- **Bigger base:** right-click with materials. 48 → 64 for 16 diamonds; 64 → 96 for 4 netherite ingots. An
  upgrade that would overlap another base is refused before anything is taken. A taken-down block keeps its level.
- **Against trolls:** you can't start a base within 48 blocks of a non-friend's bed. Otherwise someone could
  plant a base in the home of a player who hasn't made theirs yet, and lock them out of their own base.
- Group bases: one friend owns the block, the others get access as friends. Or several bases side by side form a town.

## 4. What a base does
- Only the owner and their friends can place shops, mailboxes, turrets and alarms inside.
- The base menu lists every stranger's shop and mailbox inside, including older ones. "Send back" returns it with all its
  contents to its owner's "My shops → collect" (mailbox: by mail). Nothing drops, the base owner gets nothing.
- After unfriending, an ex-friend's shop stays until the base owner sends it back.
- No base (never made, or raided): vanilla rules, and nothing can be sent back.

## 5. Raiding a base block
- Breaking takes 8 minutes within reach, whatever the tool; more raiders don't make it faster. Progress shows to everyone
  near. Stopping keeps it for 30 s, then it falls back slowly.
- The first hit sets off the alarm: a line in game to the owner and online friends, a Discord DM to the owner.
- Only while the owner or a friend is online **and not AFK**. If the last of them logs off during a raid, it
  can still be finished for 10 minutes (longer than the 8 it takes), so logging off is no defence.
- Explosions, pistons, fire and mobs can't touch it.
- When it falls, turrets and alarm switch off, and the block goes back to its owner by mail. No new base within 1 h.
  Shops and mailboxes stay where they are.

## 6. Guidance
Recipe book + lore; one-time hints: near your bed after 30 min of play, first time a stranger's shop is refused, first
friend request. `/help friends`, `/help base`.

## 7. Tests that must exist
Request/accept/end races between two clients; a hidden player's position never leaves the server; every damage kind in § 2
with friends, strangers and switched off; place/upgrade/overlap at the exact edge; upgrade cost taken exactly once
(disconnect, kill -9); send-back during a purchase and with hopper items arriving (item count before = after); raid with
the owner logging off; launch wipes test friends and bases (`TEST_DATA`).

## 8. Owner answers (12-26)
150 blocks around spawn; 16 diamonds (48 → 64) and 4 netherite ingots (64 → 96) to enlarge a base; the bed rule; the raid
rules with 8 minutes of breaking; no message when walking into someone's base (hidden bases stay hidden).

## 9. Bases protect (owner, 2026-12-27; replaces "no land claims" and § 4 "vanilla rules" for blocks and chests)
**Decided:** outsiders can't break blocks, open chests or grief in any way inside a base until its base block is broken. Raiding must
stay possible for someone who works for it.

**Proposal (not confirmed yet), so that a protected base can still fall:**
- **Way in:** without one, the owner walls the block in and nobody can ever reach it. A raid starts when an outsider places a craftable
  *breach charge* at the base's edge or wall while the owner or a friend is on (and not AFK). Alarm at once. From then on raiders can dig in
  that base, slower than normal. Containers stay shut. Dug blocks drop nothing, and all of them come back if the raid fails.
- **The block:** 8 minutes of hitting, as before. The block can't be placed where nobody can stand next to it.
- **Defenders who die** during a raid come back at spawn instead of at the bed in the base, and warps into that base are off for everyone
  until the raid ends. Beds aren't destroyed (owner: scratch that idea).
- **It falls:** chests, blocks, everything open to all for 1 hour. The owner can put up a new base after that.
- **It fails:** no hit on the block for 5 minutes, or 30 minutes in total. The same raiders can't try again for 24 hours.
- **Never lost, even then:** /vault, chest shops, mailboxes, graves (10 min).
- **Edges to cover:** TNT, creepers, fire, lava and water from outside, pistons, hoppers, minecarts, cars, ender pearls, item frames, armour stands,
  animals, beds, doors and buttons (usable or not), lucky block traps, borders between bases, server restart mid-raid (dug blocks still come
  back, no dupes), a base placed around someone else's things (their chests stay theirs to open).

### 9b. Owner's answer (12-27): likes the raid rules "for now", plus a shield item
- **Signal Jammer** (his idea, after Clash of Clans' Shield; the name is ours): crafted, put on your base block, no raid can start while it runs. 1, 3
  or 5 real days, "relatively expensive". Proposed: 8 diamonds + redstone / 20 diamonds + gold / 1 netherite ingot + 16 diamonds.
- Proposed limits: 1 day of break after one runs out, no stacking; starting a raid ends your own; not during a raid; visible on the
  block with the time left. After a base falls, the next base starts with a free 1-day jammer.
- **Defenders who die:** spawn may be too harsh (owner). **Decided: back 400-500 blocks away from the base** (a safe
  spot in a random direction), not at spawn.
