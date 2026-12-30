# Base turrets

LIVE since 2026-12-29 13:50 (main c4d8a1f0), on top of the base alarm. The owner decided to build them now, before the first real raids: so every number is in
config.yml `bases.turret`, and `bases.turret.enabled: false` stops all of them at once. **P** = a proposal of mine that is built like that and can be changed.
Sections 1-8 are the design it was built from; where the two differ, this first part is right.

## 0. As built
| What | How it is |
|---|---|
| Price (owner) | 1 netherite ingot, 4 diamonds, 3 iron blocks, 1 redstone block; eats the rifle rounds that exist, holds 256 |
| Where (owner) | only in one's own base, only by its owner, 4 at most, one side open. Friends may load rounds |
| Never lost | like the alarm: the item keeps its rounds; no room = it stays up; a fallen base sends every turret to its owner's mailbox or it waits for them; it doesn't burn |
| The border (owner; both ways: P) | **never at anybody or anything outside the base's land**, however close, also in a raid, also monsters. In return nobody hurts a turret from out there: a raider who tries reads why and sees the border for ten seconds |
| Shooting back (owner) | a raider who hits it is shot at from up to **48 blocks**, for 10 s after their last hit (`back-range`, `back-seconds`), only on the base's land and only in plain sight. Friends, visitors and shop customers never. One line per raid and raider: "it shoots back now: get behind something". Its normal search stays at 16 |
| Too far (owner) | nobody hurts it from further away than 48 blocks; whoever tries reads why. So it reaches everybody who can hurt it |
| Cars (P, approved) | bullets don't reach anybody in a closed car, so nobody in one can hurt a turret; they read why. An open car is no cover |
| Aim beyond 16 blocks (P, approved) | finer the further away, so that somebody who stands still at 48 blocks is hit as often as at 16. Running sideways makes it miss: see the table below (`back-lead`) |
| Raiders | at once, can kill. Together at most **1 heart a second** on one player without armour (P, simulated; the design said 2) |
| Strangers | off until the owner switches them on. 5 s of beeps and a line with the shortest way out, then shots, never below 3 hearts. Nobody within 12 blocks of an open shop, 60 s to walk there, nobody in a car, nobody holding the mine button to get out |
| Breaking it | raiders only: guns, grenades (twice as much as a player takes) or 6 s with the mine button; 80 health (P). Off until the raid is over, then whole |
| Line of fire | one line per shot; a block, a car, a friend, a pet or anybody else in it: no shot. A round that misses hits nobody |
| Its kills | no killer, no drops, no XP, unless a player fought it too. What a monster had picked up from the ground still drops: it was somebody's |
| Looks | a foot and a head on its own item display that turns; the lamp: green = watching, amber = aiming, red = empty, dark = off, broken = one barrel gone. Empty, off or broken, the barrels hang, so no colour is needed to see it |

**What it does to raids** (`SiegeSim`, the model of BASE-PROTECTION.md § 2, `TurretBalanceTest`; share of raids the raiders win, in %, obsidian walls, armour that lets
0.64 of the damage through). "Shoots back": when the raiders shoot at it from 20 to 48 blocks / from close by.

| sides, wall | nothing | alarm + 4 turrets, before shooting back | alarm + 4 turrets, it shoots back |
|---|---|---|---|
| 1:1, no wall | 19 | 11 | 9 / 10 |
| 1:1, 3 thick | 7 | 4 | 4 / 4 |
| 2:2, no wall | 28 | 23 | 21 / 22 |
| 2:2, 3 thick | 17 | 14 | 13 / 13 |
| 3:3, no wall | 29 | 25 | 25 / 25 |
| 3:3, 3 thick | 17 | 15 | 15 / 14 |
| 4:4, no wall | 28 | 26 | 25 / 26 |
| 4:4, 3 thick | 15 | 14 | 14 / 14 |
| 2:1, no wall | 100 | 99 | 98 / 99 |

Shooting back costs the raiders 2 points at most, so no number was changed for it. How well people fight is guessed: compare the columns, read none as a forecast. (An older
model here said 77 % for plain raids and 22 % for its lowest row; in it the block's progress never fell back, so both were far too high.)
**The number to watch in the first real raids: one against one with an alarm and four turrets**, about 10 % without a wall and 4 % behind 3 obsidian. If such raids are
never won, first lower `health`, then `damage`.

**Running helps** (share of its shots that hit somebody in the open, `TurretRulesTest`):

| distance | stands | walks across, 4.3 blocks/s | sprints across, 5.6 blocks/s |
|---|---|---|---|
| 16 | 97 % | 97 % | 97 % |
| 24 | 97 % | 56 % | 49 % |
| 32 | 97 % | 34 % | 25 % |
| 48 | 96 % | 34 % | 25 % |

Measured on a real server at 47 blocks: standing 92 %, sprinting to and fro 35 % (one run, some 40 shots each, so give or take 15).

Not tried in the simulation: turrets behind corners that raiders never have to pass, and grenades.

### Merging with the racing update
Either release may go live first; the second one merges main and gets the combination tested (tried on 2026-12-29 with race-release bcd94ab3).
1. One conflict, in `SmpHud.install()`: keep all five lines (`webBossBars` from here; `webBossDown`, `webSidebar`, `webSidebarRows`, `webOverlay` from racing).
   With `action-bar` (9aed33aa, on top of racing) in it as well: `Hud.webOverlay = SmpActionBar::place`, and `Gui.webScreenOver = SmpActionBar::overChat` stays too.
2. One thing git doesn't notice: on phones racing moves the boss bars down by `SmpTouch.bossDown(width)`. `SmpLookAt.top()` has to count that: start with
   `y = 12 + SmpTouch.bossDown(width)`, and stop at `height / 3` without it. Check on a phone: look at a turret in a raid, the box lies below the raid's bar.
3. Both change `/help` and STATUS / HISTORY / DECISIONS: they merged without a conflict; `test_configs.py` checks the ten lines of a help page.

## 1. What changed since the idea
Bases protect now. An outsider can't break or open anything, so a turret isn't needed against griefers. Two jobs are left:
1. **Monsters** on the land, all the time.
2. **Raids**: make raiders bring cover, armour or a plan, without deciding the raid alone.

And there is a new danger: outsiders can't break a turret outside a raid. A turret that kills whoever walks in is a death trap nobody can answer, on up to
193 x 193 blocks of land that no sign announces. Most of the rules below come from that.

## 2. The rules (all R)
| What | Rule | Why |
|---|---|---|
| Where | inside your own base, on a full block; put up, loaded and taken down by the owner; friends may load it | like the alarm |
| How many | 4 per base, whatever its size | as approved |
| Whom it can hit | only who stands **on that base's land**, within 16 blocks (48 for a raider who hit it, see § 0), in plain sight (a ray from the barrel, blocks stop it) | 16 blocks reach over the border: nobody is shot on the road outside or in the neighbour's base |
| Monsters | whatever is hostile by itself. Not: endermen, piglins and other neutral ones, anything with a name tag or a leash, bosses, animals, villagers, golems, pets | no angry hordes, no cheap wither kills, no dead pets |
| Friends | never, in no mode. "All" means monsters and strangers | FriendFire's promise holds everywhere |
| Strangers, no raid | it turns to them and beeps for 5 s, they get one line ("a turret is aiming at you: leave this base"), then it shoots, and **stops at 3 hearts** | it drives people out and can't kill. The line gives the base away; its owner chose that with the mode |
| Raiders, raid on | shoots at once, and can kill | that is the deterrent |
| Damage | (built with 1, see above) about 2 hearts a second per turret against no armour, armour counts as with bullets; **all turrets together never do more than that to one player** | four turrets on one door would otherwise kill in two or three seconds, and nobody would raid at all |
| Default mode | monsters only; strangers is a switch in its menu, with a line that says what it does | nobody shoots visitors by accident |

## 3. How it meets everything else
- **Raids.** Only raiders, only during the raid, can damage it: melee, guns and grenades, about 100 health, shown on it. At 0 it is off for the rest of the raid, not gone. Guns
  reach 80 blocks and more, so a turret can be shot from outside its range: that is the answer to it, and it costs the raiders time and ammo.
  - `SiegeTest` plays walls against diggers with equal sides. It needs turrets in it **before** anything is built: with 4 turrets, 2 against 2 must stay winnable for both.
  - The raid fails: turrets come back with the walls, repaired, with the ammo that is left. The base falls: they go home with the block and the alarm.
  - Offline owners gain nothing at raids, because no raid can start then.
- **Digging past it.** A raider holding the button to squeeze past stands still for seconds. Turrets don't shoot while somebody squeezes, or that way in is dead.
- **"Locked in? hold the mine button"** doesn't work within 15 s of a fight. Turret hits must not count as a fight there, or somebody shot at in a locked room could never leave.
- **Signal Jammer.** It stops raids, not turrets. With a jammer running a turret can't be destroyed by anybody, which is one more reason for "stops at 3 hearts".
- **Alarm.** It already reports a stranger once per visit and shows them through walls; a turret that fires adds no message. Turrets need the same plain sight with or without an alarm. Raid messages stay as they are.
- **Shops and visitors.** Same quiet area as the alarm: nobody within 12 blocks of an open shop is a target, and in a base with a shop strangers get the alarm's 60 s
  to find it. In the menu: "customers near a shop are safe".
- **Cars.** Outside a raid somebody in a car is never a target (driving through). In a raid the hull takes the bullets, as with guns; empty cars are never aimed at.
- **Death.** No killer: nobody gets the kill, a streak or a head. The death line says "was shot by a turret" and not whose, so the chat doesn't give a base away.
  The grave goes just outside the border, as for raiders today, otherwise their things lie behind walls they can't open.
- **Drops.** What a turret kills drops **nothing and gives no XP**. Otherwise four turrets over a dark room are a monster farm that pays for its own ammo (creepers drop the gunpowder).
  A player who hit the monster first within a few seconds keeps their drops.
- **Stealth.** Invisible players and sneaking don't help against it; blocks do. Spectators and creative are never targets.
- **Lucky traps, elevators, seats, animals stacks** don't care. Pistons, blasts, fire: like the base block, nothing moves or breaks it.

## 4. Ammo
- It eats the **rifle rounds** that exist (5 for 1 copper, 1 gunpowder, 2 iron nuggets). No new item. Holds 256.
- Loaded from its menu; the rounds leave the inventory through `BaseBook.commit`, like every item in a base. Taking it down gives the rest back, or is refused without room.
- Shots are counted in memory and written every few seconds. After a kill -9 the last few rounds are back in it: a handful in the owner's favour, never fewer than they had, and no
  player can cause it. Writing the file for every shot would cost a disk write several times a second.
- Empty: a red lamp, a line for the owner when they are on their land, and in the base menu ("turrets · 1 empty"). No Discord message.

## 5. How it would be built
- **The block:** the base block's way (bedrock wearing a model, kept in bases.yml, one more kind of `Spot`), plus a second item display for the head that turns. Damage to it is a
  number of ours, so no block can be lost or doubled.
- **The shot:** the browser's gun tracer (`smp:guns` message 3) takes any entity as the shooter and starts at its eyes in the direction it looks. The turret's head can be that entity, so
  tracers, the near-miss hiss and the sound should work **without a client change**. Not tried yet: whether an item display's eyes sit where the barrel is.
- **The damage** can't use `Guns.apply`: that needs a player as the shooter and credits them. It gets its own path with a source that names nobody, but the same armour maths (`GunMath`).
  Without a named attacker `BaseGuard`, `FriendFire` and the combat rules see "nobody did it", so who may be hit is decided before the shot, in one pure class with its own tests.
- **Client build:** only for the pictures (block, head), as with the alarm.

## 6. Cost on the server (a weak 4-core CPU; a tick must stay far under 50 ms)
- A turret sleeps unless a player is within 48 blocks: monsters and visitors only exist around players anyway.
- Awake: one look for targets every half second in a 16-block box, nearest first, and **at most one ray per look**; one more ray per shot, two shots a second. Turrets take turns
  over the ticks, so 80 of them never look in the same one.
- A ceiling for the whole server (for example 20 rays a tick). Over it turrets simply shoot slower.
- The head is only turned when its target moved, so an idle turret sends nothing.
- To measure before release, on the slow test PC and not on a desktop: 20 bases with 4 turrets, a night with 70 monsters per player, a raid with 8 people. Bar: under 0.5 ms a tick
  on average, no tick over 5 ms because of turrets. Missed: fewer looks per second, before anything else.

### Measured (2026-12-29, the slow test PC, `client/test/turret_bench.py`)
"Own" is what the turrets' code takes in a tick, their shots and the damage of these included; "tick" is the whole server's tick. Two minutes a run.

| What | Runs | Own, average | Own, longest | Tick, average |
|---|---|---|---|---|
| Three raids at once, no turrets | 3 | – | – | 3.22-3.23 ms |
| 12 turrets, everybody far away | 2 | 0.01 ms | 0.03-0.09 ms | 2.84 ms |
| 12 turrets, players near, nothing to shoot at | 3 | 0.09 ms | 0.25-0.31 ms | 3.73-3.86 ms |
| 12 turrets, three raids at once, a raider 8 blocks away | 3 | 0.69-0.70 ms | 4.4-6.5 ms | 4.01-4.07 ms |
| The same, the raiders 30 blocks away and hitting the turrets (they shoot back) | 3 | 0.68-0.70 ms | 4.2-5.4 ms | 4.32-4.39 ms |
| **The big case:** 20 bases with 80 turrets, night, 12 players, limit 70, a raid by 8 | 3 | 0.40-0.42 ms | 1.7-2.7 ms | 14.7-15.8 ms (p99 31.7-34.6) |
| The big case without turrets | 3 | – | – | 14.9-15.4 ms (p99 32.3-33.4) |

- The big case is within the bar. It was measured with the limit of 70 monsters per player that is live from release 4 on, not the 50 planned above; 234 to 274 monsters were there.
  A tick in it swings by more than the turrets cost, so read their part from "own", not from the difference of the ticks.
  The longest whole ticks were 40, 69 and 78 ms with turrets and 40 to 49 without, and nothing in those runs says what the 69 and the 78 were: only the maximum was kept.
  Three more pairs with release5's jar, 2,401 ticks each, taking turns, now with the six longest ticks and the garbage collector's part of each: 40.0, 36.7 and 49.6 ms with
  turrets, 39.6, 44.8 and 43.0 without; average 14.6-14.9 against 15.2-16.1, own 0.40-0.42 (longest 1.7-2.3). The longest tick of each run had no garbage collection in it.
  So: two of six runs with turrets had a tick over 60 ms and none of six without. That can be chance, and it didn't come back; it isn't proof that turrets had no part in those
  two. Their own code took 2.7 ms at most in any tick of these six.
- **Known deviation: three raids at once** take 0.7 ms a tick instead of 0.5, and single ticks reach 6.5 ms instead of 5. Accepted: it is rare and far from the 50 ms a tick has. Fewer looks
  wouldn't help: about half of it is the shots, and most of that the game's own damage. A tenth is a log line that only test servers write.
- Every row in the table had the machine to itself and started with at least 95 % idle. One more run of the big case doesn't count,
  because a check over the network ran into it: 0.44 ms on average, longest 7.7 ms. None of the three good runs came near that peak.

## 7. Phones and slow devices
- A 16-block tracer is about a dozen small particles. Four turrets at two shots a second make about 100 a second: fine for one base, so tracers go only to players within 48 blocks.
- The warning must work without sound and without colour: a line and a red ring at the edge of the screen (the arc for "hit from there" exists).
- The menu is the alarm's layout: load, whom to shoot, take down; two columns, no scrolling, checked by mouse, touch and controller.

## 8. What could go wrong
- **Raids stop happening.** Raiding is already costly (charge, 8 minutes, a day's wait after failing). If the first weeks show nobody raids, turrets make that worse. So: after the alarm, and switched off
  in config until the numbers from real raids are in.
- **Bait.** Somebody builds a shop to lure people and shoots them on the way out: the quiet area, the 5 s and the 3 hearts are against that.
- **Pushing people in.** A visitor at 3 hearts can still be finished by a player or a monster. Accepted: that player is there and can be fought.

## 9. Questions for the owner
1. **May a turret kill a visitor when no raid is on?** Recommendation: no, it warns for 5 s and stops at 3 hearts. In a raid it may kill.
2. **"All": friends too?** Recommendation: no, never. It means monsters and strangers.
3. **What does a new turret shoot at?** Recommendation: monsters only, until its owner switches strangers on.
4. **Do monsters it kills drop anything?** Recommendation: nothing and no XP, otherwise it is an automatic farm.
5. **How strong against raiders?** Recommendation: together at most 2 hearts a second on one player without armour, however many turrets see them.
6. **What happens to one that was destroyed in a raid?** Recommendation: off until the raid ends, then back and repaired. The harder version: repairing costs iron, or it is gone for good.
7. **Price and ammo?** Recommendation: about 8 iron ingots, 1 iron block, 1 diamond and 2 redstone each, and the rifle rounds that exist.
8. **Should it shoot strangers while its owner's side is offline?** Recommendation: yes, with the rules of question 1. The alternative (monsters only then) is even gentler, but the base looks
   undefended exactly when nobody is there.
9. **Now or after the first real raids?** Recommendation: build it after people have raided for a week or two, so its strength is set from what happened and not from a guess.
