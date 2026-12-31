# Counters: what gets counted, and what counts

One small book of named numbers per player, for everything that later compares players (records, the daily title, the Field Log).
Only what vanilla doesn't count, or counts too generously. Design: ENGAGE-DESIGN § 5.1-5.2.

**To count something**
```java
if (plugin.fair().check(p).ok()) plugin.counters().add(p, "car.m", metres);
plugin.counters().best(p, "trap.best", kmh);              // a maximum instead of a sum
plugin.counters().get(uuid, "car.m", Span.DAY);           // TOTAL, DAY (since the 21:00 recap), WEEK (since Sunday's)
plugin.counters().top("car.m", Span.WEEK);                // everybody who has any, also who isn't here
```
Main thread only. Whole numbers only: keep a remainder yourself. Add your key to the table.

| Key | What | Counted in |
|---|---|---|
| (none wired yet) | | |

- A key has no spaces. Nothing per place, per route or per item in a player's book: such lists belong to the feature. A book takes at
  most 500 keys.
- `core/Days` says which day and week it is: a day ends at `daily.at`, a week with Sunday's. Every weekly thing on every server uses it.

**Fair.** Doesn't count, without a word to the player: AFK, creative and spectator, the test plot, side servers. `core/FairRules.Kills`
has the rules for kills too (spawners, 300 mobs an hour, friends and for 24 h after, the same victim, a victim with under 2 h of play,
same address). Nobody counts kills yet: whoever does brings those facts in `Fair`, and has to keep when a friendship ended across restarts.

**Files.** `plugins/SmpPolish/counters/<uuid>.yml`, written by a background thread every 30 s, when a player leaves and at the stop (temp
file, sync, move). A crash costs at most those 30 s. A file that can't be read is copied aside and never written over: that player's
counters pause until a restart with it fixed, the owner gets a message. Launch day archives the folder (`tools/launch.py` TEST_DATA).

**Off:** `engage.counters.enabled: false`, needs a restart. What is there stays.
