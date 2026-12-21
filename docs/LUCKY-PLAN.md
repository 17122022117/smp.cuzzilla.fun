# Lucky block (owner answers 2026-12-21; building)

**Owner's choices (2026-12-21):** the expensive recipe below; *harsher* traps (lava, cage, pit, TNT) allowed
**anywhere**, no protection ("open it next to someone's base, that's on you"); gun parts, attachments, ammo and grenades
in the good outcomes, never a finished gun; chat + Discord hear about jackpots and the odd/funny outcomes only.
**Philosophy (owner 2026-12-21): addictive but not necessarily worth it, like CS2 cases.** Opening one must feel
great (build-up, rarity colours, a reveal sound per tier, the server hearing about jackpots), while the average return
stays below the cost. The odds themselves are honest and readable (`config.yml`, `/smppolish lucky`).
The table is re-balanced for those below; it is shown to the owner again before it goes live.

Break it and something happens: usually good, sometimes a trap, rarely brilliant. Expensive enough that nobody farms it.

## Recipe
Crafting table: **4 gold blocks, 2 diamonds, 1 ender pearl, 1 dropper, 1 amethyst block**.
Roughly 36 gold ingots + 2 diamonds per block. Average return is kept a little *below* that cost, so it's a gamble and
never an income. Can't be moved by pistons, hoppers or the Crafter; only a player breaking it by hand sets it off.

## Table
| Chance | Result |
|---|---|
| **Good, 60 %** | |
| 16 % | 12-24 iron + 8-16 gold ingots |
| 12 % | a stack of food (golden carrots or steak) + 16 XP bottles |
| 10 % | 3-5 diamonds |
| 8 % | one enchanted book, level 30 table quality |
| 7 % | 2-4 ender pearls + 3 golden apples |
| 4 % | a music disc + a random armour trim template |
| new | gun parts for one tier, or an attachment, or a stack of ammo, or 2-3 grenades (never a finished gun) |
| 3 % | diamond tool with two enchantments |
| **Odd, 15 %** | |
| 5 % | a sheep in every colour |
| 5 % | confetti, and everyone online hears about it |
| 5 % | a chest with one dead bush in it |
| **Bad luck, 22 %** (harsher, owner 12-21) | |
| 6 % | the diamonds you put in turn to coal: 2 coal |
| 5 % | three zombies in leather armour around you |
| 4 % | Blindness + Slowness for 15 s |
| 4 % | you're thrown 12 blocks up (with slow falling for the last half, so it scares but rarely kills) |
| 3 % | a charged creeper that explodes without breaking blocks |
| new | a ring of lava around you (one gap to step out of) |
| new | an iron-bar cage around you (break your way out) |
| new | the floor drops: a 10-block pit under you, with water at the bottom |
| new | primed TNT at your feet (real block damage) |
| **Jackpot, 3 %** | |
| 2 % | netherite ingot |
| 1 % | totem of undying |

Never in it: elytra, beacon/nether star, dragon egg, mace parts, spawners, finished guns, creative-only items.

## Rules that keep it fair
- Traps may change blocks anywhere (owner 12-21); everything else never does.
- Mobs only go for the person who broke it, drop nothing, and leave after 60 s.
- Not breakable inside another player's warp area, at spawn, or in deathmatch/KitPvP.
- Cooldown of 10 s per player, so a row of them can't be chained into a mob farm.
- Every result is logged; `/smppolish lucky` can read the table, and the chances sit in `config.yml`.
- One-time hint on crafting the first one, one `/help` line. Jackpots and the odd outcomes are announced in chat and on Discord.
