# Guns in survival: play-through review (2026-12-21)

The survival side of guns, played end to end the way a player meets it (real browser, local stack, survival world),
plus a read of every path in `Guns`, `Gunsmith`, `AttachMenu`, `Grenades`, `SpecialItems`, `Graves` and `Vault`.
Tests: `client/test/qol/test_guns_survival_play.py` (new), `test_guns_survival.py`, `test_gunsmith.py`,
`test_attachments.py`, `test_grenades.py`. **Balance values were not changed: the table at the end is a proposal for the
owner.**

## What a player does, and what works
| Step | How | Verdict |
|---|---|---|
| First gunpowder (or gun item) | one-time hint: guns are made at a Gunsmith's Bench, craft one from the recipe book | works |
| Gunsmith's Bench | its own block since this pass (below): craft, place, right-click; sneak + block still places | works (new tests) |
| Parts | barrel, receiver, stock, precision parts, netherite mechanism; parts can need parts | works, incl. a tier-3 gun from raw materials through every part with exactly its cost taken (new test) |
| Guns | 36 survival guns in tier rows (t1 iron, t2 Nether, t3 netherite); RPG/M320 deathmatch only | every gun's recipe resolves to real items (new test) |
| Ammo | crafting grid, shapeless, gunpowder is the gate | works; **was missing from the recipe book (fixed)** |
| Grenades | bench, last row | works (test_grenades.py) |
| Attachments | bench → Attachments for the gun in hand; fit = full cost, remove/swap = half back | works (test_attachments.py) |
| Wear | vanilla bar, 800/1200/1600 shots by tier; worn = dry click, never breaks | works; **vanilla could still wear/break it through a pig (fixed)** |
| Repair | bench, gun in hand: 1 barrel + 2 iron | works (test_gunsmith.py) |
| Gunfire noise | idle monsters within 24 blocks come over (once a second) | works (test_guns_survival.py) |
| Death | grave keeps the gun with magazine, wear and attachments | works (new test: identical components after the grave) |
| Storage/trade | graves + /vault store items as full serialized stacks; hoppers/chests are vanilla moves | no loss path found |
| Dupes | Crafter, crafting grid, stonecutter refuse our items (SpecialItems); anvil/grindstone/enchanting refuse guns + parts; the bench menu cancels every click into it; attachment refunds round down and a swapped-out gun aborts the fit | none found |

## Bugs found and fixed
1. **Ammo recipes weren't in the recipe book.** Custom recipes are never discovered on their own, so a player had only
   the hint and `/help` to learn them. Now discovered on join (and for those online when the recipes load), like the
   elevator, glider and chunk-loader recipes. Test: `test_ammo_recipes_are_in_the_recipe_book`.
2. **Pigs followed anyone holding a gun.** Guns sit on a carrot on a stick, which tempts pigs. A guard turns the pig
   away unless the player also holds a real carrot/potato/beetroot/carrot on a stick. Test: `test_pigs_dont_follow_a_gun`
   (control: a carrot still brings the pig).
3. **Vanilla durability on guns.** Using a carrot on a stick on a saddled pig costs 7 durability and turns it into a
   fishing rod when it breaks; on a gun near worn that would destroy it. Our wear writes the damage component itself, so
   every vanilla damage event on a gun is now cancelled. Test: `test_riding_a_pig_never_wears_or_breaks_a_gun`.

4. **Found while moving the bench (fixed):** with a gun in hand, the client only lets a right-click through to a
   block it knows opens something (it used to know the fletching table), so the new bench needed a client check
   (`SmpGuns`: polished deepslate + the bench display). The bench's look was black (an item display inside a solid
   block gets light 0): it now takes the light of its open neighbours. The look-at panel named it "Polished
   Deepslate": custom blocks now show their display's name.

Test run (local stack, client build with the bench model, load 10): gunsmith, survival play, survival, attachments,
grenades, chunk loader, client mods: 42/42 pass. Gradle `test jar` passes.
A first run on the older client failed the 2 gun-in-hand bench tests (finding 4) and the pig control (the pig started
outside the 10-block lure range: a test fault, fixed).

## The Gunsmith's Bench as its own block (owner request, 2026-12-21)
Replaces "any fletching table". Decision and reasons: DECISIONS.md § Survival crafting.
- **Look:** original art (`client/icons/make_bench.py`, tracked): dark steel worktop with corner bolts, a vise and a
  brand-green crosshair; walnut cabinet with a steel drawer and a small green cross. It's shown on an item display
  around a polished deepslate block, the same way as the chunk loader, and as the item's model. It needs the client
  build that embeds `client/icons` (the next client push).
- **Recipe** (recipe book, discovered on join): `I R I / I C I / L L L`. I = iron ingot, R = redstone,
  C = crafting table, L = any log. That's 4 iron + 1 redstone, the same price range as one tier-1 gun's parts, so it's
  a small first step that never gates anything (a tier-1 gun already needs 7 iron). An anvil or an iron block would
  cost 31 or 9 iron before the first pistol, which puts a "day 1 gun" out of reach.
- **Block:** placed and broken like any block, and it drops itself. It can't burn and is mined with a pickaxe.
  Restarts keep it: positions live in the chunk's persistent data. Explosions, pistons (push and pull), fire, withers
  and endermen leave it alone. The item can't be crafted or stonecut into slabs or walls (SpecialItems), and creative
  breaking drops nothing. If `/setblock` removes the block, the bench record is dropped when its chunk next loads.
- **Transition:** before the season starts, a fletching table still opens the menu, and the first time a player uses
  one a hint says "the Gunsmith's Bench is its own block now · craft one (recipe book) · fletching tables go back to
  normal when the season starts". From the season start, fletching tables are vanilla again: the season world is
  fresh, so nobody loses a bench mid-season. Switch: `guns.gunsmith.fletching-until-season`.
- **Discovery:** recipe book; the item's lore ("place it, then right-click it: gun parts, guns, grenades, repairs,
  attachments · break it to take it with you · /help guns"); hint `gunsmith` on the first gunpowder or gun item picked
  up; hint `gun-bench` when crafting or placing one; `/help guns` names the recipe. The part lore and the worn-gun line
  no longer mention fletching tables, and a unit test keeps every message free of them.
- **Tests:** `test_gunsmith.py::test_the_bench_is_crafted_placed_used_and_broken` (real crafting-grid clicks → place
  → menu → pickaxe → the bench item back, no plain deepslate), `::test_explosions_and_pistons_leave_the_bench_alone`,
  `::test_a_fletching_table_is_the_old_bench_only_before_the_season`; `ConfigTest.gunBenchIsItsOwnBlock`. The other bench
  tests (gunsmith, attachments, grenades, survival play) now use the new block.

## Time to each tier (a normal survival day = 20 min; for a small group)
Raw totals per gun, worked out from the recipes in config.yml (the bench itself adds 4 iron + 1 redstone once):

| Tier | What it really takes | Realistic first gun |
|---|---|---|
| t1 | 7 iron, 1 gold, 2 redstone (+4 planks, 1 leather for long guns; +2 copper, 1 amethyst shard for scoped ones) | **day 1** (iron from caves; redstone usually by the first night) |
| t2 | t1 + 1 blaze rod, 4 quartz, 2 more redstone (M1014: 2 blaze rods) | **day 2-4**: the first Nether fortress visit |
| t3 | t2 + 1 netherite ingot (4 scrap + 4 gold) + 2 diamonds (snipers +2 diamonds, LMGs +2 iron blocks) | **day 4-8**: four ancient debris (was day 3-6 with 1 scrap) |
| ammo | gunpowder: 6 pistol / 5 rifle / 2 shells / 1 sniper round each | the real gate from day 1 on |

Gunpowder per full magazine: pistols 1-3, SMGs 4-8, assault rifles 6, battle rifles/DMRs 4, bolt snipers 5 (5 rounds),
M107 10, LMGs 15-20, shotguns 1-4. A creeper drops 0-2 (≈1). Automatic guns need a creeper farm; wear (≥ 800 shots =
≥ 133 gunpowder of pistol rounds) almost never matters before ammo does.

## Balance proposal: **owner decided 2026-12-21**, applied on this branch
Applied: #1 (Kar98 to tier 2: Nether cost and tier-2 durability, damage unchanged), #2 (a full netherite ingot),
#3 (repair by tier, t2 and t3 each the t1 price plus their item: t2 +2 quartz, t3 +1 diamond), #4 (rifle yield 5).
Kept: #5, #6 (durability unchanged), #7. Pinned by `GunsmithRulesTest.ownerBalance20261221` and the e2e repair-cost check.
The table below is the proposal as it was put to the owner.

| # | Now | Proposal | Why |
|---|---|---|---|
| 1 | Kar98 is t1: 20 damage (×2 head), 5 rounds | move it to t2 (or 16 damage at t1) | a day-1 rifle that one-shots an unarmoured player at 220 blocks |
| 2 | t3 = t2 + 1 netherite scrap + 2 diamonds | mechanism needs 1 netherite **ingot** (4 scrap + 4 gold) | t3 should feel like netherite gear, not a quarter of it |
| 3 | repair = 1 barrel + 2 iron for every tier | t1: barrel + 2 iron; t2: + 2 quartz; t3: + 1 diamond | a t3 gun costs the same to fix as a pistol |
| 4 | LMG mag 100 rifle rounds = 25 gunpowder | rifle yield 4 → 5 (or LMG 75 rounds) | one M249 magazine = 25 creepers |
| 5 | sniper rounds: 2 per 2 gunpowder + iron ingot | keep | rare, strong shots should stay expensive |
| 6 | durability 800/1200/1600 | keep, or 600/900/1200 so repairs happen at all | wear rarely matters before ammo runs out |
| 7 | grenades: frag 2 iron, 4 gunpowder, 1 copper | keep | 4 gunpowder = a frag ≈ one AR magazine |

## Notes, not bugs
- Gun and part items sit on vanilla bases (carrot on a stick, iron nuggets) so the client's models work; changing the
  base would break every gun already in the world, so the leaks are guarded instead (above).
- Parts are shown in row 0 (max 8 with the attachments and repair buttons at slots 6 and 7): there are 5 now, room for 1 more
  without moving those buttons.

## Hard-test pass (2026-12-21, bench + survival economy)
Tests: `client/test/qol/test_guns_bench_abuse.py` (each bug below failed there first), `GunsmithRulesTest.onlyRealClicksMake`.

Fixed:
1. **Repairing a gun that is like new took the materials.** The Repair button showed for any gun in hand and charged
   the barrel + iron (+ quartz / diamond) for nothing. A gun without wear now shows "like new: nothing to repair" and a
   click takes nothing.
2. **Keys made things.** Q, Ctrl+Q, a hotbar number or F pressed with the mouse over a bench entry (or an attachment)
   counted as "click to make" and spent the materials; so did the third "collect" click the client adds to a
   double-click. Only left/right clicks (with or without Shift) act now.
3. **The recipe book's fill took ammo or a gun part as the iron nugget** of the ammo recipes (they are iron nuggets
   underneath and came first in the hotbar): no result in the grid. When one of our special items could be picked for
   the clicked recipe, `SpecialItems.onBook` does the fill from plain items only. The client still shows such a recipe
   as craftable when the only "nuggets" are rounds (its own count, cosmetic): the click then lays out what is really
   there, or nothing.
4. **A broken bench kept its menu open** for whoever was using it. It closes now (the attachment screens too), like a
   crafting table's.

Checked and sound (each has a test in the file): a full inventory when a part is made or an attachment's refund comes
back (at the feet, picked up later, nothing doubled); removing an attachment twice; the anvil (rename, Mending +
Unbreaking book, two guns), the grindstone and the crafting grid (vanilla's merge-repair) give nothing for guns; a
zombie that picks a gun up drops it whole; a reload with one round; a death in the middle of a shell-by-shell reload
(shells in the gun + shells left = shells before); a bench over a restart and a chunk unload (one bench, one look, no
ghost after breaking it).
