# Batch 4: owner picks of 2026-12-23 (mod rebuilds + our own extras)

## Context
The owner sent five mods to rebuild and then ticked our own ideas from a list (STATUS "NEXT SESSION", HISTORY 12-23).
The mod rebuilds are **our own implementations from each mod's described behaviour**. We never read or copy their code
or assets, and player-facing text never names them. Branch `qol4`. Nothing gets deployed without the owner's yes.

**Already built, so not rebuilt (owner: no duplicates):**
- Shulker box peek is live (client `SmpTooltips`, 12-10). Dropped.
- Crop growth % is in the look-at panel (`SmpLookAt`). Batch 4 adds only what the client can't know: the breeding
  cooldown and baby growth time, plus the pet owner (#17).
- Death waypoint: already a client waypoint (`SmpWaypoints`). The death recap adds no second marker.
- Horse stats already show the owner of a horse on the action bar (`HorseStats`). The look-at owner line covers every
  tamed animal, horses included. HorseStats stays as it is.
- Sorting by right-clicking an empty slot (`Sorting`, batch 1) stays. The sort button reuses its rules and code
  (`core/Sorter`); it is not a second sorter.

**Not picked:** faster path blocks, villager trade refresh.

## Shared rules (every feature)
- **Config switch:** `qol4.<feature>.enabled` in config.yml (the existing feature blocks, e.g. `sorting:`, are extended in place).
  The server group (worker A) uses its own block `qol4-server.<feature>` so the two groups' keys never collide.
- **Where it works:** `Settings.play(world)`, which covers the season worlds and the test plot. Never in the museum
  (`plugin.museum().here`), the arenas or the deathmatch.
- **Player text:** goes through `Messenger` (config `messages:`). One-time hints go through `Hints` (brand voice, never
  repeated, never in their face). Each feature gets a /help line.
- **/help pages:** a new page, **Inventory** (sort, quick-stack, trash, crafting buttons, refill, mouse tweaks), linked
  from Features. Features is full: header + 8 lines + back = 10, so two of its lines are merged. Other lines go into
  Survival, Building, Map and Social. test_configs.py checks that every page fits closed chat. The **Testplot** page says
  that right-click sorting needs survival (the creative inventory has no server click) and that the sort button works in
  both modes.
- **Testing on the test plot:** everything can be tested there, including portals. The test plot has a nether
  dimension through `test-guard.worlds`; check that and add it if missing.
- **Input:** every UI piece works with a mouse, on a phone (tap) and with a controller (SmpPadMenu cursor). Keys go in
  Options › Controls › smp.cuzzilla.fun (`Options.webExtraKeys`), rebindable, and must not clash: B U Y J R I G Z V M N (ours), H K (cars) and
  vanilla's WASD E Q F T L P C X are taken; O is the ping key.
- **No dupes, ever:** every item move happens on the server, on the main thread, inside one tick, on the player's
  *open view*, checked against the window id and state id the client sent. Each mover has a pure `core/` planner with
  unit tests that count every item (multiset in = multiset out) and **e2e tests that count items before and after**,
  including spam clicks, a full inventory, a closed screen mid-request, disconnecting mid-action, death, and two players
  on one chest.
- **Client ↔ server:** one new plugin channel `smp:qol`. It is a typed binary message, built like `smp:gun` (client
  `SmpQolNet`, modelled on `SmpGunNet`; server `QolNet`). Every client message has a per-player rate limit and size cap.
  A message from an older or modified client that makes no sense is dropped and never kicks. The client is UX only:
  the server re-checks everything.
- **Test hooks:** `TestHooks` state and reset for every feature (only with SMP_POLISH_TEST=1).

## Server-only quick wins (built first)

### 2. Nether portals link back
- **How:** when a player goes through a portal, `PlayerPortalEvent` gives the **portal they stood in** (A, the portal's
  block set found by flood fill from their block) and where they come out (B, after the event: the portal at the
  arrival spot). We store `B → A` for that player.
- **Going back:** entering portal B (any block of the same frame) sends them to the stored A, if A is still a lit portal
  of the same shape. Otherwise vanilla decides and the link is forgotten.
- **Storage:** per player, at most 16 links, LRU, saved with SafeYaml. Links are keyed by world plus the portal's lowest
  corner and axis, so a frame that is rebuilt elsewhere doesn't match.
- **Edges:** only players (other entities stay vanilla). The End is untouched. Spawning inside the portal stays
  vanilla-safe (vanilla's own exit search places them).
- **Tests:** unit tests for the link store and the frame key. e2e on the test plot: build two portals near each other
  in the overworld that both lead to the same nether portal; walk back from the nether and arrive at the one you came
  from, for both. Also: a broken source portal falls back to vanilla.

### 5. Half-slab breaking
- **How:** breaking a **double slab** in survival removes only the half under the crosshair. The server ray-traces the
  player's eye: a hit at y > 0.5 within the block is the top half (for a hit on the side face, the hit point's height
  decides; looking straight down = top, straight up = bottom). The remaining half stays as a single slab of the same
  type, keeping its waterlogging. Drops are one slab's drops for the tool used (tool tier, Silk Touch), with normal
  durability, stats and `BlockDropItemEvent`, and the break sound and particles play.
- **Sneaking** breaks the whole double slab the vanilla way (decision recorded in DECISIONS).
- **Creative:** removes the half too, with no drops.
- **Tests:** unit test for half selection from hit vectors. e2e checks the top and bottom halves, the item counts (one
  slab each break), a waterlogged slab, Silk Touch / wrong tool, and sneaking.

### 17. Pet protection (+ owner in the look-at panel)
- **How:** damage to a tamed `Tameable` (wolves, cats, parrots, horses and so on, incl. llamas and camels where
  tamed) from its own owner is cancelled. This covers melee, sweep, arrows/tridents/projectiles the owner shot,
  the owner's guns (the Guns damage path), and the owner's splash potions and TNT where Paper reports the source.
  A **sneak-attack** still hurts (deliberate), and a one-time hint says so.
- **Pet owner:** the look-at panel gets an owner line for tamed animals from the server (see #13). The name comes from
  the server, so it works for offline owners.
- **Tests:** e2e: the owner hits their wolf (no damage), a sneak hit (damage), another player hits the wolf (vanilla),
  a shot arrow, a gun.

### 18. Double doors open together + knocking
- **Double doors:** right-click a wooden door, and the door mirroring it (adjacent, same facing, opposite hinge, same
  half pairing, same open state before the click) toggles with it. Doors only (no fence gates), to keep vanilla
  feel. Copper doors open by hand, so they count. Iron doors don't open by hand, so they're left alone.
  - Redstone stays vanilla: powering one door doesn't drive its partner.
  - Sneaking opens only one door.
  - If the click is cancelled (protection), the partner doesn't move either.
- **Knock:** left-clicking a door with an empty hand in survival or adventure plays a knock sound (the wooden or iron
  door hit sound, louder), heard ~16 blocks away. At most one knock per 0.4 s per player. Mining still works normally:
  the knock only plays on a click, not on a held break. Creative breaks doors instantly, so no knock there (the hint
  says so).
- **Tests:** e2e: open/close both doors, a single door, a mismatched pair, sneaking, redstone, the knock sound event,
  and the rate limit.

### 21. Better ladders
- **Placing downward:** right-click a ladder with a ladder in hand. The new ladder goes at the **bottom of the column**
  (the first air or replaceable spot below the clicked column, max 64 down, needs a solid backing wall). It uses one
  ladder (none in creative), plays the place sound and fires a real `BlockPlaceEvent` so protections apply. Sneak +
  right-click places normally (vanilla).
- **Faster climbing (owner 12-23):** climbing up or down is faster when not sneaking; sneaking still holds you like
  vanilla. It is client-side movement in our overlay:
  the speed is applied in the port's climbing code, capped so Paper's movement checks never flag it, and the server
  only tells the client the feature is on.
- **Tests:** e2e: placing down from the top, a gap in the backing wall stops it, the item count, creative, and climb
  speed measured over 10 blocks.

### 20. Invisible item frames (and /image pictures)
- **How:** sneak + right-click an item frame or glow frame with shears to hide the frame (only its item stays
  visible). Do it again to show it again. It uses one durability point and plays the shear sound.
- **An invisible frame that loses its item becomes visible again,** so nobody loses an empty invisible frame on a wall.
- **Breaking** drops a normal frame item plus the item inside (vanilla).
- **/image picture walls (owner: must not clash):**
  - Shearing any tile of a picture hides **every frame of that picture** (ImageMaps knows the tiles). Shearing it again
    shows them all.
  - The map renderers, animated pushes (`pushFrames`), MapInitializeEvent re-attaching, breaking a tile (drops frame +
    map as today), taking a map out (that frame turns visible: the rule above), and ImageMaps' protection all keep
    working on invisible frames.
  - The test `qol/test_image.py` is extended: hide a still and an animated picture, they still render and animate,
    break a tile, take a map out, unhide.
- **Tests:** e2e: a plain frame with an item, an empty frame (refused: nothing to show), a glow frame, durability, and
  a picture wall as above.

### 16. Death recap
- **How:** the server keeps each player's last 20 s of damage (source player or mob, weapon or gun name, cause, amount
  after armour, time), in memory only. On death it is summed by source. After respawn, chat gets a short block, sent
  together with the grave line (Graves' pending death line comes first, the recap right after):
  - "killed by **Mob/Player** with **[item]**" (hover shows the weapon),
  - then one line with up to 4 sources like "14♥ Player (5 hits, Diamond Sword) · 3♥ fall · 1♥ fire" (+ "+N more").
  - The hover on the headline shows the timeline.
- **Edges:** guns (the source is the shooter and the gun's name), indirect kills (knocked off, an arrow then a fall:
  "doomed by"), void, /kill, self-inflicted (own TNT, own bow boost). Deaths in the arenas and deathmatch have their own
  screens there, so no recap there.
- **Tests:** unit test for the recap builder. e2e: a player hits another to death, fall + mob, a gun kill.

### 8. Auto-refill hotbar
- **How:** when the stack in the selected hotbar slot (or the off hand) runs out, the next tick moves a matching stack
  from the inventory into the **same slot**:
  - a tool or weapon breaks (`PlayerItemBreakEvent`): same material type, prefer the same enchantments;
  - the last block placed: `isSimilar`;
  - food eaten, a potion drunk, snowballs, eggs, pearls, wind charges and fireworks thrown or used. Buckets aren't
    refilled: an emptied bucket stays in the slot as an empty bucket.
- **No dupes:** the move only happens if the slot is still empty on the server at that moment. It is a single
  `setItem` swap from one slot to the other. A drunk potion / eaten stew leaves its bottle/bowl in the slot: that
  leftover swaps places with the refill (built 12-23).
- **Edges:** not while a menu is open, not in creative.
- **Tests:** unit test for the "best replacement" planner. e2e: place the last block, the next stack appears and the
  count stays exact; break a tool; throw the last pearl; a full inventory; a disconnect on the same tick.

### 13. Breeding cooldown + baby growth (+ pet owner) in the look-at panel
- **Server answers look-at requests:** the client sends the looked-at entity id or block position when its look-at
  target changes, and once a second while it stays (at most 5 requests/s). The server checks the target is within
  reach + 2 blocks and that the player really looks at it (a server ray-trace with tolerance). Then it answers on
  `smp:qol` with a few lines:
  - animals: "ready to breed", "breed again in 3:12", "in love", "grows up in 12:40";
  - tamed animals: "owner: Name".
- **Tests:** e2e: breed two cows and check the cooldown line counts down; a baby; a tamed wolf shows its owner; an
  entity out of reach gets no answer.

## Client UI (built second)

### 6. Sort button (extends Sorting)
- **As built (worker B):** button positions and protocol details are in DECISIONS § "QoL batch 4: inventory buttons".
  The container sort button shows only when the server says the window is a real container (VIEW). The trash slot
  hangs under the inventory panel (the right side belongs to status effects).
- **How:** a small button at the top-right of the chest, barrel and shulker screens and of the player inventory (incl.
  the creative inventory's survival tab). The client sends `sort <windowId> <area>`. The server runs the same
  `Sorting.sort` with the same rules (only sortable containers, the main 27 slots of your own inventory) and the same
  250 ms gap.
- **Creative:** right-click sorting can't work in the creative inventory (no server click), but the button does,
  because it is a server request. The Testplot /help page and hint say so.
- **Tests:** e2e: the button in a chest and in the inventory in survival + creative, with counts; a tap on the phone;
  a press with the controller.

### 7. Quick-stack to nearby chests
- **How:** a button next to Sort in the player inventory. Items from the **main 27 slots** (never the hotbar, armour
  or off hand) go into containers within 6 blocks that **already hold that kind** (`isSimilar`), filling partial
  stacks first and then free slots.
- **Which containers count:**
  - chests (a double chest counts once), trapped chests, barrels and placed shulker boxes;
  - not locked (vanilla lock), openable (a chest under a solid block or a cat can't be opened), within line of sight
    from the eyes, in a play world;
  - never ender chests, mailboxes (not containers), graves, vaults, lucky blocks, the Gunsmith's Bench, plugin GUIs or
    signal pods.
- **How the checks run:** one helper, `ContainerAccess.canOpen(player, block)`. Chest peek uses it too, so the two
  never disagree.
- **Feedback:** particles on each chest it filled and an action bar line ("12 stacks into 3 chests").
- **Tests:** unit test for the planner (counts). e2e: matching items move and the totals stay exact; a full chest; a
  locked chest; a chest behind a wall; a mailbox, grave and lucky block are never touched; another player has the
  chest open; spam; a disconnect.

### 3. Crafting grid buttons
- **How:** three small buttons beside the crafting grid, on the crafting table and the 2×2 inventory grid:
  - **rotate:** turns the recipe 90° clockwise inside the grid, keeping the shape;
  - **spread:** spreads each item kind evenly over the slots that already hold it (remainders go left to right);
  - **clear:** moves the grid into the inventory; what doesn't fit stays in the grid.
- **How the move runs:** the client sends `craft <op> <windowId> <stateId>`. The server applies the move to the open
  `CraftingInventory` with a pure `core/GridOps` plan, updates the result slot and resyncs. Nothing happens while the
  cursor holds an item.
- **Tests:** unit tests for GridOps (rotate 3×3/2×2, spread with remainders, clear into a full inventory), counting
  items. e2e: each button + the result slot afterwards, with counts; spam; closing the screen right after a click;
  phone + controller.

### 4. Trash slot + undo
- **How:** one slot drawn beside the survival inventory (not the creative one: creative has its own destroy slot).
  - Clicking it with an item on the cursor sends `trash <windowId> <stateId>`. The server deletes the view's cursor
    item and keeps it as that player's **last deleted** item (memory only).
  - The trash slot shows that item. Clicking the slot with an empty cursor puts it back on the cursor (undo).
  - A new deletion replaces the kept item.
  - The kept item is lost on disconnect or death (it was trash). A hint says this once.
- **Edges:** special items (guns, mailboxes, lucky blocks, armoured elytra) can be trashed like any item. Bundles work
  the same way.
- **Tests:** e2e: trash a stack, undo, trash twice, trash with the screen closing, a disconnect, a full cursor.

### 11. Pickup feed
- **How:** client-side. Small lines at the right edge ("+12 Cobblestone" with the icon). Lines merge per item while
  they show, then fade after 3 s. The source is the take-item packet (an item entity collected by you, with the
  count), so trades, crafting and commands don't show. Hidden with F1. Toggle in SMP Settings (HUD).
- **Tests:** e2e: pick up drops and check the feed lines (count merge); F1 hides them.

### 12. Chest peek (a deliberate exception to "look-at shows only what the client knows")
- **How:** looking at a chest, barrel or shulker box within reach shows up to 9 item kinds with counts (+ "and N
  more") in the look-at panel, from the server, through the same request path as #13. Only when
  `ContainerAccess.canOpen` is true. Mailboxes, graves, vaults and lucky blocks are never answered. The owner picked
  this on 12-23; recorded in DECISIONS.
- **Tests:** e2e: the contents appear, then update after a change; a locked chest and a mailbox show nothing; out of
  reach; another player's chest that you could open shows its contents (there are no claims).

### 9. Mouse tweaks
- **How:** client only, using **plain vanilla clicks**, so the server validates every move as usual:
  - **scroll wheel over a stack:** scroll down moves one item to the other inventory (pick up, right-click the target,
    put back); scroll up pulls one back;
  - **shift + drag** across slots shift-clicks each slot passed over;
  - **right-drag** (already vanilla) is unchanged.
- **Tests:** e2e counts after a scroll and after a shift-drag; spam scrolling never loses or dupes an item.

### 15. [item] in chat
- **How:** typing `[item]` in a chat message shows the held item's name in its rarity colour with a hover (name,
  enchantments, lore, count).
- **Size and safety:** the hover is built by us from a **sanitised copy** (no custom data, no book pages, lore capped
  at 6 lines of 64 chars, at most 8 enchantments, names capped), so long or odd items can't break chat or the bot.
- **Cross chat:** the bot event carries the sanitised item, the other servers show the same hover, and Discord shows
  "[Diamond Sword]". Bot tests included.
- **Tests:** unit test for the sanitiser (giant lore, odd components); e2e on one server; a cross-chat test in
  test_crosschat; bot unit tests.

### 14. Ping a spot
- **How:**
  - a key (default **O**, owner 12-23; rebindable) marks the block you look at, up to 128 blocks away. X clashes with
    vanilla (Load Hotbar Activator, Toggle Improved Transparency; DECISIONS "Sprint key"), and O is the only free letter
    (vanilla WASD E Q F T L P C X; ours B U Y J R I G Z V M N; cars H K). A test checks that no two default keys
    collide (ours vs ours, ours vs vanilla), unless one exists already;
  - friends in the same world within 256 blocks see a marker with your name and the distance for 8 s, drawn by
    SmpWaypoints' projection, plus a dot on the minimap and world map, and a short ping sound;
  - phones: a touch button in the top bar; controller: D-pad up.
- **Rate limit (server):** 1 per 1.5 s, 6 per 30 s.
- **Tests:** e2e: two players, the ping appears for the other one and is gone after 8 s; the rate limit; another world
  sees nothing.

### 19. Armor stand poser
- **How:** sneak + right-click an armor stand with an empty hand opens a **dialog** (26.3 dialogs, like the mailbox
  letter). It has presets (stand, wave, walk, sit, salute, zombie, point) and sliders for the head, body and both
  arms/legs (X/Y/Z, steps of 5°), plus toggles: show arms, small, base plate, show name. The server applies it.
- **Edges:** not on marker stands or stands owned by plugins (Seats, displays). Phones and controllers use the dialog
  natively.
- **Tests:** e2e: each preset, a slider, the toggles, a stand from another plugin refused.

### 1. Activity poses
- **How:**
  - the client sends its activity when it changes: chat open (typing), a container open (chest / furnace / crafting /
    anvil / enchanting / villager), a book open, the map (J) open, the inventory, and AFK (already tracked by AfkTracker);
  - just the activity id, never contents, at most 4 messages/s;
  - the server relays it to players within 32 blocks who can see the player (not to anyone if they're invisible,
    vanished or spectating).
- **What others see:**
  - an icon bubble over the head (typing dots, chest, book, crafting table, map), drawn like the voice icons;
  - a **pose**: arms forward holding a ghost chest or book. The pose comes from a player-model hook in our overlay;
    the held prop is a small item render, not a real item.
  - F1 hides the icons.
- **Tests:** e2e: two players; A opens chat → B sees typing (icon state hook + a screenshot); A opens a chest → chest
  pose; closing clears it; out of range nothing; the rate limit.

### Built (server group, worker A, 12-23)
- /help: a new page **Blocks** (slabs, doors, ladders, frames, poser; linked from Building) and **Extras** (portals,
  pets, death recap, refill, [item]; linked from Survival); the look-at line on Hud. Aliases: portal, pet, recap,
  refill, slab, door, knock, ladder, frame.
- The poser is two dialogs: the main one (presets, toggles, a button per part) and one 3-slider dialog per part.
- e2e: `client/test/qol/test_qol4_server.py`, picture walls in `qol/test_image.py`; unit: `core/Qol4ServerCoreTest`,
  `ItemCardTest`, `PosesTest`; bot: `test_an_item_card_crosses_with_the_chat_line_and_odd_codes_are_dropped`.

## Order and staffing
1. Server-only: 2, 5, 17, 18, 21 (server part), 20, 16, 8, 13 (server part).
2. Client UI: the `smp:qol` channel + an inventory button bar, then 6, 7, 3, 4, then 11, 12 (+13 client), 9, 15, 14,
   19, 1.
- **Workers:** two Opus workers, each in its own worktree branched from `qol4`, merged back by the supervisor after
  each group with the fast suite + polish `gradle check` + their e2e files.
  - Worker A: the server group, then 15, 19, 16 polish, and the e2e for each.
  - Worker B: the client channel + inventory UI, then 6, 7, 3, 4, 11, 12, 9, 14, 1.
- Heavy runs go through `heavy.sh`. Browser e2e runs with SMP_GPU=1. Rerun a failing test with its whole file.
- Notes and handovers: `<workdir>/webcraft-sites/qol4-notes/`.

## Owner answers (12-23)
- Ladders: climbing is faster when *not* sneaking; sneaking still holds you like vanilla (owner chose (a)).
- The supervisor's small calls stand: sneaking breaks the whole double slab, an owner's sneak-attack hurts their pet,
  double doors are wood and copper only, ping is on O (X clashes with vanilla; O and G were vanilla's
  key.friends / key.quickActions, useless here: the overlay unbinds both once on first boot, owner 12-23), the trash undo is lost on disconnect or death.
