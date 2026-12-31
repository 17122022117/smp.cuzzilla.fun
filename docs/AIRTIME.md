# Airtime: speaking to more than one player

Twenty features that each shout make noise. So whatever goes to more than one player goes through `plugin.airtime()`. Design: ENGAGE-DESIGN § 3.

| Call | For | What happens |
|---|---|---|
| `safety(players, line)` | raid alarm, restart | at once, always |
| `live(title, subtitle, sound, line)` | an event starts, a boss lands | a chat line for everybody; title + sound only for who isn't busy and had no title in the last minute |
| `news(kind, line, merged)` | a record, a first, a jackpot | one silent chat line, at least 8 s after the last, at most 6 in 10 minutes. Waiting news of one kind become one line if you give `merged` ("3 records changed hands") |

- Busy = in a fight (10 s after the last blow), dead or AFK. News waits up to 2 minutes for them, then comes anyway. A feature with its
  own such moment adds it: `airtime().quietWhile(p -> duel(p))`.
- Something for one player only (their own best, a hint) doesn't belong here: `Messenger`, `Hints`.
- The line comes without the `[SMP]` in front. Our voice: ENGAGE-DESIGN § 4.
- News that waited 2 minutes without a turn is dropped from chat and kept for `takeLeft()`.

**Not there yet:** Milestones, LuckyBlocks and SignalDrops still speak by themselves (moved over once the running releases are in). Nobody
reads `takeLeft()` yet (the recap will). A restart forgets waiting lines. The player's own switch "Server news: ALL / BIG / OFF" needs the
Season page. Numbers: config `airtime:`.
