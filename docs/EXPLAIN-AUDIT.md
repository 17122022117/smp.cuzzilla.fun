# Does the game explain itself?

Audit, 2026-12-27. The rule it checks: a player reads nothing beforehand; every feature says what it does and what to do next
at the moment it's needed. /help is the reference and doesn't count as an explanation.

**How it was done:** by reading code, not by playing. Current features: branch `wave3` at `01d26cbc`. Coming ones: branches `reel`,
`stacking`, `activity`, `tv`, `drift`, `bases`, plus the plans on `main`. Nothing was built or run.

**Short names:** `c:1270` = `smp/polish/src/main/resources/config.yml` line 1270 · `h:210` = `smp/config/help.yml` line 210 · Java files
without a folder are in `smp/polish/src/main/java/fun/cuzzilla/smp/polish/` · client classes are in
`client/overlay/target_teavm_263/src/main/java/net/minecraft/client/web/smp/`. **(est)** = my estimate. Quotes leave out colour tags.

Contents: 1 result · 2 how hints work today · 3 every feature · 4 the fixes · 5 the first hour · 6 the "how it works" card ·
7 work packages · 8 not verified

---

## 1. Result

| | fine | weak | missing |
|---|---|---|---|
| Built (71) | 45 | 19 | 7 |
| Coming (8) | 3 | 1 | 4 |

The texts themselves are mostly good, and all 98 one-time hints have a trigger in the code. The gaps come from five habits:

1. **Things that aren't in your hand are never mentioned.** World map, waypoints, zoom, pings, friends, skins, flair: no hint, or
   one that only comes after somebody already used it.
2. **Almost every text names a keyboard key.** A phone or controller player is told "hold V", "W/S drive", "press F2", "press O". The
   server already knows what each player plays with (`InputBadges.mode`, `InputBadges.java:34`); only the badge uses it.
3. **Some hints are spent where they can't be read**: under an open chest, or in a clump of three after a death. A hint shows once, so
   it is then gone for good.
4. **Refusals are good, silence isn't.** Where something is refused there is nearly always a line saying why. Where *nothing happens*
   (empty gun with no ammo, a single elevator, a glider in the wrong hand) there is none.
5. **Big features get a paragraph of chat** instead of something you can look at and open again (bases, chunk loader).

## 2. How hints work today

- `Hints.offer` (`Hints.java:19`): once per player, ever, saved in `data.yml`. Up to 410 px wide it goes to the action bar for 3 s,
  wider goes to chat (`FontWidth.java:17`). By width, **35 of 98 hints are chat lines**; `ConfigTest.java:249-285` lists them by name, so a
  shortened or lengthened hint also changes that list.
- Two action-bar hints at once queue, 3 s each (`Hints.java:26-39`). **Chat hints don't queue**, and there is no limit per minute or hour.
- `offerAfterScreen` (`Hints.java:64`) waits until a menu is closed. Only hints raised by crafting and some menus use it. These use plain `offer`
  while a screen is open, or can be:
  - first chest opened: `Sorting.java:158` and `InvButtons.java:189`, **both at the same moment, both chat, about the same thing**
  - a map or item frame crafted: `ImageMaps.java:1073` (action bar, under the crafting screen)
  - everything on a timer: mailbox, shops, base, gallery, schematics, trade, sleep
- A hint counts as seen when it is *sent*, not when it could be read. A queued one is lost if the player logs off meanwhile.
- The server can't see that a player has their own inventory open, so `offerAfterScreen` can't wait for that one.
- Other action-bar lines may write over a hint. Only horse stats, the base border, plots, the race lines and the deathmatch wait
  (`holdsActionBar`, `Hints.java:55`); the rest of the ~140 action-bar sends don't.

---

## 3. Every feature

"Finds out" = how someone who reads nothing learns it exists, and how to use it when it matters. "Wrong" = what they see when it
doesn't work. The last column is the rating and what a player who doesn't read gets wrong.

### Surviving
| # | Feature | Finds out | Wrong | Phone / pad | Rating |
|---|---|---|---|---|---|
| 1 | Graves | after the first respawn: "you died at x y z · your things wait in a grave there" (c:1274), then the hint "only you can open yours for 10 min, anyone until 30…" (c:1276, `Graves.java:261`) | "<owner>'s grave · protected for…" (c:1277), "graves can't be broken · right-click to open" | works | **fine** |
| 2 | Vein mining | first ore or log broken *without* sneaking: "sneak while mining to take the whole vein or tree…" (c:1272, `Veinminer.java:86`) | – | works (sneak is a toggle) | **fine** |
| 3 | Crops | first grown crop broken by hand (c:1929, `Crops.java:118`) | – | works | **fine** |
| 4 | Sneaking grows crops | first sneak near one (c:1497, `Twerk.java:66`) | – | works | **fine** |
| 5 | Sleeping at 30 % | first night with company (c:1271, `Afk.java:129`) | vanilla's sleep counter | works | **fine** |
| 6 | Tools warn before breaking | "⚠ <item> · <n> uses left · repair it (Mending, anvil)" (c:1905) | – | works | **fine** |
| 7 | Anvils, bows, fishing, leaves | happens by itself; "costs <n> levels · no "too expensive" here, it works" (c:1498) | – | works | **fine** |
| 8 | Portals lead back | first linked trip (c:1224, `Portals.java:83`) | – | works | **fine** |
| 9 | Pets are safe from you | first blocked hit (c:1226, `Pets.java:51`) | the hint itself says "sneak to hit anyway" | works | **fine** |
| 10 | Death recap | two lines after a death, then "hover the recap line to see every hit" (c:1231, `DeathRecaps.java:179`) | – | nothing to hover on a phone | **fine** (the two lines say enough; the hint is one too many) |
| 11 | Hand refills | first refill (c:1232, `Refills.java:156`) | – | works | **fine** |
| 12 | 1.8 combat | first sword swing: "no cooldown, click fast · right-click a sword to block…" (c:1904, `Combat.java:507`) | – | **wrong advice**: there you *hold* Attack (h:110) | **weak**: phone and pad players tap and lose fights |
| 13 | Signal drops | title, chat with place, minutes and rule (c:1451), map pin, boss bar, hint on arrival (c:1464) | "the pod is still sealed · <t>" (c:1457) | works | **fine** |
| 14 | Lucky blocks | recipe in words when you open a table carrying gold blocks (c:1295, `LuckyBlocks.java:331`), near someone's block (c:1296), craft/place (c:1294) | "easy · the next lucky block in <s> s" (c:1299) | works | **fine**, the best-explained feature here |

### Building and moving
| # | Feature | Finds out | Wrong | Phone / pad | Rating |
|---|---|---|---|---|---|
| 15 | Sitting | first right-click on a stair or slab with something in hand (c:1916, `Seats.java:87`) | same hint | works | **fine** |
| 16 | Double slabs | after the first half breaks (c:1225) | – | works | **fine** |
| 17 | Doors, knocking | first door (c:1227, `Doors.java:68`) | – | works | **fine** |
| 18 | Ladders | first ladder placed (c:1228) | – | works | **fine** |
| 19 | Hidden frames | first frame hung (c:1229) | "put something in the frame first…" (c:1230) | works | **fine** |
| 20 | Armor stand poses | first plain right-click on one (c:1242, `Poser.java:76`) | dialog with named buttons | works | **fine** |
| 21 | Dark-spot marks, light in hand | first marks seen (c:1920, `LightOverlay.java:61`) | – | works | **fine** |
| 22 | Elevators | recipe book only; after crafting: "stand on one, jump to go up, sneak to go down · place them straight above each other" (c:1917); lore says the same (`Elevators.java:134`) | **one elevator alone: nothing happens, no word** (`Elevators.java`, `ride()` returns false) | works | **weak**: builds one, jumps, thinks it's broken |
| 23 | Hang glider | recipe book only; after crafting: "hold it in your off hand, jump, then press Space in the air" (c:1911) | in the main hand: nothing. Rockets: a line (c:1915) | "Space" is wrong there, and few know "off hand" | **weak**: jumps off a hill with it in the main hand |
| 24 | Armored elytra | first elytra picked up, or a smithing table opened with one (c:1907, `ArmoredElytra.java:168-175`) | "the wings are worn out…" (c:1910) | works | **fine** |
| 25 | Chunk loader | recipe book only; 3 chat lines after crafting (c:1284) | every refusal has a line (c:1290-1293) | works | **weak**: "keeps its chunk loaded" (lore, `ChunkLoaders.java:135`) means nothing to most, so nobody pays the price |
| 26 | Schematics | hint after 150 min (c:1899, `GalleryHint.java:50`) | "No schematics yet." (`SmpSchematicScreen.java:273`), no word on where to get one | works | **weak**: opens the page, sees an empty list, leaves |
| 27 | Pictures on walls | first map or frame picked up or crafted: "/image link turns a picture into maps on a wall" (c:1898) | every error has a line, `/image` alone prints the usage (c:1554) | typing a link is hard on a pad | **weak**: the hint leaves out the wall and the price, and after crafting it shows under the open screen |

### Inventory, map and screen
| # | Feature | Finds out | Wrong | Phone / pad | Rating |
|---|---|---|---|---|---|
| 28 | Sort / stack / tidy buttons | first chest: two chat hints at once (c:1273, c:1931); tooltips on hover | "no chest nearby already holds those items" (c:1940) | buttons work, "hover" doesn't | **weak**: both lines are behind the chest and gone when it closes |
| 29 | Scroll and shift-drag | the chest after that, once closed (c:1938, `InvButtons.java:190`) | – | shown there too, does nothing | **fine** (keyboard only: don't send it elsewhere) |
| 30 | Trash slot | tooltip "click here with an item to delete it" (`SmpInvBar.java:173`), then how to undo (c:1932) | the hint | works | **fine** |
| 31 | Chest peek, look-at panel | shows by itself (c:1933) | – | works | **fine** |
| 32 | Pickup list | shows by itself (c:1934) | – | works | **fine** (needs no hint) |
| 33 | Minimap | always on screen | – | works | **fine** |
| 34 | **World map, waypoints** | **no hint anywhere.** J, B and U are only in h:214-216, the key settings and the map page | "press B where you want one" (`SmpHudScreen.java:205`) | in the "…" / quick menu; the text still says B | **missing**: never learns there is a big map; walks home by memory |
| 35 | **Zoom** | **no hint** (h:222) | – | no button on phone or pad found | **missing** |
| 36 | **Pings** | only when somebody else pings first (c:1935, `PingNet.java:80`) | refused silently (`PingNet.java`, "far", "gap") | phone: pin icon, pad: hold d-pad up; the hint says "press O" | **missing**: if nobody starts, nobody ever learns it |
| 37 | Food preview, horse stats | show by themselves (c:1906) | – | works | **fine** |
| 38 | Screenshots + gallery | first Nether/End trip or 45 min: "press F2 for a screenshot…" (c:1903, `GalleryHint.java:36-49`) | "didn't reach the gallery (F2 to try again)" (`SmpGallery.java:367`) | camera icon / d-pad left; the text says F2 | **weak**: phone players look for a key they don't have |
| 39 | Ctrl+W, fullscreen, install | toast at the first Ctrl sprint (`SmpFullscreen.java:85`), a button in SMP Settings | – | phone tips for home screen and landscape | **fine** |
| 40 | **Own skin** | **nothing**, not even in /help; only the button in SMP Settings (`SmpVoiceScreen.java:47`) | "too large (max 64 KB)" | works | **missing** |

### Other players
| # | Feature | Finds out | Wrong | Phone / pad | Rating |
|---|---|---|---|---|---|
| 41 | **Friends** | hint only once a request exists (c:1537, `Friends.java:311,376,381,458`). **Nothing tells the first one how to ask** | every answer has a line (c:1503-1536); the page says "or sneak + right-click someone, empty-handed" (`SmpFriendsScreen.java:235`) | works | **missing**: and shops, mailboxes and bases all depend on being friends |
| 42 | Secret warps | 256 blocks from spawn (c:1496, `Warps.java:309`) | all lines clear (c:1476-1495) | typing needed | **fine** |
| 43 | Vault | after a respawn: "/vault keeps 9 slots safe forever, even when you die" (c:1502, `Vault.java:220`) | "not in the middle of a fight" | tap a suggestion | **fine** |
| 44 | Trade | within 5 blocks of someone (c:1553, `Trade.java:451`) | all lines clear | accept = a tap in chat | **fine** |
| 45 | Mailbox | after 20 min (c:1421), craft, place | "only they can take it down" and more | works | **fine** (placing prints two chat lines, c:1424 + c:1423) |
| 46 | Chest shops | after 30 min (c:2074), craft (c:2075), then a dialog that leads step by step | about 40 refusals, each says why | tested with touch and pad | **fine** |
| 47 | Voice chat | toast "hold V to talk · Options → SMP Settings to change" (`smp-voice.js:585-588`) and again in the welcome | "your browser blocked the microphone · allow it for this site" | phone: a chooser with 3 choices | **fine**; the welcome's "hold V" is wrong on phone and pad |
| 48 | Hand radio | recipe book, craft or pickup (c:1912), first voice heard (c:1913) | **voice chat off: nothing says so** | "push-to-talk" isn't a word everyone knows | **weak**: two players with radios and voice off hear nothing |
| 49 | Typing bubble, activity icon | first one seen (c:1936, c:1937) | – | works | **fine** (two hints for one idea) |
| 50 | **[item] in chat** | hint only *after* using it: "everyone can hover your item now" (c:1241, `ItemChat.java:71`) | – | no hover on a phone | **missing** |
| 51 | **Flair, /stats** | only the /help list | usage line | typing needed | **missing** |
| 52 | Chat between servers, names with icons | grey tag, hover card | – | no hover on a phone | **fine** |
| 53 | Milestones, daily title, season end | news lines, titles, boss bar | – | works | **fine** |

### Guns and cars
| # | Feature | Finds out | Wrong | Phone / pad | Rating |
|---|---|---|---|---|---|
| 54 | Making guns | first gunpowder (c:1607, `Gunsmith.java:561`), craft/place (c:1608), a "How it works" book in the menu (`Gunsmith.java:301-310`) | the menu lists what's missing (c:1605) | works | **fine** |
| 55 | Shooting, ammo | first gun in hand: "right-click aims, R reloads · ammo is crafted from gunpowder" (c:1680) | **reload without ammo: nothing** (`Guns.java:1122-1125` only sends the count) | aim and reload buttons appear on a phone; text says R | **weak**: presses R again and again, thinks the gun is broken |
| 56 | Repairs, attachments, thermal, grenades | bench menu, lore, c:1606 | "this gun is worn out · repair it at a Gunsmith's Bench" (c:1604) | works | **fine** |
| 57 | Building a car | first iron block or blast furnace (c:1662, `SurvivalCars.java:942,1596`), workshop menu shows what's missing | "no room for the car here · try flat open ground" (c:1618) | works | **fine** |
| 58 | Driving | near a car (c:1665), click (c:1666), at the wheel all keys in one chat line (c:1667, `SurvivalCars.java:2027`) | HUD notes: "out of fuel: coal or charcoal", "too steep…" (`SmpCarHud.java:82-86`) | **names W/S/A/D/H/K/R/F5/Shift to everybody** | **weak**: phone and pad players don't find the way out or the car menu |
| 59 | Fuel, tyres, repair, roof, trunk, pickup | each at its moment (c:1668-1678) | clear lines (c:1628-1649) | works | **fine** |

### Land
| # | Feature | Finds out | Wrong | Phone / pad | Rating |
|---|---|---|---|---|---|
| 60 | Base block | near your bed after 30 min (c:1348, `Bases.java:702-706`), craft (c:1349), a green or red border while you hold it, two chat paragraphs on placing (c:1364 + c:1350), menu | every refusal says why (c:1353-1363) | dialogs, tested | **weak**: about 5 lines of chat at the best moment, gone after. Many will think their chests are safe; today they aren't (h:259) |
| 61 | Being raided, raiding | owner: "Someone is breaking your base block at x y z" (c:1375); raider: 3 chat lines (c:1352), a bar with percent and time (c:1377) | "its owner and their friends are away · it only breaks while one of them is on" (c:1380) | works | **weak**: the owner isn't told what to do or how long they have |

### Other servers and pages
| # | Feature | Finds out | Wrong | Phone / pad | Rating |
|---|---|---|---|---|---|
| 62 | That there are other servers | "map, stats + more in the pause menu" (c:1270) | – | works | **weak**: "more" is an arena, a deathmatch, a race track and last year's world |
| 63 | KitPvP arena | title, then ~6 lines of chat (est) **on every join** (c:1875, `KitPvp.java:441`) | "pick a kit first · right-click the compass" (c:1876) | works | **weak**: the one step that counts drowns; the other servers say it once and then briefly |
| 64 | FPS deathmatch | long welcome once, then short (`Deathmatch.java:887`), a green DEPLOY row, a countdown line | "press any key for your loadout" (c:1586) | works (tested on a phone) | **fine** |
| 65 | Racing | welcome once, then short (`Racing.java:545`), menu item in the hotbar, one line per seat (`RaceGame.java:1014-1018`) | "lap invalid · all four wheels off…", "wrong way" | the text says R and Shift; it's a button there | **weak** on phone and pad only |
| 66 | Season 0 | title + "/go + a place name jumps there" (c:1580) **on every join** (`Season0.java:381`) | "no landmark called <name> · tab shows them" | typing a place name is the only way round | **weak**: flies about at random and leaves |
| 67 | Plots (not open yet) | welcome once, then short (`Plots.java:227`) | over 30 lines that say why, the best set in the project (c:1141-1222) | WorldEdit needs typing | **fine** |
| 68 | Login, error, stats and map pages | full sentences, what to do next | – | works | **fine** |
| 69 | Controllers | chat greeting with all main buttons (`SmpGamepad.java:739`), a page of buttons | – | the page has **no car or gun buttons** (`SmpControlsScreen.java:17-44`) | **weak** |
| 70 | Phones | buttons are icons; their names exist only for screen readers (`smp-touch.js:764-819`) | – | – | **weak**: pin, camera, aim and car icons have to be guessed |
| 71 | /help | clickable, near misses find the page | "no help page for that · /help features lists everything" (c:1928) | tap | **fine** |

### Coming
| # | Feature | What exists | Rating |
|---|---|---|---|
| 72 | Lucky reel (`reel`) | "skip the reel: Enter, a tap on it, or d-pad down · SMP Settings turns it off", 7 s into the first one | **fine**: names all three devices |
| 73 | Animals that stand together (`stacking`) | ×12 tag, "penned animals of a kind stand together · you still get them one by one" at the first join-up within 12 blocks or first click | **fine** |
| 74 | Live menus (`activity`) | "you see what others have open, they see yours · items: friends only" | **fine**: says the privacy part first time |
| 75 | TV (`tv`) | code: only the rules so far, no player text. Plan: recipe book, lore and a hint per step, clear refusals (TV-PLAN § Discovery path) | **weak**: good steps, but five parts and nothing shows the finished thing |
| 76 | Console (plan) | no word on how it is explained | **missing** |
| 77 | Drift mode (`drift`) | handling only; "The Lot" is planned as the place for a first drift | **missing**: holds the handbrake like in racing |
| 78 | Bases that protect, breach charge, Signal Jammer (plan on `main`) | rules, no texts | **missing**: the hardest feature of all to guess |
| 79 | Bounties (design) | "told at once", no explanation for the hunter or the target | **missing** |

Rated by group where features share one explanation. Not rated: Discord bot commands (Discord shows its own descriptions), the
test plot (gone at season start), rules that need no player action (animal limits, view distance).

---

## 4. The fixes

Texts are final proposals: lowercase, no exclamation marks, "·" between parts. Every action-bar line was measured with the
`FontWidth` rules and fits in 410 px, with a normal-length name.

### 4.1 Hints that know the device (fixes 12, 36, 38, 47, 55, 58, 65 and part of 23, 34)
`Hints.offer("x")` first looks for the message `hint-x-touch` or `hint-x-pad`, by `plugin.inputs().mode(p)`; without one, or with an unknown
device, it takes `hint-x`. An empty text means "not on this device". Server only.

| Hint | Keyboard | Phone | Controller |
|---|---|---|---|
| combat | ▚ click fast, there's no cooldown · right-click a sword to block | ▚ hold Attack to keep hitting · Use blocks with a sword | ▚ hold RT to keep hitting · LT blocks with a sword |
| car-keys | ▚ W/S drive · A/D steer · Space handbrake · Left Shift gets out · R car menu | ▚ pedals on the right, stick steers · the sneak button gets out | ▚ RT gas · LT brake · stick steers · A handbrake · B gets out · X car menu |
| ping | ▚ O marks a spot for everyone near you | ▚ the pin button marks a spot for everyone near you | ▚ hold d-pad up: marks a spot for everyone near you |
| gallery | ▚ F2 takes a screenshot · you can post it to the gallery | ▚ the camera button takes a screenshot · you can post it to the gallery | ▚ d-pad left takes a screenshot · you can post it to the gallery |
| map (new) | ▚ J opens the big map · B marks this spot | ▚ big map and markers: the ... button | ▚ big map and markers: hold Back |
| glider | ▚ glider: put it in your other hand (F) · then jump, and Space in the air | ▚ glider in your other hand: ..., Swap hands · jump, then Jump again | ▚ glider: other hand (d-pad right) · then jump, and A again in the air |
| gun | as now | ▚ the two extra buttons: aim and reload · ammo is crafted from gunpowder | ▚ LT aims, X reloads · ammo is crafted from gunpowder |
| mouse-tweaks | as now | (none) | (none) |

H, K and F5 leave the car-keys line; they are in the car menu's "how it works" (§ 6) and /help driving.

### 4.2 Silence becomes a line (22, 23, 48, 55)
| Where | Trigger | New text |
|---|---|---|
| `Guns.reload`, `plan == null` with an empty reserve | at most every 5 s | ▚ out of <ammo name> · craft more: recipe book, needs gunpowder |
| `Elevators.ride`, only one stop in the column | on a *jump* only (people sneak all the time), at most every 10 s, at most 3 times per player | ▚ this elevator is alone · put a second one straight above or below it |
| `HangGlider`, glider selected in the main hand | the glider hint, first time | see 4.1 |
| Radio lore, third line (`Radios.java:124`) | always | needs voice chat on: Options, SMP Settings, Voice |

The server can't tell that someone's voice chat is off: the gateway only reports "talking" and "muted" (`VoiceTags.java:26`). The lore line
needs no detection. A real warning would need the gateway to send one more state; worth doing the next time it is touched.

### 4.3 Things nobody mentions (34, 35, 36, 40, 41, 50, 51, 62)
| Feature | When | Text |
|---|---|---|
| Friends | 10 s within 5 blocks of someone who isn't a friend, after 15 min of play. Takes the place of the trade hint, which comes the next time | ▚ friends: sneak + right-click someone, empty hands · you see each other on the map (chat, 2 lines) |
| World map | first time 150 blocks from spawn; warps moves from 256 to 600 | 4.1 |
| Zoom | keyboard only, first time holding a spyglass, or after 50 min | ▚ hold C to zoom in · scroll for more |
| Pings | also: 30 s near another player, after 25 min | 4.1 |
| [item] | a chat message sent while holding an enchanted or renamed item, a gun or a car | ▚ write [item] in chat and everyone sees what you're holding |
| Flair | together with the "first hour" milestone, only to that player | ▚ one hour in · put a word by your name: /flair |
| Skins | after 70 min, and one line in /help social | ▚ your own skin: Options, SMP Settings, Skins |
| KitPvP arena | 30 s after a respawn, first time killed by a player | ▚ lost a fight? practise for free: pause menu, Server Links, kitpvp arena |
| Deathmatch | in the bench's "How it works" book, and once after closing the bench without making a gun | ▚ try every gun for free: pause menu, Server Links, fps deathmatch |
| Racing | after the first drive that ends normally, only while RACE_LIVE is on | ▚ like driving? race tracks: pause menu, Server Links, racing |

### 4.4 Shorter, and once (1, 10, 25, 26, 27, 28, 45, 60, 61, 63, 66)
| Text | Now | New |
|---|---|---|
| welcome (c:1270) | 4 lines, "hold V" for everyone, although the client says it too | ▚ signal acquired. if you die, your things wait in a grave · sneak while mining: the whole vein or tree · pause menu, Server Links: map, gun arena, racing and more · everything else: /help features *(clickable; "racing" only while it's live)* |
| inv-buttons + sorting | two chat lines behind a chest | one, after the chest closes: ▚ small buttons here sort and stack your stuff · hover one *(phone, pad: without "hover one")*. Drop `sorting` |
| graves | 2 lines | ▚ your grave: only you can open it for 10 min, anyone until 30, then it bursts |
| death-recap, pickup-feed, chest-peek | three hints | drop: all three show themselves |
| typing + activity | two hints | keep `activity`; `typing` only for the one who types: ▚ others nearby see what you type, never commands |
| veinminer | chat | ▚ sneak while you mine: the whole vein or tree at once |
| sleep | chat | ▚ night: <pct>% asleep is enough · AFK players don't count |
| image | no wall, no price | ▚ /image link hangs a picture · look at a wall, 1 empty map + 1 frame per tile *(after the screen closes)* |
| mailbox-placed (c:1424 + c:1423) | two chat lines | one: ✉ your mailbox is up · friends right-click it to leave things · you get a ping |
| base-placed (c:1364 + c:1350) | about 5 lines | the card (§ 6) and one line: ▚ your base is up · right-click the block for its menu |
| base-alarm (c:1375) | where | ▚ your base is being raided at <x> <y> <z> · go and fight them off, you have about <minutes> minutes |
| chunk loader lore + hint | "keeps its chunk loaded" | lore: your farm keeps running while you're away / furnaces, hoppers, animals · not crops / <n> per player. The hint: the card |
| empty schematics page | "No schematics yet." | second line: get a .litematic from a schematics site, then press Add *(client)* |
| kitpvp-welcome (c:1875) | every join, ~6 lines | first time: ▚ kitpvp arena. right-click the compass for a kit, then walk out of spawn · click fast · /spawn starts over · <credit>. Later: ▚ kitpvp arena · compass = kit · <credit>. **The credit stays on every join**: the map's licence asks for it (`kitpvp/README.md:8`) |
| season0-welcome (c:1580) | every join | first time as now, later: ▚ season 0 · /go jumps to places. Plus a compass in the hotbar that opens a list of places |

Two refusals are too wide for the action bar and lose both ends on a 16:9 screen: `car-limit` (c:1616, 423 px) and `fps-end-next` (c:1687,
436 px), both counted with their placeholders. New: "you have <n> cars out · pick one up first (sneak + right-click, empty hand)" and "next
round in <s> · pick your guns with the compass". A test should measure *every* action-bar text, not only the hints.

### 4.5 On the client (26, 65, 69, 70)
- Phone: the first time each group of buttons appears (world, gun, car), their names show under them for 8 s. The names are already in
  the code as `aria-label`s. Long press shows the name again.
- Controller page: two more columns, "at the wheel" and "with a gun".
- The map and waypoint pages name the key only on a keyboard ("press B" → "Waypoint here in the … menu").

---

## 5. The first hour

A new player on a keyboard, friends online, who chops, mines, builds a hut, sleeps, dies once. Minutes are **(est)**; the triggers are not.

### Today: about 25 hints
| Minute | What comes | Where |
|---|---|---|
| 0 | "hold V to talk" toast, vanilla's tutorial toasts, welcome | toast ×2+, chat 4 lines |
| 1-5 | pickup-feed · trade (first friend within 5 blocks) · activity, typing · veinminer (2 lines) · ctrl+w toast | bar ×4, chat, toast |
| 5-10 | combat (2 lines) · doors · **sorting + inv-buttons together (4 lines, behind the chest)** · chest-peek · mouse-tweaks | bar ×3, chat ×3 |
| 10-20 | light-overlay · refill · sleep (2 lines) · warps · crops (2 lines) · twerk | bar ×4, chat ×2 |
| first death | place of the grave · recap, 2 lines · graves (2 lines) · death-recap · vault: **5-6 lines and 2 bars in 6 s** | chat, bar ×2 |
| 20 | mailbox | bar |
| 30 | **base and shops in the same minute** | bar ×2 |
| 30-60 | gunsmith (2 lines) · cars · gallery (2 lines) · slabs, sit, ladders, frames by chance | chat ×2, bar ×2-5 |

Never mentioned in that hour: friends, the big map, zoom, pings, skins, the other servers by name.

### The rule that spaces them: skip, don't queue
Each hint gets a class in config, `hints.later: [ids]`:
- **now** (the default): answers what the player just did, or stops a loss. Graves, base, car, gun, shop, lucky, refusals. Always at once.
- **later**: nice to know. Not in the first 5 minutes, at most one every 4 minutes, not with a menu open, not within 10 s of PvP, not at
  the wheel. **If it isn't its turn, it isn't marked as seen**: the next door, chest or torch asks again. No queue to maintain.

Later: doors, refill, light-overlay, crops, twerk, sit, slabs, ladders, frames, poser, warps, map, zoom, ping, trade, friends, typing, activity,
inv-buttons, mouse-tweaks, mailbox, shops, base, gallery, cars, gunsmith, image, schematics, plots, skins, item-chat, vault.

This fits ENGAGE-DESIGN § 3: engagement hints (gun counter, records, heads) stay out for the first 20 minutes, at most one per
5 minutes, and share this same turn, so there is never one of each. Welcome and safety lines are outside it.

### After: about 12
| Minute | Comes | |
|---|---|---|
| 0 | welcome (3 lines), voice toast | |
| 2-5 | veinminer · combat | now |
| 6-20 | inv-buttons · light-overlay or doors · map · sleep | later, 4 min apart (sleep: now) |
| first death | place of the grave, recap, graves. Vault on a later turn | now |
| 15-25 | friends | later |
| 25-35 | base, beside your bed (from 25 min instead of 30) | later |
| 35-60 | pings · mailbox (from 45 instead of 20) · flair at the hour | later |
| after | shops 60 · skins 70 · gallery 75, or the first Nether trip · schematics 150 | later |

---

## 6. One pattern: the "how it works" card

For anything that needs more than one sentence: bases, raids, TVs, the console, drift, bounties, the Signal Jammer, chunk loaders, cars.

```
┌ your base ─────────────────────────────┐
│ [▣]  only you + friends open shops here │   the item as the picture
│  1  walls and chests are not safe       │   three lines, one idea each,
│  2  to raid you, others hit this block  │   what it does · what can go wrong ·
│     for 8 minutes while you're on       │   what to do next
│          [ show the border ]            │   one button that does the next step
│          [ got it ]                     │
└─────────────────────────────────────────┘
```

**Rules**
- Opens by itself **once**, and only as the answer to the player's own click on the thing (before its menu). Never on a timer, never while
  walking, fighting, driving or raiding: a raider or a target gets a line with a clickable [how it works] instead.
- Three lines, at most 60 characters each. A fourth line means the feature needs a second card or a simpler rule.
- **Always there again:** a "how it works" button last in the feature's menu; without a menu (elevator, glider), a clickable line on its
  /help page. No new command: `/help card <id>`.
- Same words as the lore and the menu. One name per thing.

**What exists already, so this is small**
| Part | Where |
|---|---|
| Server dialogs that work with mouse, touch and pad, no client build | `BaseMenu.java:166-178`, `RaceMenus.java`, `Poser.java`, `Mailboxes.java:461` |
| An item drawn as the picture in a dialog | `ShopUx.java:251` (`DialogBody.item`) |
| "Once per player, for good" | `Hints.firstTime` (`Hints.java:89`) |
| A "How it works" entry in a menu | the bench's book (`Gunsmith.java:301-310`), to become a click that opens the card |
| Clickable help lines | `HelpCommand.line` |

New: `HowTo.java` (one class, about 120 lines est) and a config section `how-to:` with icon, title, three lines and the button's action per card.
Tests: opens once, reopens from the menu, never during a fight, fits a phone's GUI.
The season page's `SmpCards` (ENGAGE-DESIGN § 4) are a gallery to choose from; this is a page to read. They don't replace each other.

**The cards** (texts)
| Card | Title | 1 | 2 | 3 | Button |
|---|---|---|---|---|---|
| base, today | your base | only you + friends can open shops and mailboxes here | your walls and chests are not protected | others can break this block while you or a friend are on | show the border |
| base, once it protects * | your base | nobody else can break, open or place anything in here | raiders need a breach charge, and you get an alarm | a signal jammer on this block stops raids for days | show the border |
| breach charge * | raiding a base | put it at the edge of a base while its owner is on | dig in, then hit the base block for 8 minutes | give up for 5 minutes and it all grows back | – |
| signal jammer * | signal jammer | put it on your base block: no raids for <n> days | starting a raid yourself ends it | after it runs out: 1 day until the next one | – |
| TV | build a tv | plastic blocks make the case, screens go on the front | a cable from any redstone power switches it on | right-click the screen and paste a YouTube or Twitch link | show the recipes |
| console | game console | stand it by a tv and connect the hdmi cable | everyone needs a controller, up to 4 play | hold one and right-click the tv to join | – |
| drift | drifting | hold W and tap Space in the bend: the car slides | keep W down, steer with small taps | long slides score, hitting a wall loses the points | go to The Lot |
| bounty, target | someone wants you | <who> put <what> on your head | it ends when you're killed or the time is up | your grave still only opens for you | – |
| bounty, hunter | bounties | pick a player and put up one of your own items | whoever kills them gets it. their friends can't | if nobody does it in time, you get it back | – |
| chunk loader | chunk loader | your farm keeps running here while you're away | furnaces, hoppers, redstone, animals. not crops | <n> per player, sleeps after <days> days without you | – |

\* These follow the proposals in FRIENDS-BASES-PLAN § 9 on `main`, which aren't all confirmed. Change the text with the rule. The bounty, console and
TV cards follow their plans in the same way. On a phone or pad the drift card names that device's buttons (4.1).

**Step hints for the TV** stay as planned. Add the missing-step line on the thing itself: a dark screen that is right-clicked answers "no
power · lay cable to a lever or redstone block", not a menu.

---

## 7. Work packages, in order of value

| # | Package | Fixes | Files | New client? | Size (est) |
|---|---|---|---|---|---|
| **1** | **Hints that fit**: device variants, "later" class, wait for menus, dropped and shortened texts, short welcomes on kitpvp and season 0, the two cut-off lines | 1, 10, 12, 27, 28, 36, 38, 45, 47, 55, 58, 63, 65, 66 | `Hints.java`, `InvButtons.java`, `Sorting.java`, `ImageMaps.java`, `KitPvp.java`, `Season0.java`, `config.yml`, `ConfigTest`, `test_new_player.py` | **no** | S-M |
| **2** | **Say what nobody says**: friends, map, zoom, pings, [item], flair, skins, other servers | 34-36, 40, 41, 50, 51, 62 | `Friends.java`, `Trade.java`, `Warps.java`, `PingNet.java`, `ItemChat.java`, `Milestones.java`, `GalleryHint.java`, `Gunsmith.java`, `config.yml`, `help.yml` | **no** | S |
| **3** | **No more silence**: ammo, lone elevator, glider, radio lore, chunk loader lore | 22, 23, 25, 48, 55 | `Guns.java`, `Elevators.java`, `HangGlider.java`, `Radios.java`, `ChunkLoaders.java`, `config.yml` | **no** | S |
| **4** | **The card**, with base, chunk loader and car first | 25, 58, 60, 61, 78 | new `HowTo.java`, `BaseMenu.java`, `Bases.java`, `BaseRaids.java`, `Gunsmith.java`, `CarMenus.java`, `HelpCommand.java`, `config.yml` | **no** | M |
| **5** | **Phone names, controller page, map page, empty schematics page** | 26, 34, 69, 70 | `client/smp-touch.js`, `SmpControlsScreen.java`, `SmpHudScreen.java`, `SmpSchematicScreen.java` | **yes**: put it in the next client release | S-M |
| **6** | **Coming features bring their card**: a line in each plan, "card text + step hints + refusals" as part of done | 75-79 | the plans of tv, console, drift, bases, bounties | with the feature | S each |

- 1 before 2: without the spacing, eight new hints would make the pile worse.
- 1, 2 and 3 all touch `config.yml` and `ConfigTest`: one worker after the other, or one worker for all three.
- 4 should be merged before bases that protect are built, so their rules arrive explained.
- Existing tests that pin today's texts and need the new ones: the car hints (`test_cars_seats_guns.py`, incl. "no car hint names a wrong key"),
  sleep, crops, gallery, bases, the first-join test (3-5 "·" in the welcome) and `ConfigTest`'s chat-hint list.

**A check for every new feature** (goes into the review of each package): how does someone find it without /help · what do they see the
second they first hold it · what happens when it's used wrong, and does it say what to do instead · do phone and controller players
get their own words · where can they read it again.

---

## 8. Not verified (needs the game running)

- Whether a chat or action-bar line can be read behind an open chest, and for how long. The code comment says "hidden or dimmed".
- The real number and minutes of hints in a first hour. The first-join test only covers a player who walks about for two minutes.
- Whether the first join also shows a pile of "new recipe" toasts: about a dozen recipes are unlocked at that moment.
- How soon after joining the server knows the device. Until then a player gets the keyboard text; a first hint in the first seconds may be wrong.
- Whether the device is known on every server: it comes with the voice positions, so it needs voice switched on there.
- How a dialog with a picture and three lines looks on a small phone. Shops use the same parts and are tested with touch and pad.
- What the client plays or shows when an empty gun fires. No text was found in the gun classes; a sound may exist.
- Zoom on phone and pad: no button found in the touch layer or the controller page.
- Texts drawn by the page itself were read in the source only, not on a screen.

---

## 9. Built since (packages 1 to 5)

- **Hints take turns** (`Hints`, `core/HintTurns`): ids in config `hints.later` (belong to a moment) and `hints.tips` (don't) come 5 minutes after
  joining at the earliest and 7 or 10 minutes after the hint before; every other hint shows at once. A refused one stays unseen and asks
  again. `HintTurnsTest` plays a first hour: 31 hints before, 12 now, all 43 within six hours. A new hint that can wait goes into one of the lists.
- **The device's own words**: message key + `-touch` or `-pad` (`Messenger.keyFor`); empty = not on that device; unknown = keyboard.
- **Nudges** (`Nudges`, config `nudges:`): the things nothing in the world leads to.
- **The card** (`HowTo`): API in its class comment; readable again with /help cards.
- **Client**: vanilla's tutorial, Social Interactions and "New Recipes" pop-ups are off, our own come one at a time and never over a menu
  (`SmpToasts`); phone buttons show their names the first time ("Button names" in the "…" menu shows them again, instead of a long press: a slow tap would
  have been taken for one); the pages that name a key know the device (`SmpInput`).
- **Controller**: the long greeting waits while you're in a moving car (idle creep counts as standing), and in a race car until you're out of it (`SmpGamepad.roadIsClear`).
- **Empty gun**: R with nothing left to load reaches the server, so its hint can show; the picture says "NO AMMO", not "RELOAD".
- **Schematic guide**: says that it shows what's within 24 blocks when the build reaches further; grass and dirt count as each other.
- **World map**: saved about two seconds after you stop changing it (at most every 5 s), and an F5 right after a change keeps it.
- **Server dialogs** (shops, bases, cards, the links page): no "custom screen" button beside the title, a dark ground under them
  (`SmpMenu.under`), and every one closes with Esc (`test_configs.py` checks new ones).
