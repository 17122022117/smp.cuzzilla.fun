# Friends + bases (DRAFT for the owner, 2026-12-26; nothing built)

Decided by the owner 12-26: mutual friends; perks = base access, seeing each other on the map, no friendly fire, join
pings + shared elevators. A base = a base block; it decides who may put shops, mailboxes and turrets there and where the
alarm watches. Blocks and chests stay breakable (still no land claims). Shops at spawn: only their owner can remove them.
A base block can be raided, slowly, and only while its owner or one of their friends is online. Everything marked
**(proposal)** below is open.

## 1. Friends
- **Adding someone.** Sneak + right-click a player with an empty hand, or the Friends page in SMP Settings (list, requests,
  add by name; same page on phone and controller). `/friend <name>` works too, hidden like `/trade`.
- A request waits 7 days, also for someone offline (they see it at login). **(proposal)** Refused = that person can't ask
  again for 24 h. If both ask, they're friends at once.
- **Ending it** needs no consent. Both see one line. Friendly fire comes back **10 s later**, so nobody can unfriend and
  hit in the same second. **(proposal)**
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
- Crafted, one per player. **(proposal)** Recipe: 4 iron blocks, 4 obsidian, 1 ender pearl.
- Its area is a square around the block, full height: 48 blocks each way (97 x 97). Holding or clicking it shows the border.
- **Not** within 150 blocks of spawn **(proposal)**, and not overlapping another base. Bases of friends may touch.
- **Bigger base:** right-click with materials. 48 → 64 for 16 diamonds; 64 → 96 for 4 netherite ingots **(proposal)**. An
  upgrade that would overlap another base is refused before anything is taken. A taken-down block keeps its level.
- **Against trolls:** you can't start a base within 48 blocks of a non-friend's bed. **(proposal)** Otherwise someone could
  plant a base in the home of a player who hasn't made theirs yet, and lock them out of their own base.
- Group bases: one friend owns the block, the others get access as friends. Or several bases side by side form a town.

## 4. What a base does
- Only the owner and their friends can place shops, mailboxes, turrets and alarms inside.
- The base menu lists every stranger's shop and mailbox inside, including older ones. "Send back" returns it with all its
  contents to its owner's "My shops → collect" (mailbox: by mail). Nothing drops, the base owner gets nothing.
- After unfriending, an ex-friend's shop stays until the base owner sends it back.
- No base (never made, or raided): vanilla rules, and nothing can be sent back.

## 5. Raiding a base block
- Breaking takes 2 minutes within reach, whatever the tool. Progress shows to everyone near and falls back when you stop.
- The first hit sets off the alarm: a line in game to the owner and online friends, a Discord DM to the owner.
- Only while the owner or a friend is online **and not AFK**. **(proposal)** If the last of them logs off during a raid, it
  can still be finished for 5 minutes, so logging off is no defence.
- Explosions, pistons, fire and mobs can't touch it.
- When it falls, turrets and alarm switch off, and the block goes back to its owner by mail. No new base within 1 h.
  **(proposal)** Shops and mailboxes stay where they are.

## 6. Guidance
Recipe book + lore; one-time hints: near your bed after 30 min of play, first time a stranger's shop is refused, first
friend request. `/help friends`, `/help base`.

## 7. Tests that must exist
Request/accept/end races between two clients; a hidden player's position never leaves the server; every damage kind in § 2
with friends, strangers and switched off; place/upgrade/overlap at the exact edge; upgrade cost taken exactly once
(disconnect, kill -9); send-back during a purchase and with hopper items arriving (item count before = after); raid with
the owner logging off; launch wipes test friends and bases (`TEST_DATA`).

## 8. Questions for the owner
1. Are 150 blocks around spawn right for the market, or bigger?
2. Costs: recipe, 16 diamonds, 4 netherite ingots: fine, or should 96 cost more?
3. The bed rule (no base within 48 blocks of a stranger's bed): yes?
4. Raid rules: 2 minutes, AFK doesn't count as online, 5 minutes to finish after a logout, 1 h before a new base: yes?
5. Should people see whose base they walk into (one small line at the border), or stay unaware until they hit the alarm?
   Recommendation: no line, so hidden bases stay hidden.
