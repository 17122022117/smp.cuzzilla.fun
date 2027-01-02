# Plotworld plan (approved by the owner on 2026-12-27, all four recommendations)

A separate creative server where everyone has their own plot and WorldEdit. Decided by the owner: separate server, block
limit per edit, light (the homelab has 4 weak cores) so it starts on demand; a player can save the build on their **own**
plot into their Schematics list and as a file, never someone else's, never from the smp. Only blocks are saved, not chest
contents or sign text.

**Built** and open to players since 2026-12-31 (`PLOTS_LIVE=1`): everything here. How to run it: `plots/README.md`.

## Decided
| # | Question | Decision |
|---|---|---|
| 1 | Plots: our own small system, or a plot plugin? | **Our own**, in smp-polish (§ 1). |
| 2 | Plot size and how many each? | **128 x 128, two each.** One full-size save covers 128 x 128 x 128. Fixed in the code (`core/plot/PlotGrid`): the size can't change once people have built. |
| 3 | What may a friend you add to your plot do? | **Build, including WorldEdit.** Not save it and not `//copy` from it, otherwise they could paste your build on their plot and save it there. |
| 4 | Biggest single WorldEdit edit? | **100,000 blocks** (about 46 x 46 x 46), and at most 500,000 a minute. |

## 1. What runs it
Checked 2026-12-27 on a throwaway local Paper 26.3 build 277 (the build we run), 4 cores, 1 to 1.5 GB heap.

| Plugin | Version, licence | On Paper 26.3 |
|---|---|---|
| WorldEdit | 7.4.6 (2026-10-15), GPL-3.0 | Lists 26.3; loads and edits. Works on the main thread, so everyone freezes while it runs. |
| **FastAsyncWorldEdit (FAWE)** | 2.16.3 (2026-11-21), GPL-3.0 | Lists 26.3; loads and edits. Works in the background. |
| PlotSquared | 7.6.1 (2026-11-21), GPL-3.0 | 26.3 is not on its list; open bug #4960 reports missing chat and kicked players there. Our own build of it loads and answers, but one admin command crashed. Not tried with a player. |
| PlotMe (maintained fork) | 2.0.1 (2026-12-09), GPL-3.0 | Lists 26.3; loads. One maintainer, 3 stars on GitHub. Not tried with a player. |

Same edits, same PC, longest tick around the edit (`/tick query`, P99 of 100 ticks; 50 ms is the limit for a smooth game):

| Edit | WorldEdit | FAWE |
|---|---|---|
| 98,304 blocks | 651 ms | 12 ms (37 ms with half stairs, right after a start) |
| 1,000,000 blocks, half stairs | 5,103 ms | 22 ms (1 GB heap) |
| 2,097,152 blocks | 3,057 ms | 7 ms |

The homelab is about 4 to 5 times slower per core (CARS-PLAN, VIEW-DISTANCE-PLAN), so WorldEdit's 5 seconds would be over
20 there. **FAWE it is**, pinned by version and hash like our other Modrinth plugins.

**Why our own plots:** with equal squares on a grid, "whose block is this?" is arithmetic. We need claim, visit, add,
protection and one FAWE mask, and most of the protection exists (`TestGuard`). A plot plugin adds its own chat style, menus
and dozens of commands to hide, and PlotSquared isn't ready for 26.3. The price: we maintain it and must test the protection
hard (§ 6). If you'd rather not, PlotMe is the fallback; the save feature would need a small adapter for it.

## 2. What players get
- **Way in:** "plots" in Server Links on every server → `/plots/`, like racing. Open since 2026-12-31 (`PLOTS_LIVE`).
- **First visit:** you get a plot straight away and stand on it. No claiming to learn.
- **Commands**, only on this server: `/plot home [2]`, `/plot claim` (the second one), `/plot visit <name>`,
  `/plot add|remove <name>`, `/plot clear` (asks twice), and `/build` (§ 5). Everyone can walk and fly everywhere, and builds only where allowed.
- **Friends:** the friends system (branch `friends`) lives on the smp only. Version 1 uses `/plot add`; suggesting smp friends first can come later.
- **Inventories** are separate by themselves: another server, another data folder. Nothing can be carried to or from the smp.
- **World:** flat, always day, no weather, no mobs. Plots are 8 x 8 chunks with a 16-block road, so borders fall on chunk borders.
- Plots are kept all season, also when unused.
- Discovery: one hint on the smp, one on first arrival, `/help plots`.

**WorldEdit commands players get:** wand, `//pos1 //pos2 //hpos1 //hpos2 //size //desel //expand //contract //shift`, `//set
//replace //walls //faces //overlay //hollow //move //stack //smooth`, `//copy //cut //paste //rotate //flip`, `//undo //redo`,
`//cyl //hcyl //sphere //hsphere //pyramid //hpyramid`, sphere and cylinder brushes up to radius 6, `//mask`.
**Not given:** `//schem` and `//download` (files, uploads to outside sites), `//generate //deform //calc` (formulas), `//regen`,
`//image`, scripts, biome, `/butcher /remove`, everything named admin or bypass.

**How it is held to that** (better than first planned): players get no FAWE permission, command, tool or session at all. The
commands above are ours: our parser knows that list and plain block names, nothing else (`core/plot/EditCommands`), and the
marked box, clipboard, undo and brushes are ours too. FAWE is a library behind them (`FaweEngine`, the only class that names
it): each edit gets a fresh session that can write in exactly one plot, and reads only a box that was checked to lie inside
it. An edit happens completely or not at all. FAWE's own commands don't exist for players. No other server has the plugin.

## 3. Limits
| What | Limit |
|---|---|
| WorldEdit | 100,000 blocks an edit, one edit at a time, 500,000 a minute (undo counts too), always inside one plot |
| Undo | the last 15 edits, on disk, 20 MB per player, deleted on logout |
| Chests, signs, banners | 2,000 in one edit, 4,000 on a plot |
| Entities | `TestGuard`'s caps per chunk (item frames 32, armor stands 8, ...), no mobs, no TNT |
| Redstone | `TestGuard`'s budget per chunk; too much pauses that chunk for 30 s, then longer |
| Banned items | the test plot's list (spawners, command blocks, crystals, ...) |
| Border | water, lava, pistons, trees, falling blocks and fire never cross a plot's edge |
| Players | 10, view distance 8, simulation distance 4 |

## 4. Running it
- **Start on demand.** The `plots` container is always up but only holds a tiny waiting script. Opening `/plots/` makes the
  gateway ring a bell in that container (plots/bell.py; until 2027-01-01 it touched a file in a shared folder); the script looks at a file's time, never at what is in it,
  and starts Minecraft. The gateway gets no control over Docker. Only logged-in members can start it, and opening the page
  again while it starts does nothing. Three failed starts in a row: it rests ten minutes and the owner gets a message.
- **What the player sees:** "waking up the plots" with the seconds counting, then they join by themselves. After 3 minutes:
  "this is taking too long", and the watchdog tells you. Starting took 9 to 12 s here, so expect **about a minute** on the homelab (not measured there).
- **Stop when empty:** 10 minutes without players, then it saves and stops.
- **Cost, measured here:** 1 GB heap is enough for the edits above, 1.4 to 1.5 GB of RAM in total, 1 to 3 % of one core with nobody on. Stopped: nearly nothing.
- **Backups:** after every stop, while nothing is running, the world and the plot list are packed into their own backup folder
  (the last 14 kept). If it runs longer than 6 hours, one is made while it runs. Somebody who wants in while it packs doesn't
  wait for it. The weekly restore drill reads the newest one (`tools/plots_backup.py`).
- **Watchdog:** the container must be up; RCON is only checked while Minecraft runs; an alert if a start takes over 3 minutes.
- **Same as the other side servers:** own RCON password and secret (`PLOTS_EVENT_SECRET`), forced host, Server Links, chat tag `[plots]`,
  tab list, ban kicks. The launch wipe doesn't touch it.

## 5. Saving a build (built, branch `plotworld`)
- `/build corner1`, `/build corner2`, `/build save <name>`. The box marked with the wand or `//pos1`, `//pos2` is the same box.
- **Save build** (branch `save-build`, 2027-01-02): a small window that says the box's size and asks for a name (empty = "my build"), then the
  same save. Three ways in: `[Save build]` on the line that says the box's size (mouse, touch), sneak + use with the wand (every device;
  a controller can't press anything in the chat), `/build save` without a name. A box that can't be saved says why there instead of the button.
- The whole box must be inside one plot you own. This is checked when you ask, on every tick while it is read, and once more
  before the file leaves. If the plot changes hands or you leave the game before that, nothing is saved.
- The file goes to the gateway over the internal route, through the same parser, size limits, 50-file quota and hourly limits as an upload.
  The gateway accepts it only from the plot server, and only for a player who is connected to it at that moment.
- Saving the same name twice keeps both files, as uploads do.
- A server where nothing says who owns which plot doesn't have the command at all: every server but this one.
- **Measured:** the biggest box (128 x 128 x 128, 2,097,152 blocks, 81 chunks) takes 5 to 7 s in the background. At most one chunk
  copy a tick: the worst tick had 0.5 ms of it, 0.15 ms of that processor time (it was up to 17 ms when a tick could carry several
  copies and the PC was busy).

## 6. Abuse, and what is tested
Everything here is a test: `client/test/test_plots_live.py` (the real server, two protocol clients), `test_plots_run.py`
(starts and stops), `gateway/tests/test_plots.py`, `core/plot` (Java).
- Copying someone's build: nothing outside your plots is ever read (FAWE itself only guarantees that with some settings, so we
  check the box before it starts), also through brushes, `//stack`, `//move`, undo after being removed from a plot, and a selection made before that.
  Rebuilding something by hand can't be prevented.
- Grief: every way to change a block across a border (list in § 3), projectiles, vehicles, `/plot clear` by a non-owner.
- Lag: ten players at the edit limit at once, full entity caps, redstone clocks; measured on the homelab before opening.
- Many starts and stops, a crash while starting, someone joining in the second it stops.
- Commands: what a player sees and can run on this server and on every other one (`test_hidden_commands`).

## Sources
WorldEdit and FAWE versions, dates, licences and supported versions: Modrinth (`worldedit`, `fastasyncworldedit`, `plotme`).
PlotSquared: GitHub releases, issue #4960, built from tag 7.6.1. FAWE reads: `FaweRegionExtent.java`, tag 2.16.3.
