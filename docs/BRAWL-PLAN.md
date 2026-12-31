# Brawl

A remake of **"Super Craft Bros: Brawl"**, the map SethBling made for Minecraft 1.4.7 in January 2013, as a server of its
own beside the others. The original ran on command blocks and redstone. Here a plugin runs it and the arenas are the
original ones. The map itself is not in this repo: whoever runs the server downloads it from its author and installs it with
`./ops.sh brawl-install <map.zip>`.

Status: open to players since 2026-12-31 (how it runs: `brawl/README.md`). No round with several real people yet.

## The game

Up to four players, one colour each (P1 red, P2 green, P3 blue, P4 yellow; the lamp wall is the original's
blue wool, names and sidebar a lighter blue that can be read, the Tab list white like on every server: all on purpose). Step on your colour's plate, then on the plate
under a fighter, press an arena's button. The others get 30 s to find a fighter (then a random one), the lobby 10 s to step on a
colour; nobody who only stands around holds up a second round. Everybody stands on a podium for 7.5 s, 3, 2, 1, fight. Five
lives. Falling off costs one; about 4 s later you are back on one of four spots, protected for 6 s. The last one with lives wins. Who has none
left, or came late, watches. Every 2.5 to 4 s an item falls somewhere within 50 blocks of the middle, often into the void.

| Fighter | Weapon | Jump | Special |
|---|---|---|---|
| Skeleton | bow, Punch I | II | |
| Zombie | shovel, Sharpness II, Knockback II | II | |
| Spider | spider eye, Sharpness II, Knockback I | IV | Speed II |
| Creeper | gunpowder, Knockback I | II | 4 × 64 splash potions of Harming |
| Enderman | eye of ender, Sharpness III, Knockback I | II | 64 ender pearls |
| Blaze | blaze rod, Fire Aspect I, Knockback I + bow, Flame | VI | |
| Cactus | wooden sword, Sharpness I, Knockback I | II | Protection III, Thorns II |
| Wither | bow, Knockback I | VI | Protection III, 4 × 64 splash potions of Wither |

Everybody: leather in their colours, boots with Protection IV and Feather Falling X, nothing wears out.

## Parts

- `core/brawl/Match`: who is in which state, lives, rounds. No Bukkit. Everybody always has exactly one state and every event
  has an answer in every state; `MatchTest` goes through all of them, and has a test for each way the original can get stuck
  (last two falling together, leaving in the middle, a late joiner's button, dying in the fighter room, two on one plate).
- `core/brawl/Kits`, `Drops`, `Arenas`: tables read from the original.
- `core/brawl/Hits147` + `BrawlHits`: fighting. `Brawl`: carries out what `Match` decides. `BrawlArena`: what is in the arenas and
  falls into them. `BrawlGear`: the kits as items, masks. `BrawlView`: what a player sees and hears.
- `core/brawl/Book`: wins, fights, knocked off, falls per player (`brawl-stats.json`), for the tab list and /stats. Practice alone
  counts for nothing.
- `core/brawl/Towers` + `BrawlTowers`: Tower Control. Eight towers with a gold and an iron plate; the last one pressed holds it, also
  when whoever took it falls or leaves. The bridge and the sniper tower raise steps, the sniper tower switches its side's healing
  plate on, the lava tower lights an X in the cellar. The map's own pistons move, then every block is set right.
- `core/brawl/Monsters`: the five monsters and eleven villagers as 1.4.7 made them (damage, sight, slime sizes and how
  close a slime must be to hurt, a skeleton's aim). How they think and move is today's: a large slime hits every 1.8 s on average
  (1.6 s in 1.4.7), a zombie every 1.3 s (1.4 s). Measured alike on both, about 300 gaps each; the limit was 15 % off the original.
- `BrawlRestore`: remembers an arena the first time it is used, and before and after each round puts back only what differs.
- `/again` (same colour, same fighter), `/play` (in line for the next fight), `/leave`: only on this server.
- Asleep until somebody wants in, and all the wiring: `brawl/README.md`. `client/test/test_side_servers.py` fails when a place that
  names the kitpvp arena forgets Brawl.
- `tools/brawl_world.py`: takes command blocks, spawners and redstone out of the old map before it is converted, so nothing
  in it acts by itself. Every start gets a new copy of that map (`plots/run.sh`): with
  auto-save off no chunk is written or unloaded while it runs, and at a stop smp-polish drops them unsaved (measured on 12-30: Paper
  then only writes unfinished chunks outside the map). The copy is there in case that ever fails.

## Hits

`brawl.hits: "1.4.7"` (default) or `"kitpvp"` (the arena's 1.8 numbers, `legacy-combat`). The 1.4.7 rules, checked against
blows measured on an original server (`Hits147Test`):

- Whole health points. No cooldown. Sharpness adds a random 1 to ⌊2.75 × level⌋ per hit. Falling adds a random 0 to half + 1.
- After a hit 10 ticks of protection; a harder one in that time counts for the difference, without a push. Any healing
  (potion, regeneration) ends the protection, so the next hit counts in full.
- Damage goes through sword block, armour (n × (25 − points) / 25, the remainder is carried to the next hit), Resistance,
  then protection enchantments (sum capped at 25, a random half to all of it, capped at 20 of 25).
- Push: old speed halved, 0.4 away and 0.4 up; sprinting and each Knockback level add 0.5 along the view and 0.1 up; Punch
  adds 0.6 per level along the arrow. The server keeps each player's speed, so quick hits add up.
- In the original a push arrived in full, or after one tick of friction (0.546 of it on the ground), **depending only on who
  had joined the server first**. Here it always arrives in full; `brawl.soften-push: true` gives everybody the weaker one.
- No player is moved by whoever stands close, player or monster: in 1.4.7 only the server ran that push, and it takes a player's
  place from their own client (read in both sides' code; measured on a real 1.4.7 client:
  not moved by a player 0.3 to 0.9 beside it or a zombie 0.3 beside it, while a blow in the same run moved it 2 blocks).
  Today's clients do it themselves unless the player's team says no, so `BrawlPushing` has TAB say no for everybody, on this
  server only and without a client build. Players still push monsters, as in 1.4.7 (there the
  zombie went 0.5 to 1.5 blocks away; here it starts at 0.6 between the centres instead of 0.8). With `brawl.hits: "kitpvp"` it is as
  everywhere else (from 0.6 blocks between the centres), without joining again.
- No push arrives stronger than 3.9 blocks a tick each way (the old protocol's limit; only the Hammer reaches it).
- Healing and Harming: 6 points, doubled per level, less with distance. Regeneration was twice as fast as today's.
- Jump effects don't soften a fall.

What is new here: no hidden rooms, a draw when the last ones fall together, leaving and coming back within a minute (20 s when only one
player is left), a colour
kept for "again", watchers in line for a free place, practice alone.

Different from the original in the arenas, on purpose:

- Tower Control starts every round untouched. In the original the towers stayed as the last round left them.
- Its four signs "Gain bonus spawn potions" say "Shows who took it last": the plates never gave any potions there either.
- Nothing runs dry: the healing plates' dispensers held about 1140 potions each.
- Villagers don't open their trades during a fight.
- The wall with everybody's lives stands up to 80 blocks away. A client set to 4 chunks (as the fresh test browser was)
  doesn't draw it from the far edge of the Village or from the watchers' place; the sidebar shows the lives too. At 8 it is there.
