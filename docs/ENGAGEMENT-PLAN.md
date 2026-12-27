# Engagement features (owner picks, 2026-12-22): built in waves

Research: a Fable research agent's ranked list of 23 ideas (what keeps popular SMPs and servers sticky, fitted to ours).
The owner picked 15. None is built yet. Each one gets the usual discovery path (one-time hint + /help) and is never
in anyone's face.

## Owner, 2026-12-27: "do all of them"
All 15, and the smaller ideas from the other plans, starting before the season instead of after launch. Building starts when the
releases already under way are out; each wave is its own release with the owner's yes. The rules below stay, except "When".

| Wave | Features |
|---|---|
| A | gun kill counters + names (4), advancements tab (1), trophy heads + shiny mobs (5), stealable records + daily title (2) |
| B | Field Log (6), fishing sizes + records (12), the courier (11), Hall of Firsts, message in a bottle |
| C | Discord and pages: weekly paper + "Wrapped" (3), "the boys are on" ping (9), screenshot of the week (10), join-a-friend link, world timelapse |
| D | Saturday event night (7), radio hunts (8), bounties (14), world bosses (13) |
| E | Deathmatch killcam, clips; KitPvP: duels, kit of the day, King of the Hill, supply drops, kit unlocks, kill effects, spectating, weekly board |
| F | Car culture (15), and racing: night series, chase races, speed traps, track of the week. **Drift mode is not part of this wave:** the owner asked for it earlier (12-26) as its own feature on the race server (below); F only reuses its scoring |
| later | gun cosmetics from lucky blocks (part of 4) |

**Drift mode (owner 12-26, own feature, before wave F):** players call the handbrake in racing "unusable". A mode that collects drift
points, with a more forgiving handbrake and drift-oriented physics. The smp's cars and their handbrake stay exactly as they
are. Handling first, driven by the owner, then points and boards.

**Cohesion (owner, 12-27):** develop them "passionately and with consideration with other features": they must not step on each
other and must work as one whole. The design (docs/ENGAGE-DESIGN.md) therefore starts with how they feed each other, a table of
conflicts with every existing feature, one shared budget for messages, sounds and pings, and one place in the menus.

**One card gallery (owner, 12-27):** more modes and maps mean more buttons, so the race menu gets the look asked for on the Server
Links page: a scrolling gallery of cards with a screenshot each. One shared component for both; drift gets its own maps.

Things that build on each other: kill counters, records and the Field Log share one per-player counter store (built in wave A);
the paper, the title and the event night read from it. The derby in D needs B's fish sizes. Speed traps and drift scores are
one system for the smp and the race server.

## Owner rules for all of them (2026-12-22)
- **When** (12-22, replaced on 12-27, see above): launch first, then build these in waves; each goes live when it's ready. Cars continue alongside.
- **Rewards: mostly cosmetic.** Titles, flair, trophies, glows. Small item prizes only for one-off finds (courier,
  radio-hunt cache, event prizes). Survival stays fair.
- **Streaks count days, never punish a missed day** (from the research: losing a streak makes players quit).
- Vanilla feel at the core, light on the homelab CPU, no new player commands where a block or menu can do it.

## The 15
| # | Feature | Size | Notes |
|---|---|---|---|
| 1 | Our own advancements tab (first gun, car, radio call, jackpot; hidden ones) | S | in game only, no Discord posts; check webcraft shows custom tabs |
| 2 | Stealable server records + a rotating daily title (longest gun kill, glide, biggest fish, car top speed) | S | extends the 21:00 title and /stats |
| 3 | Weekly paper in Discord + a personal season "Wrapped" page | S | bot + stats page; no game change |
| 4 | Kill counters and names on guns (StatTrak style); gun cosmetics from lucky blocks later | S, then M-L | TaCZ is no-derivatives: cosmetics must be tints/glows/charms or our own art |
| 5 | Trophy heads + shiny mobs (rare mob heads, a player's head on a PvP kill, ~1 in a few hundred mobs glowing) | S | graves use the owner's head as the grave block: trophies need a marker |
| 6 | Field Log: personal collections with progress bars (mobs, biomes, foods, fish, discs, guns, lucky outcomes, cars) | M | the month-long goal; cosmetic rewards |
| 7 | Weekly event night, **Saturday evening** (drop storm, blood moon, fishing derby, deathmatch cup, later race night) | M | day/time configurable |
| 8 | Radio hunts: a mystery station on a channel, static clears as you get closer, finder takes the cache | M | uses the hand radios |
| 9 | "The boys are on" ping: opt-in Discord ping when 2-3+ friends are playing, at most once an evening | S | bot |
| 10 | Screenshot of the week: the most-reacted gallery picture hangs at spawn and leads the paper | S | gallery + /image frames |
| 11 | The courier: a glowing runner appears near a player and flees; catch it within 30 s for a small prize | S | |
| 12 | Fishing sizes, rare catches, record fish and a derby | M | AFK farms excluded |
| 13 | World bosses: land like a Signal Drop and need several players | L | needs its own gun rule (bosses shrug bullets off today); CPU cost |
| 14 | Bounties on the smp: **anyone can be targeted, with limits** (cooldown + a max per player per day) | M | |
| 15 | Car culture, after cars ship: speed traps, km counters, drift scores, timed delivery runs | L | ties into the racing mode |

Not picked: secret tasks, wagers, clip-that video, free season track, skill levels, season museum, server goal.
Advised against (research): lifesteal hearts, money economy/auction house/jobs, land claims, resetting login streaks,
AFK rewards, perks that change combat or mining speed, anything bought with real money.
