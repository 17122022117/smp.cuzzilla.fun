# Bases protect: design (for FRIENDS-BASES-PLAN.md § 9 / 9b)

Owner's rules are in the plan. **P** marks what is a proposal here; every number is in config under `bases.*`.
"Ours" = the owner and their friends. "Outsider" = anyone else. A raider is an outsider who did something in that base during its raid.

## 1. Who may do what, and which event covers it
| What | Ours | Outsider | Raider, raid on | After the fall | Covered by |
|---|---|---|---|---|---|
| Break a block | yes | no | digs (§ 2) | vanilla | BlockBreakEvent |
| Place, ladders, two-block things | yes | no | plain blocks, ladders, torches; gone again after a failed raid | vanilla | BlockPlaceEvent, BlockMultiPlaceEvent |
| Open containers, furnaces, lecterns, take books | yes | only ones they placed themselves (**P**, § 4) | same as outsider | vanilla | PlayerInteractEvent, PlayerTakeLecternBookEvent |
| Doors opened by hand | yes | yes (**P**: visitors reach shops) | yes | vanilla | PlayerInteractEvent |
| Plates, tripwires | yes | they work (**P**: the owner's traps) | they work | vanilla | - |
| Buttons, levers, gates, trapdoors, other redstone | yes | no (**P**: no freed animals, no broken machines) | no | vanilla | PlayerInteractEvent, EntityInteractEvent (arrows) |
| Crafting table, ender chest | yes | yes (**P**: only their own things in it) | yes | vanilla | PlayerInteractEvent |
| Beds, signs, jukebox, campfire, cake, composter | yes | no | no | vanilla | PlayerInteractEvent, SignChangeEvent |
| Buckets, both ways, also fish | yes | no | no | vanilla | PlayerBucketEmpty/Fill/EntityEvent, CauldronLevelChangeEvent |
| Crops, bone meal, trampling, turtle eggs | yes | no | no | vanilla | PlayerInteract (physical), PlayerHarvestBlock, BlockFertilize |
| Frames, paintings, armour stands, end crystals | yes | no | no | vanilla | HangingPlace, HangingBreak(ByEntity), PlayerInteract(At)Entity, ArmorStandManipulate, EntityPlace, EntityDamage |
| Animals, villagers, golems: hurt, milk, shear, leash, feed, trade; push, poison, lure with food, take along in a boat; get a stack apart | yes | own pets only | own pets only | vanilla | EntityDamage (causing entity), PlayerInteractEntity, PlayerLeash, PlayerShear, PotionSplash, AreaEffectCloudApply, EntityPushedByEntityAttack, EntityTarget (TEMPT), VehicleEnter, EntityZap; grenades, cars and stacks ask `BaseGuard.refuses` |
| Monsters, players | vanilla | vanilla | vanilla | vanilla | - |
| Boats, minecarts, horses: ride, hit, take | yes | own ones | own ones | vanilla | VehicleEnter/Damage/Destroy, EntityMount |
| Pick up items | yes | own drops only (**P**) | own drops only | vanilla | EntityPickupItemEvent |
| A car nobody of theirs sits in: hurt, get in, refuel, paint, turn over (**P**) | yes | own car only | own car only | vanilla | `BaseGuard.car`, asked by SurvivalCars and CarNet |
| A car's trunk | yes | own car only | own car only | vanilla | `BaseGuard.trunk` |
| Shops, mailboxes, elevators, seats, graves, warps | their own rules, as today | same | same (warps: § 2) | same | the features themselves; `Bases.allowed` for putting one up |
| Set a warp | yes | no (**P**) | no | yes | Warps.set |

Things nobody holds in their hands:
| What | Rule | Event |
|---|---|---|
| TNT, crystals, creepers, wither, ghasts, wind charges, mace bursts | change nothing in a base, unless ours lit it or the TNT was lit inside that base | EntityExplode, BlockExplode (block list), EntityDamage, HangingBreak, TNTPrime (outsider's arrow) |
| Beds / anchors blowing up outside | same | BlockExplode |
| Lucky block traps from outside | same (they already ask with a BlockExplodeEvent). An outsider's result waits while they are in there: at their feet it would dig in the base | BlockExplode, `LuckyBlocks.pay` |
| Blasts and knocks against an empty car | nothing, unless ours set it off or it was lit in there. A car can still be shoved: that is physics | `BaseGuard.carBlast` |
| Fire | never spreads in over the border, no lightning or outsider's arrow lights anything inside; the owner's own fire burns as usual | BlockIgnite, BlockBurn |
| Water, lava | don't flow in over the border | BlockFromTo |
| Pistons, slime, honey | nothing is pushed or pulled over a border into or out of a base from outside | BlockPistonExtend/Retract |
| Dispensers | one outside can't act on a block inside; what it shot hurts nothing inside | BlockDispense, EntityDamage, BlockIgnite |
| Hoppers | a hopper takes from straight above it, so from the same land: nothing to do. No cost on hopper moves | - |
| Hopper and chest minecarts of outsiders | the hopper is off while the cart is in a base that isn't its owner's | VehicleMove (carts with a hopper only) |
| Falling blocks from outside | don't land in a base | EntityChangeBlock (where it started) |
| Endermen, wither, ravagers, zombies at doors | change nothing in a base | EntityChangeBlock, EntityBreakDoor |
| Trees, bone meal, sponges, nether portals | stop at the border; no portal is made inside for an outsider | StructureGrow, BlockFertilize, SpongeAbsorb, PortalCreate |
| Two bases next to each other | each is "outside" for the other, also between friends' machines | the same checks |

**Cars in a fight:** as soon as one of theirs sits in it, a car is hurt like anywhere: nobody sits out a raid in one. Guests may ride along then.
**Guns and grenades** never break blocks; players in a base are hit as everywhere.

**Portals:** one that is there works for everybody, in a base or not. When the other end of a trip would be made inside somebody's base, it is made beside the
base instead. An outsider can't light a new one inside.

**Signal Drops** never land in a base: only its owner could dig to one.

A shot or a throw may fly in, and a pearl may land: walking in was never forbidden.
**Known limits:** rivers don't refill over a border; plants that creep (vines, sculk) do cross it.

**A refusal** says one short line, at most every 2 s, and only when someone tries something. The very first one explains itself (§ 5). While a one-time
tip is on the action bar the line goes to chat, so nobody is refused without a word.

## 2. Raids
- **Start:** an outsider right-clicks any block of the base with a **breach charge** (4 TNT, 4 iron, 1 ender pearl: **P**). Needs: the owner or a friend
  on, and there within the last 5 minutes (see AFK below); no jammer; no raid on it; 30 min since its last raid (**P**); 24 h since this player's last failed raid on it. Refused = charge kept.
- **Raiders:** everybody not ours who digs, builds or hits in there. One who still has their 24 h can't.
- **Digging:** twice as long as normal, but never over 4 s a block (**P**): obsidian is worth building with, yet a base made of nothing but obsidian can
  still be dug through. No drops. The tool wears, one use a block.
- **Walls give way (owner, 2026-12-28): thickness alone buys little time.** The first 90 s of digging in a raid go as above (all raiders together, any block;
  squeezing past counts too). After that no block takes longer than 1 s, and squeezing past costs 1 s a block. **What a defender puts back or builds during
  the raid always takes its full time** and doesn't count towards the 90 s. Both sides are told in the same moment. Obsidian, one raider, nobody
  defending, two high: 5 thick 40 s, 10 thick 80 s, 24 thick 2 min (was 3.2), 48 thick 2.7 min (was 6.4), 96 thick 4.4 min (was 13).
  - The defenders' wait is unchanged: it is 2.5 times the full time, and what they put up always takes the full time.
  - Raiders may dig around what was put back (about three blocks of 1 s instead of 4 s). Left like that on purpose: if the neighbours held too, one block
    would slow down several and refilling would be faster than fair.
  - Four raiders digging anywhere at once get there in 23 s instead of 90: also on purpose, "all raiders together". A new raid starts at 0.
- **What can't be dug** (containers, signs, beds, shops, mailboxes, elevators...) would be a wall nobody can beat. So: hold the button on it for 3 s per
  block of thickness and you **squeeze past** to the first free spot behind it (**P**). Nothing is opened or moved.
  Never through or into a base next door that they aren't raiding (2026-12-30). TVs are the exception among special blocks: they are dug, and go back to
  their builder (DECISIONS.md § TVs).
- **Raiders build** with plain blocks, ladders, torches (else a moat or a floating base block can't be beaten). Used up; gone after a failed raid.
- **Finding it:** the raiders' bar shows how far the base block is and in which direction (**P**: the land is up to 193 wide and 384 high).
- **Dug blocks and physics:** taken out without block updates; while the raid runs, nothing in that base falls, pops off, decays, flows or is pushed
  into a hole. So nothing beside the hole changes, and nothing drops.
- **Filling a hole:** a defender who places any block into a hole gets the **original block back there; the block in hand isn't used** (with a short wait, below).
  That can't dupe or lose anything. Elsewhere they build as usual, and it stays.
- **Holding out:** a flat "one block every 2 s" loses to obsidian (4 s to dig) with one defender against one raider. So the wait after a block is 2.5 times what
  digging **that** block takes a raider (dirt 0.5 s, stone 1.4 s, obsidian and things that can't be dug 10 s and 7.5 s). Then with equal numbers a raider who keeps
  digging gets through whatever the wall is made of, and one who is kept off the wall for two thirds of the time doesn't (`SiegeTest`).
- **Who wins** (`SiegeSim`, one model for walls, alarm and turrets; run its `main` for the full tables). Share of raids the raiders win, in %, obsidian walls: the
  mean, and in brackets where 80 of 100 sets of guesses lie. The ranges are wide because the guesses decide a lot: compare columns, read none as a forecast.

  | sides, wall | plain | alarm | 4 turrets | alarm + 4 turrets |
  |---|---|---|---|---|
  | 1:1, 3 thick | 7 (0-20) | 5 (0-16) | 6 (0-20) | 4 (0-12) |
  | 1:1, 10 thick | 4 (0-12) | 3 (0-8) | 4 (0-12) | 3 (0-8) |
  | 1:1, 48 thick | 3 (0-12) | 2 (0-8) | 3 (0-12) | 2 (0-8) |
  | 2:2, 3 thick | 17 (0-44) | 14 (0-40) | 15 (0-40) | 14 (0-36) |
  | 2:2, 10 thick | 13 (0-40) | 11 (0-32) | 12 (0-32) | 11 (0-32) |
  | 2:2, 48 thick | 11 (0-36) | 10 (0-28) | 10 (0-32) | 10 (0-28) |
  | 3:3, 3 thick | 16 (0-48) | 14 (0-44) | 15 (0-40) | 14 (0-40) |
  | 3:3, 10 thick | 14 (0-40) | 13 (0-40) | 13 (0-40) | 12 (0-36) |
  | 3:3, 48 thick | 12 (0-36) | 11 (0-32) | 11 (0-32) | 10 (0-32) |
  | 4:4, 3 thick | 14 (0-40) | 13 (0-44) | 14 (0-40) | 13 (0-40) |
  | 4:4, 10 thick | 12 (0-36) | 11 (0-36) | 12 (0-36) | 12 (0-36) |
  | 4:4, 48 thick | 9 (0-28) | 9 (0-28) | 9 (0-32) | 9 (0-28) |
  | 2:1, 10 thick | 100 (100-100) | 100 (100-100) | 100 (100-100) | 99 (96-100) |
  | 1:2, 10 thick | 0 (0-0) | 0 (0-0) | 0 (0-0) | 0 (0-0) |

  **Taken from the game:** all clocks (digging, waiting, 8 min at the block, its progress kept 30 s and then falling at half speed, idle and total time), 80 health a
  turret, all turrets together 2 health a second on one player before armour (0.64 of it gets through), 10 s to break the alarm.
  **Guessed, each drawn anew from its range:** a fight between two who do nothing else lasts 16 to 39 s; back 80 to 120 s after dying; how often the dead wait for
  each other (never to always); defenders arrive up to 4 min after the start; raiders dig 0 to 50 % of the time while a defender is alive; defenders use 40 to 100 % of the refilling they may do;
  raiders dig around 0 to 100 % of what was put back; up to 170 s to find the alarm; with it defenders hit 0 to 50 % more often; 2 to 4 of 4 turrets see the way in;
  0 to 100 % of the shots at them come from out of their reach. Both sides fight equally well. Two can dig at one wall. Raiders kill turrets first, then the alarm, then dig.
  **What it says:** numbers decide (two raiders against one defender nearly always win, one against two never). Whether raiders fight first or dig under fire
  matters most, then whether the dead come back together. Alarm and turrets cost the raiders a few points, not the raid. The 77 % that BASE-TURRETS.md had for
  plain raids came from a model where the block's progress never fell back.
  **If even raids should be a bit more open** (an option, not decided): the block's progress kept 60 s instead of 30 and falling at 0.25 instead of 0.5 (`raid.keep-seconds`,
  `raid.fall`) gives raiders 1 to 8 points more with even sides, and nothing at 2:1 or 1:2. The speed of the fall does more than the time it is kept. The softest
  setting tried (120 s, 0.25) still leaves even sides at 8 to 28 %.
- **AFK** protects exactly like being offline (no raid can start), never better, and only after 5 minutes of it: switching to AFK at the sight of a raider
  doesn't close the base, and going AFK or offline during a raid doesn't stop it.
- **Logging off before the charge is used is a valid way out** (owner, 2026-12-28: "we should allow just that bit of cheese, raiders should be
  cautious not to get caught"). A base closes to raids the moment its side is offline; there is no grace period after a logout.
- **Nobody stays shut in:** when a raid fails, every raider still in the base is put just outside the border, whoever is offline at their next login. And at any
  time, a visitor who can't get out holds the mine button on any block for 10 s and is put outside too (only ever outside; not within 15 s of a fight). The first
  refusal tells them.
- **A raider's grave** never lands in the base they died in but just outside its border, so their things aren't behind a wall that came back.
- **Someone stands where a block comes back:** they are moved up to the first free spot, before the block is there.
- **The block:** 8 min of hitting as before. Once started, the raid runs to its end even if all defenders log off (was 10 min): logging off must not win.
- **It ends:** block broken → base fallen. No dig or hit for 5 min, or 30 min in total → failed, everything comes back, 24 h wait for each raider.
  Server restart → everything comes back, the starter gets the charge back, no wait for anybody.
- **Dying:** a defender whose way back is in the base or within 400 blocks, or who died in it, comes back 400-500 blocks from the base block, random
  direction, safe ground (spots are looked for in the background when the raid starts). The same for raiders (owner, 2026-12-27), else a bed next door wins the raid.
- **Warps** to within 100 blocks of the base are off for everyone while it runs.
- **After a fall** the land is open to all. For 1 h nobody can put a base there (also no raider), and the owner can't put one up anywhere.

### Nothing lost, nothing twice
`raids/<owner>.log`, one per base: a line with the place and the original block data is on disk **before** the block changes. Back it goes from that
list, whatever the world says, so it doesn't matter which chunks were saved at a kill -9. The list is kept until the world has been saved after the repair;
a block its owner breaks or replaces in between leaves the list first.
A line is in the file (so safe from a kill -9) before its block changes; it is forced to the disk by another thread within two ticks, and at the latest before a
world is saved, so a power cut can't leave a saved hole without its line either. At most 20 000 blocks a raid (about 1.5 MB). Putting back: 200 blocks a tick,
chunk by chunk, chunks loaded in the background. bases.yml itself is written the way it always was (temp file, fsync, atomic move, journal, player read-back). The charge and the jammer are taken with `BaseBook.commit` (as base blocks are); the
charge is written as "owed to its owner" for as long as the raid runs, so a crash gives it back once.

## 3. Signal Jammer
- Three sizes, prices as the owner agreed on 2026-12-27, each in one 3 x 3 grid (shapes and items in config): 1 day = 8 diamonds around a redstone block; 3 days = 2 diamond
  blocks + 2 diamonds (20) + 5 gold ingots; 5 days = 1 netherite ingot + 1 diamond block + 7 diamonds (16).
- Right-click your base block with it. Real time. Its end is kept with the owner, so moving the base keeps the rest.
- Not while one runs, not during a raid, not until 1 day after the last one ended. Starting a raid ends your own (asked first: click again within 10 s).
- After a fall the next base starts with 1 free day; the 1-day break doesn't stand in its way.
- Seen on the block: a small antenna with a blinking lamp and "jammed · 2 d 4 h left" above it, readable from 8 blocks (test_jammer_sign.py).
  Both stand in the air above the block at full brightness: inside the block there is no light. With only half a block of air the sign has it to itself;
  with a full block right on top there is no room, and nothing to see.

## 3b. Base alarm (owner approved the idea, 2026-12-28; every row marked P is a choice made while building it)
**Decided by the owner:** a craftable alarm placed in your own base; when somebody who isn't a friend comes in, the owner gets a private Discord message
through the bot, at most one per intruder every 10 minutes, with an off switch; closed messages become a note in the game; off when the base falls.
And, because messages alone were too little for a crafted block: while somebody of the owner's side is online, **strangers in the base glow through walls for
the owner and their friends only**, and are on their maps. Raiders can break the alarm during a raid and are hidden from then on. Shop customers neither glow nor
cause a message.

**Showing them**
| What | Choice (all **P**) | Why |
|---|---|---|
| Range | the whole base | a radius would have to be explained and shown; the land has a border everybody can see already |
| When | the moment somebody would be reported (3 s, 15 s riding or gliding, 60 s in a base with a shop); a raider at once | one rule for the glow and the message |
| Customers | next to an open shop nobody glows, also not who was reported before; a raider does | |
| For whom | the owner and every friend of theirs in the same world, wherever they are | who comes to help needs it on the way there; the maps reach that far, the glow as far as players are drawn |
| Invisibility potion, sneaking | don't help | else a cheap potion beats the alarm; the way out is breaking it |
| Spectators, creative, hidden admins | never shown | |
| In a car | shown like on foot, once they count | |
| Who it is | the mark on the maps says "intruder", with no name and no face of theirs; up close the name tag is there as always | |
| The mark | a red diamond with a white "!" and a red "intruder" beside it on the world map (owner's yes, 2026-12-28); friends stay a face in a green square. Drawn over friends | told apart by shape and sign too, for whoever doesn't see red against green |
| Do they know | outside a raid nothing tells them (hidden bases stay hidden). In a raid every raider is told once: "an alarm shows you to everyone who defends this base", and how to stop it | |
| Finding it | in a raid it rings every 2 s, heard for 24 blocks and through walls, with a note over it; within those 24 blocks the raider's bar says how far it is, not where | sound gives the direction, the number helps who plays without sound |
| Walls around it | one side must be open, wide enough to stand at. Walled in it shows nobody (messages still come); its menu says so, its owner gets a line when somebody would have been shown, and it can't be placed that way | nobody can wall it into chests where no raider ever gets to it |
| Breaking it | hold the mine button on it for 10 s; more raiders aren't faster; letting go starts anew | two or three walls' worth of digging, so it is a choice and not a must |
| Afterwards | the block stays as a dark, cracked one and drops nothing. When the raid has failed, or after a restart, it is whole again | the item never leaves its owner's record, so nothing can be lost or doubled |
| Switching it off and on, moving it | not during a raid | nobody can silence it just while raiders listen for it |

**Does it decide raids?** SiegeTest already lets defenders wall at exactly the right place every time, so its raids were always played as if everybody were seen. New in it
(`anAlarmDecidesNoRaid`): raiders who lose three to five minutes looking for the alarm still win with equal sides, four raiders beat one defender who sees them, and one
raider loses against four with or without it.

**How the glow works:** the server sends the entity's flags with the glowing bit to those players only (PrivateGlow, by reflection, no client change); nobody else's connection ever gets it.
The server repeats the real flags to everybody when one changes, so the glow is sent again at the end of every tick, to whoever has them in sight. Whether somebody may be shown is asked again every tick, only for who is
shown right now. The mark is the friends' heads channel (FriendNet), with a made-up id. Bit 2 of its flags makes the client draw the diamond (SmpFriends); a client from before draws it like a friend, with a default face. If a Minecraft update breaks the glow, it switches itself off with a line in the log; the maps go on.

**Messages and the block**

| What | Choice (all **P**) | Why |
|---|---|---|
| How many | one per base, watching all of its land | nothing to work out about ranges, and one message per visit instead of one per alarm |
| Price (owner, 2026-12-28) | 2 diamond blocks, 4 gold blocks, 2 ender pearls, 1 redstone block | expensive on purpose, but no netherite |
| Never lost by accident | taking it down needs room, else it stays up. A fallen base sends it to its owner's mailbox, or it waits until they are there and have room, for as long as it takes. As an item it doesn't burn, not even in lava. The item says that it comes back | at this price |
| The block | a steel cube with a bell, lamps lit while it is on (bedrock underneath, like the base block) | nothing breaks, moves or burns it. Outside a raid it never blinks or sounds: that would tell the intruder |
| Who handles it | only the owner puts it up, switches it and takes it down; not during a raid | the same as for the base block |
| When somebody counts | 3 s on the land; 15 s in a car, on a horse, in a boat or gliding | driving through isn't visiting |
| Who never counts | friends, spectators, players in creative, the dead | |
| Invisible players | count, like anybody | the message names nobody; they glow like anybody too (above) |
| The message names the intruder | **no**: "someone", or how many | the owner couldn't know the name without being there; a name turns an alarm into a tracker. In the game they can go and look |
| Once per visit | a visit ends after 10 minutes outside. Hopping over the border, logging off and on, or dying in there is the same visit | that is the "one per intruder every 10 minutes", also for somebody who stays for an hour |
| Several people | at most one message every 2 minutes; who comes in between is in the next one, as a number | five raiders at the gate are one or two messages |
| Ceiling | 8 Discord messages an hour per base; the rest waits in the game | a group can't use it to spam somebody |
| A base with a shop | no time counts within 12 blocks of an open shop; elsewhere strangers get 60 s to find it | customers are welcome; who wanders off for a minute isn't one |
| Somebody AFK in there | reported once | |
| Logging in inside a base | the same rules as walking in | |
| In the game | one line for the owner with distance and direction from the base block, and a soft bell only they hear | the direction is from that one moment: no tracking |
| Friends | whoever stands in that base gets the line. Others only if they asked ("tell me too" on the alarm): the line, or the Discord message while they are offline or AFK | most friends don't want somebody else's alarms |
| Discord | always (as approved) / only while offline or AFK / never; one button | |
| Their messages are closed, or Discord is down | the game says it: at once when they are on, otherwise at their next login ("people were in your base while you were away: 3"), with how to open them | |
| "Send a test" | a real message, once every 30 s | they know now whether it works, and not when it matters |
| A raid | the alarm sends no message while one runs, and who came in meanwhile isn't reported afterwards | raids have their own line and message. The alarm's message may come minutes before the raid's: that is its point |
| Signal Jammer | no effect on the alarm | a jammer stops raids, not visits |
| Taking the base down | the alarm comes along in the same step (room for both, or neither) | |
| The base falls | the alarm goes back to the owner with the block, by mail or into their hands. Its settings are kept | the raid costs the base, not the belongings |

**Outside a raid the intruder notices nothing:** no line, no sound, nothing at the block; clicking it gives a stranger the same refusal as any other block in there.
**Restarts:** the block, its settings and what nobody was told yet are in bases.yml. Who is on a visit isn't: a stranger who still stands there after a restart is reported again.
**Bot:** `/event` type `base-alarm` answers 204 (it is there), 409 (messages closed, or no Discord account known) or 502 (Discord failed), so the plugin knows
when the game has to say it. Its limit is separate from the raids', so alarms can never use up the message that says "you are being raided".
**Rules** are in core/AlarmWatch (pure, tested), where it stands and how it tells in core/Alarm, the rest in BaseAlarm; numbers under `bases.alarm`.
**Rolling back** to a plugin without it: it can't read a fallen alarm that still waits for its owner. Take the alarms down first.
**Needs a client build** for its look (client/icons); with an older client it works, but shows as a missing texture.

## 4. Things of someone else inside a new base
From now on a container, stand, boat, cart or frame remembers who placed it (in its own data). Inside a base its placer may still open, use and take it, both halves
of a double chest being theirs. Pets are known by their tamer. Shops and mailboxes: as today (their owners still dig them up, a shop only when it is empty; they stay, or the owner sends them back).

Six or more containers of one player who isn't a friend on the land mean that somebody lives there: no base ("someone who isn't your friend lives here"), like
with a bed. They count while they stand, so nobody can block land for good that way: until it is a base anybody can break them.

## 4b. Land that can't be anybody's (owner's yes, 2026-12-27)
| Structure | Base on it? | Why |
|---|---|---|
| Stronghold (End portal) | no | everybody needs the one way into the End |
| Nether fortress, bastion | no | blaze rods and wither skulls: no other source |
| Ocean monument, ancient city, trial chambers | no | one-time loot and spawners for all, and rare |
| Villages | yes | many people want to live in one, and there are enough; `village_*` can be added to the list |
| Dungeon spawners, mineshafts | yes | under nearly every 97 x 97 square there is one: refusing would leave no land |

List: `bases.land.no-structures`. The refusal is the same for all of them ("a base can't stand on this land · try somewhere else"), only comes when somebody
really places the block, and the border preview stays green: walking around with the block finds nothing. Growing a base asks the same question.
Cost: the chunks of the square (49 to 169) are fetched in the background, 16 a tick, once per placement; what a chunk holds is remembered. Nothing at any other time.
Measured on a desktop PC in a generated world: a big square (169 chunks) takes 5 ms of the main thread in all, at most 0.8 ms in one tick, answered after 1.5 s.

## 5. Texts (each explanation once per player; short lines always)
**Tooltips**
- Base Block: "only you + friends can break, build and open chests on this land" / "hold it to see the border, then place it"
- Breach Charge: "starts a raid on someone's base" / "right-click any block in their base while they're online"
- Signal Jammer: "nobody can raid your base for 1 day" / "right-click your base block with it"

- Base Alarm: "strangers in your base glow for you + friends" / "away? it sends you a message on Discord" / "place it in your base, with one side open"

**Cards** (the shared how-it-works card; once per player, again from the base menu and `/help cards`)
- Placing a base, "this land is yours now": "others can't break, build or open chests here" / "they can raid you while you're online: guard this block" /
  "a Signal Jammer on the block stops raids for days" · button "show the border"
- Crafting a breach charge, "raid a base": "use it on any block in a base while its owner is online" / "dig in and break the base block within 30 minutes" /
  "no luck? their walls come back and you wait a day"
- Crafting a jammer, "no raids for a while": "use it on your base block" / "nobody can raid you while it runs, day and night" / "raiding someone else ends it"

(`<...>` is filled in; generated from config.yml, the messages' keys start with `base-`)

**Refused, the first time ever (chat)**
- "this is <name>'s base: you can't break, build or open things here · a breach charge starts a raid (recipe book) · locked in? hold the mine button and you get out"

**Refused, from then on (one line, at most every 2 s)**
- "<name>'s base · you can't do that here"
- "someone's base block · a breach charge starts a raid"

**This land can't be yours**
- "a base can't stand on this land · try somewhere else"
- "someone who isn't your friend lives here · go further away"
- "someone who isn't your friend sleeps here"
- "a base just fell here · try again later"

**Charge refused (it isn't used up)**
- "use it on a block inside someone's base"
- "that's your own base · use it on someone else's"
- "that's a friend's base"
- "a raid is already on here · just dig in"
- "nobody is home · a raid only starts while the owner or a friend is online"
- "a Signal Jammer protects this base for <time>"
- "you raided this base already · again in <time>"
- "this base was just raided · again in <time>"
- "this ends your own jammer · click again to raid"

**The raid's bar, raiders**
- "raid get to the base block · <end> left"
- "raid break the base block: <left> to go · <end> left"
- and above the hotbar: "base block: <way>" (34 blocks ↗ · 12 down)

**The raid's bar, defenders**
- chat, once: "your base is being raided! Your base block is at <x> <y> <z> · stop them"
- chat, once: "<name>'s base is being raided! The base block is at <x> <y> <z> · help stop them"
- "raid keep them away from your base block · <end> left"
- "raid stop them: they dig at <x> <y> <z> · <end> left"
- "raid stop them at the base block: <left> until it breaks · <end> left"

**In a raid, once per player (chat)**
- "dig your way to the base block and break it · walls take longer than normal and drop nothing · chests stay shut until the block breaks (<minutes> minutes of hitting)"
- "keep them away from the base block until the time is up · place any block into a hole and the wall comes back · then everything they dug comes back by itself"
- "this one can't be dug · keep holding the button to squeeze past it"

**In a raid, when it happens**
- "squeezing past: <seconds> s · keep holding"
- "no room behind this · try another place"
- "that stays shut until the base block breaks"
- "in a raid you can only place plain blocks, ladders and torches"
- "this raid has dug as much as it can · go for the base block"
- "next block in <seconds> s"
- "the wall comes back here · place a block to bring it back now"

**Dying in it**
- "you're <blocks> blocks from the base because it's being raided · your bed works again after the raid"
- "you're <blocks> blocks from the base you raid · the raid goes on, your bed works again after it"

**The end, raiders**
- "raid over: nobody dug or hit for <minutes> minutes · the walls are back · you can raid this base again in <time>"
- "raid over: the <minutes> minutes are up · the walls are back · you can raid this base again in <time>"
- "the base block broke: you won · everything here is open now"

**The end, defenders**
- "you held them off · everything they dug is back"
- "<name>'s base held · everything they dug is back"
- "someone raided your base while you were away, and it held · everything they dug is back"
- "the raid on your base ended with a server restart · everything they dug is back"
- who started it, after a restart: "your raid ended with a server restart · the walls are back · your breach charge comes back to you"

**After a fall**
- "your base fell · chests and blocks on that land are open to everyone now"
- "your base fell while you were away · chests and blocks on that land are open to everyone now"
- "<name>'s base fell"
- "safe: your vault, shops and mailbox · your base block is on its way back to you, as big as it was"
- "in <time> you can put it up again · the first <free> nobody can raid it (a free jammer)"
- "you just lost one · you can put up a base again in <time>"
- "a free jammer is on: nobody can raid your base for <time>"

**Jammer**
- "jammer on: nobody can raid your base for <time>"
- "one is running already · <time> until the next works"
- "a new jammer works in <time>"
- "not during a raid"
- "only the owner can put a jammer on"
- on the block: "jammed · <time> left"

**Base menu**
- "only you + friends build and open chests here"
- "raids: possible while you or a friend are online"
- "raids: off for <time> (jammer)"
- "raids: off for <time> (you just held one off)"
- "raids: someone is raiding you now"
- "next: craft a Signal Jammer to stop raids for days"
- "next: a new jammer works in <time>"
- "next: keep them away from this block"

**Locked in as a visitor**
- "locked in? keep holding: out in <seconds> s"
- "you're outside the base"

**Warps**
- "that warp is next to a base that's being raided · try again after the raid"
- "this is someone's base · set your warp outside"

## 6. Cost
Land lookup: per world a short array of squares, no config and no map lookups; most events end there. No listener on hopper moves, block physics or player moves. Attributes and bars only for
people in a raid. Measured by a gradle bench (ns per lookup at 20 bases) and an e2e tick measurement (fluids, pistons, mobs in a base, with and without bases).

**The base alarm**, measured with `client/test/alarm_bench.py` on a weak test PC (4 slow cores, about as fast as the home server): one base, four people of its side, three
strangers, everybody walking, 2,400 ticks a run. ms per tick, mean of the runs (a tick may take 50). "After the tick" is the alarm's own work, which the server's tick time doesn't contain.

| | runs each | tick, no alarm | tick, alarm | after the tick, no alarm | after the tick, alarm |
|---|---|---|---|---|---|
| nobody strange on the land | 1-2 | 2.77 | 2.76 | 0.01 | 0.00 |
| three strangers, each shown to four | 3 | 2.23 | 2.32 | 0.00 | 0.54 |
| the same as raiders who hit the block | 3 | 3.04 | 3.14 | 0.01 | 0.48 |

So about 0.6 ms a tick while strangers are on the land, and nothing otherwise. (Too low: the test clients were never sent our plugin's own messages, so the real figure is higher; found 12-30, to be repeated.) Its 99th percentile is 1.2 ms. One single tick of the 14,400 with strangers and an alarm took 69 ms (the
next longest 2.2 ms); it came once and its cause isn't known.
