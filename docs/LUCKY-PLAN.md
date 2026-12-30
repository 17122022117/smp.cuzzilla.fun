# Lucky block (owner answers 2026-12-21; odds table approved by the owner 2026-12-21; LIVE since 2026-12-27, the reel since 2026-12-28)

Code: smp-polish `LuckyBlocks` + `core/LuckyTable`; chances in `config.yml` `lucky-blocks:`; look `client/icons/make_lucky.py`.
Tests: `core/LuckyTableTest` (gradle), `client/test/qol/test_lucky.py` (e2e, every outcome), `qol/test_lucky_hard.py` (stop/crash mid-spin, traps on awkward ground), `qol/test_reel.py` + `test_reel_client.py` (the reel), `bot/tests` (`lucky` event),
`test_configs.py` (the /help odds match the table).

**Owner's choices (2026-12-21):** the expensive recipe below; *harsher* traps (lava, cage, pit, TNT) allowed
**anywhere**, no protection ("open it next to someone's base, that's on you"); gun parts, ammo and grenades
in the good outcomes, never a finished gun; chat + Discord hear about jackpots and the odd/funny outcomes only.

## Philosophy: "addictive but not necessarily worth it, like CS2 cases" (owner 2026-12-21)
- **A gamble, never an income.** On average about 38 % of the recipe's worth comes back (iron-ingot values, the unit
  test keeps it between 35 % and 50 %). Owner 2026-12-26: scary to open (45 % traps, was 24), the good stuff rare, "you
  buy a lot of them for a lot of money not expecting a profit". Nobody gets rich opening them; people open them because opening feels good.
- **Opening must feel great.** The block rises and spins for ~1.8 s; its glow flickers through the rarity colours with
  a tick each change, the ticks spacing out like a wheel coming to rest; a bell, then the reveal: the tier's title in its
  colour, a burst in that colour, a sound per tier. Jackpots: a totem burst and a toast sound for the whole server.
- **Near miss.** The last flicker before the result is the tier just above it (a trap teases rare, a common teases
  uncommon...). The spin never flashes gold: gold on screen always means a jackpot.
- **Honest odds.** The real chances are in `config.yml`, on `/help lucky` (by tier; a test keeps them equal to the
  table) and in `/smppolish lucky` (by tier and per outcome). The near miss is a show only: the result is rolled at the
  break, before the spin starts, and nothing about the odds changes.
- **A tally.** Every player's opened count and best pull are kept (lucky.yml); ops read them in `/smppolish lucky` with
  the last results. Rare jackpots are heard by everyone (chat line, server-wide sound, Discord post).

## The reel (owner 2026-12-26, DECISIONS.md § Lucky block reel)
The opener sees a strip of 38 items stand still for `reel-rest-ticks` (0.5 s, an unlock sound), then roll past a marker for `reel-ticks` (6 s),
one tick per item, then a card with exactly what it was in its tier's colour. Traps carry hazard tape. Jackpots get the big card. Enter, a tap on it or d-pad down skips; SMP Settings › Map, waypoints & HUD switches it off (then the ~1.8 s
opening above). `lucky-blocks.reel: false` switches it off for everyone. The odds are the same either way.

## Recipe
Crafting table: gold block in each corner, a diamond top and bottom middle, **ender pearl · dropper · amethyst block**
across the middle row (36 gold ingots + 2 diamonds + a pearl ≈ 113 iron-ingot units). In the recipe book; season worlds
only (the smp, not deathmatch, KitPvP or the museum).

## Final table (sums to 100; tiers coloured like CS2)
| Tier (colour) | Chance | Outcome | What |
|---|---|---|---|
| **common** (grey `#b0c3d9`) 31 % | 8 % | metals | 32-48 iron + 24-40 gold ingots |
| | 6 % | food | 48 golden carrots + 24-32 bottles o' enchanting |
| | 5 % | gadget | one of: a hang glider, a two-way radio, 2 elevators (those switched on here) |
| | 4 % | sheep | a sheep in every colour (16) · *announced* |
| | 4 % | confetti | confetti and nothing else · *announced* |
| | 4 % | dead-bush | a chest with one dead bush in it · *announced* |
| **uncommon** (blue `#4b69ff`) 15 % | 4 % | pearls | 6-10 ender pearls + 4-6 golden apples |
| | 3 % | discs | 2 random music discs + 2 random armour trim templates |
| | 4 % | guns | one of: gun parts for one tier (t1 50 / t2 35 / t3 15, + a stock), 64 rounds of one ammo kind, 3 grenades. Never a finished gun; only where guns are crafted (else rerolled) |
| | 4 % | cars | one of: a chassis, engine or body (t1 50 / t2 35 / t3 15), 4 wheels + 2 seats, 2 tyres + 2 repair kits; only where cars are on |
| **rare** (purple `#8847ff`) 5 % | 3 % | diamonds | 10-16 diamonds |
| | 2 % | books | 3 enchanted books (level-30 table quality) |
| **epic** (pink `#d32ce6`) 1 % | 1 % | tool | a diamond pickaxe/axe/shovel/sword enchanted at level 30 + 3 diamonds |
| **jackpot** (gold `#ffd700`) 3 % | 1 % | netherite | 3 netherite ingots · *announced* |
| | 1 % | totem | a totem of undying + 2 golden apples · *announced* |
| | 1 % | loader | a chunk loader (3 diamond blocks + netherite; still 2 placed per player) · *announced* |
| **trap** (red, brand blood) 45 % | 2 % | coal | your diamonds turned to coal: 2 coal |
| | 9 % | zombies | 3 zombies in gold leather around you (no burning in daylight) |
| | 3 % | blind | Blindness + Slowness II for 15 s |
| | 4 % | launch | thrown 12 blocks up; slow falling once past half the fall |
| | 8 % | creeper | a charged creeper 3 blocks ahead; its blast breaks no blocks |
| | 7 % | lava | a 5x5 ring of lava sunk into the ground around you, one gap where you look (it never spreads) |
| | 3 % | cage | iron bars around you and over your head (16 + 9) |
| | 4 % | pit | a 3x3 shaft 10 deep under you, water at the bottom |
| | 5 % | tnt | primed TNT at your feet (2.5 s, real block damage) |

Never in it: elytra, beacon/nether star, dragon egg, mace parts, spawners, finished guns or cars, creative-only items.

## Rules that keep it fair
- Only a player breaking it by hand opens it; it never drops itself (silk touch included). Pistons, explosions, fire
  and endermen can't take it; the Crafter can't use it as wool.
- Traps may change blocks anywhere (owner 12-21), but never bedrock-hard blocks, block entities (chests, furnaces...),
  or what other features guard (graves, chunk loaders, elevators, signal pods, lucky blocks): the trap's block list
  goes through the same explosion event those features clean.
- What a trap digs out (the pit's shaft, the lava ring's cells) is deleted, whatever it is (owner 12-22: harsh traps
  anywhere is the design; the skeptic pass briefly made built blocks drop as items, reverted). The lava ring only
  fills cells that hold it in: next to a hole or a trench those cells stay ground. Mob and TNT traps happen where the
  opener is, in the opener's dimension.
- The result is owed from the break on (lucky.yml `owed:`): leaving, switching servers, dying, a stop or a crash only make it
  wait, loot and trap alike, until the opener is back (traps: until they stand on solid ground). After a crash, a block the rolled-back world still has is a lucky block
  again (its look display is the witness).
- The item is never fuel: a furnace won't burn it (SpecialItems, like the crafting and Crafter guards).
- Trap mobs only go for the opener (other targets cancelled, they can't hurt anyone else), drop nothing, and leave
  after 60 s or when the opener logs off.
- 10 s cooldown per player, from one opening to the next.
- Every result is logged (server log + the last 30 in `/smppolish lucky`). A table that doesn't add up to 100 closes
  lucky blocks and tells the owner.
- Discord: jackpots always; the odd ones at most 2 per player and 8 in all an hour (bot throttle).

## Discovery (owner 2026-12-21: "advertised properly but not too in their face")
Each hint once per player, ever, in the action bar, at the moment it helps:
1. at a crafting table with gold blocks: the recipe in words + "it's in your recipe book";
2. within 6 blocks of a placed one (in sight): what it is + "/help lucky";
3. crafting or placing one: place it, break it by hand, a gamble, the cooldown;
4. 4 s after the first opening: "every outcome and the real odds: /help lucky".
5. 7 s after the first opening with the reel: how to skip it and where to turn it off.
The item's lore says it in one line; `/help features` → `/help lucky` (recipe, how to open, the odds by tier, the trap rules).
