# Chest shops: plan (2026-12-24)

Status: LIVE since 2026-12-27 (core, menus, displays, map, hints). Every finding of the review of the built code is fixed; its hopper dupe was reproduced end to end with
the old code (§ 8b). The answers in § 9 (and § 9.2: arriving items, closing a shop, the
unique-item display) are the spec. **The owner's top rule: no dupes, ever.
"Avoiding something is better than fixing it later."** So the design starts from item conservation (§ 2) and the
dupe threat model (§ 5) and the features are fitted around it. Code: smp-polish (`Shops*`, `core/ShopRules`,
`core/ShopTxn`). Player text through `Messenger`, hints through `Hints`, time through `plugin.clock()`.

## 1. What players get

- **Barter, no money.** The shop owner picks what they want in exchange (any item, the exact item: a renamed diamond is
  not a diamond). No server currency.
- **The Shop Sign** (craftable, recipe-book entry, lore says what to do). Hold it and right-click a chest or barrel you
  placed yourself → the setup flow (§ 3.1). The sign is used up and becomes the shop's label; closing the shop gives it back.
- **Three kinds of shop**
  - **Sell shop**: one item, N per sale, for M of a payment item. "N left" counts whole sales.
  - **Buy shop**: the owner wants an item and pays for it out of the till (the till holds the budget). Stops when the
    budget runs out or the stock is full ("room for N").
  - **Showcase (unique-item display)**: every item in the stock is its own listing with its own price; buyers scroll the
    items with full tooltips (enchanted gear, guns with attachments, armored elytra, filled shulkers) and buy the one
    they want.
- **Stock and till are separate** (stock and payment never mix). Till: 54 slots. A full till pauses the shop with one
  note to the owner. Stock: 54 slots.
- **Hoppers feed in only** (auto-restock, only the shop's exact item), nothing ever comes out of a shop by hopper,
  dropper, minecart or golem.
- **Floating item + price + stock** above the shop, greyed when sold out / paused; the **look-at panel** names it
  ("Shop · 1 netherite for 12 diamonds · 5 left · X's shop").
- **Sale notifications**: a chat line to the owner (batched, never spam), one "sold out" / "till full" note, and an
  **offline summary** on join.
- **Directory**: `/shops` (menu: nearest first, what/price/stock/owner/direction, plus "My shops"), markers on the web
  map (squaremap layer "shops") and on the client world map. **Discord `/shops`**: ephemeral reply, items, prices and a
  rough area only, **never a player name** (the export carries no names at all).
- **Limit per player** (default 10, § 9), **works on the test plot** (wiped at launch), **milestones/stats** (first shop
  and first sale of the season through Milestones, sales in /stats and the stats page).
- **Discovery**: recipe book, lore, one-time hints (after 30 min of play "craft a shop sign to sell stuff to friends";
  after crafting "right-click a chest you placed"; after the first sale; the first time a player looks at someone's
  shop "right-click to see what it sells"), `/help` Features + social line. Never repeated, never in their face.

## 2. The core decision: the shop's items live in the shop, not in the chest

**The chest (or barrel) is only the shop's body. Its own inventory is always empty; the stock and the till live in the
shop's own data file.** This is the one decision everything else rests on:

- A Minecraft server keeps items in three places that are saved at different times and never together: the world
  (chunks, saved by the autosave whenever Paper gets to it, written by an IO thread), each player's data file, and our
  plugin files. A purchase that takes from a real chest and puts into a player can't be saved atomically: if the player
  is saved and the chunk isn't when the server dies (kill -9, OOM, the watchdog's freeze kill), the chest comes back
  full and the buyer keeps the items. **That is a dupe we could only ever shrink, never close**, because Paper has no
  way to save one chunk synchronously.
- With stock and till in **one file per shop** (written atomically: temp file, fsync, rename; `SafeYaml`), every shop
  transaction touches exactly **two** atomic stores: the shop file and one player's data file. Two atomic stores can
  be made exact with a stamp + journal (§ 4). So every purchase, sale, restock and till take is **exact under kill -9**.
- Nothing can drain the body: there's nothing in it. Explosions, fire, pistons, /fill, a hopper below, a hopper
  minecart, a copper golem: none of them can reach the stock. If the block is destroyed anyway (an op's /setblock),
  the stock is still in the file (§ 3.8, "lost shop").
- Inserters are refused at the source (hoppers/droppers/the Crafter by the move event, golems by their target event,
  every interact path denied). Anything that still lands in the body's own inventory (an op's /item) stays a plain
  world item: the owner's menu shows "N items got into the chest itself · pop them out", which spills them as item
  entities at the body (same chunk as the body, saved together: exact; red team #8). Never through `txn`, never counted
  as stock.

What the owner sees: right-clicking your own shop opens the shop's menu (Stock / Till / Settings / Close shop), not the
chest's own screen. The chest lid still opens (Lidded API) so it feels like a chest.

## 3. Design

### 3.1 Setup (phone- and controller-friendly, the Mailboxes dialog pattern)
1. Right-click with the Shop Sign on a chest/barrel. Refused with one action-bar line if: not placed by you (the
   body's PDC `smp:placer`, written on every chest/barrel place; natural chests have none), not empty, a double chest
   ("shops are single chests: sneak-place to keep a chest single"), already a shop, you're at your limit, not a play
   world (`Settings.play`), not survival/adventure.
2. Dialog: "What kind of shop?" [Sell] [Buy] [Showcase] [Cancel].
3. Picker menu (a button menu, no item moves): "tap the item to sell/buy in your inventory", then "tap what you want in
   exchange". The shop stores a **1-count template copy** (bytes) of each; the player's items never leave their slots.
   Showcase skips the first pick (its payment pick is the default price item).
4. Dialog with two sliders (number_range): amount per sale (1-64, capped at the item's stack size × 9) and price
   (1-64 × stack), and [Open shop]. On Open the setup is re-checked from scratch (step 1), then the sign is taken (one
   stamped transaction, § 4) and the shop exists.
Every dialog answer is a server-side callback bound to the player, the shop and a one-time nonce (§ 5.6).

### 3.2 Buying (one or two taps)
- **Sell shop**: right-click → a dialog with the item itself (DialogBody.item, full tooltip), "1 netherite ingot for 12
  diamonds · 5 left · you can buy 3", [Buy 1] [Buy max (3)] [Cancel]. After a buy the dialog comes back updated (new
  nonce), so buying again is one more tap. Buy max = min(stock sales, what you can pay, room in your inventory, room in
  the till), computed again at commit.
- **Buy shop**: the same dialog mirrored: "pays 12 diamonds for 1 netherite ingot · budget for 4 · room for 7 · you
  have 2", [Sell 1] [Sell max (2)].
- **Showcase**: a button menu of the listings (display copies with a price line added), tap one → the confirm dialog
  with that exact item → [Buy] [Back].
- The own shop: the owner gets the owner menu instead; an owner can't buy from their own shop.

### 3.3 The owner's menu (button menu, nothing is ever on the cursor)
- Row 6 = buttons: Stock · Till · Settings · Close shop · status line (sales, "paused: till full"). Rows 1-5 show 45
  slots of the selected tab; a "page 2" button shows slots 46-54.
- **Every click is our own transaction**, never a vanilla slot move: tap a stock/till stack = take it (left: all,
  right: half) into your inventory if it fits; tap an item in your own inventory = put it in (stock: only the exact
  item for sell/buy shops, anything allowed for a showcase; till: only the payment item for a buy shop's budget,
  nothing for a sell shop). Each tap is one stamped transaction (§ 4). The view re-renders in the same tick.
- Showcase: tap a listing → price dialog (count slider; "pay with: the item in your hand / the shop's default").
- Settings: change price/amount (bumps the shop's **terms revision**, § 5.6), list in directory on/off, pause.
- Close shop: everything (stock, till, the sign) comes back into your inventory as far as it fits; what doesn't fit stays
  in the shop ("make room and close again"). The shop only ends when it's empty.
- Stray items (things that got into the body itself): "pop them out" button (spilled at the body, § 2).

### 3.4 Hopper feed-in
- **Nothing is ever changed inside the event** (red team #6, verified in Paper 26.3: the hopper's event item mirrors the
  live slot and its count is restored after a cancel; the dropper overwrites its slot from a copy taken before the
  event; the Crafter's event source is its ingredient grid and a cancelled result drops on the ground). The listener
  only **cancels** every move into or out of a shop body, and for a Hopper or Dropper block source pushing the shop's
  exact item into a sell shop it records "(shop, source position)".
- A task at the end of the tick re-reads each recorded source's REAL inventory, removes an exact counted amount of the
  shop's item (up to the stock room), and credits it to the shop's **arriving** list in ONE shop-file write per shop per
  tick (batched; never one fsync per item). Crafter, hopper-minecart and every unknown source: cancelled, nothing taken.
- **Arriving items become stock only after the world has saved the source** (red team #7, recommended, owner decision
  § 9.1): they turn into stock at the second world save (WorldSaveEvent) after they arrived, typically 5-10 min, and the
  display says "+12 arriving". Recovery after a crash **drops** the arriving list: if the hopper's chunk wasn't saved the
  items are back in the hopper (exact); if it was, those items are lost (never doubled). Plus a cap per shop per window
  (default 256 items / 5 min). Alternative: instant credit (a crash can double what fed in since the last save).
- Buy shops and showcases accept nothing from hoppers. Hopper minecarts never push (they only pull).
- **Pulling out** of a shop (hopper below, hopper minecart below): always cancelled (and there is nothing to pull).
- Copper golems: `ItemTransportingEntityValidateTargetEvent` denies a shop body as a target (no strays from golems).
- Needs `InventoryMoveItemEvent`, which `paper-world-defaults.yml` disables today (`hoppers.disable-move-event: true`,
  "no plugin of ours listens"). Turning it on costs an event per hopper move server-wide; our listener is one hash
  lookup by block position. Measured before it ships (§ 7.4). Owner decision if it costs too much (§ 9).
- The one place items cross from the world into a shop file: see § 5.3 (H-12) for its crash behaviour.

### 3.5 Floating display + look-at panel
- Non-persistent ItemDisplay + TextDisplay spawned on chunk load / shop create, removed on chunk unload (no orphaned
  displays after a crash). Updated in the same tick as every transaction, so the display always matches the stock.
- The floating item is a **look-only copy**: item model, custom model data, glint, dye, trim, name; never container
  contents, bundle contents, book pages or plugin data beyond what the gun renderer needs for the model (whitelist,
  unit-tested). It's a display entity: nobody can pick it up.
- Text: "1 netherite · 12 diamonds", "5 left" / "sold out" (grey) / "paused" (grey); buy shops "buys · room for 7".
- Look-at panel (LookNet): the shop line instead of chest peek. `ContainerAccess.canOpen` returns false for shop bodies
  (so quick-stack and chest peek never touch them).

### 3.6 Notifications
- Owner online: a chat line per sale, batched per 5 s per shop ("3 sales: 3× netherite ingot, paid 36 diamonds · 2
  left"), a soft sound. "Sold out" and "till full" once each until it changes.
- Offline: a per-owner summary queue in the shop data (counts per shop/item, not a log of names) → one chat summary on
  join ("while you were away: 14 sales in 3 shops … · tills are waiting").

### 3.7 Directory, maps, Discord
- `/shops` (our command like /vault; hidden from nothing, it's ours; /help lists it): menu of listed shops, nearest
  first: item icon (look-only copy), price, stock state, owner, distance + direction, coordinates if the owner lists
  them (§ 9). "My shops" tab: each of my shops with its till state.
- Web map: squaremap layer "shops" (the DropMarkers route), only listed shops. Client world map: markers through the
  existing map/waypoint path (smp:qol), same list.
- Discord `/shops`: StatsExport adds a `shops` block (item, price, stock state, rough area like "~1.2k NE of spawn"; no
  names, no exact coordinates); the bot formats it, ephemeral like the other slash commands.

### 3.8 Protection
- Only the owner can break the body (decided at HIGHEST, so a failed sign return can still cancel the break), and only when the shop is empty (else: "close the shop from its menu first:
  everything comes back to you"). Breaking an empty shop returns the sign (stamped transaction) and the block drops as
  normal.
  Until 12-31 no digging could start: the click handler denied the left click on a shop for everybody. Now only right clicks are denied; who
  may break it is decided when the block would break (a stranger sees cracks, the block stays). In creative nobody breaks a shop, not even
  its owner. Tests: client/test/qol/test_shops_dig.py, phone, controller and mouse in test_shops_inputs.py.
- Explosions (entity + block), fire/burn (barrels), pistons (block entities are immovable anyway), endermen/withers/
  ravagers (EntityChangeBlockEvent), the dragon: the body is removed from every block list (Graves/Mailboxes guards).
- A chest placed next to a shop never joins it: a placement that would form a double chest with a shop is cancelled
  with "sneak to place a chest beside a shop" (vanilla sneak-placing keeps chests single).
- A shop body that's gone anyway (op /setblock or /fill, a wiped region): the ChunkLoad stale check (Mailboxes
  pattern) marks it **lost**; the stock + till + sign wait in "My shops → collect" (stamped transactions into the
  owner's inventory). Never dropped on the ground, never deleted.

### 3.9 Limits, test plot, milestones
- Limit per player (config `shops.per-player`, default 10), counted per world group (season / test plot).
- Test plot: works like everywhere (`Settings.play`); shop files join `TEST_DATA` in tools/launch.py (test_launch.py
  checks it). **Creative or spectator players can't trade, stock or set up** (§ 5.9).
- Milestones (season only, through Milestones' own rules for names): first shop of the season, first sale; stats
  counters `shops-sales`, `shops-bought` in /stats + the stats page.

## 4. The transaction (how a dupe is made impossible by construction)

**Every movement of items between a shop and a player is one synchronous main-thread transaction**, started by a
validated request and finished in the same call: no state is held between ticks except an offer (which is only a
promise of terms and is re-checked).

```
txn(player P, shop S, request R):                       // main thread, one call, no scheduling inside
  0. settle    shops not frozen; S's last journal entry CONFIRMED (else refuse, § 4.2); P online, not dead, in S's
               world, within reach (6), survival/adventure; if any other screen is open (trade, parcel, vault,
               grave, crafting grid, a chest) it is closed and the request REFUSED ("tap again"): never settle-and-go
               on, because those features save on their own later timers (red team #14); P has no pending
               Vault/Mailbox/Grave write (each exposes `pendingFor(P)`; refuse while true); cursor empty; S exists,
               its body is still S's block (position + body PDC shop id); R's nonce unused; R's terms revision (and,
               for a showcase, the listing id + price + listing revision) == S's; global cap of transactions per
               tick not reached; P under 8/s
  1. read      the REAL current contents: P's 36 storage slots, S's stock + till (never a cached count)
  2. plan      n = min(requested, what each side can give and take) on COPIES (temp inventories, real stack sizes,
               all quantity math in long, terms re-validated: finite, ≥ 1, within caps); n == 0 → explain, change nothing
  3. check     conservation on the copies: for every item kind (isSimilar), before(P)+before(S) == after(P)+after(S);
               every moved stack is a stack that was read in step 1 (showcase: listing fingerprint == sha-256 of the
               stored item re-serialized now); a mismatch aborts (SEVERE log, test counter), nothing changed
  4. apply     IN MEMORY, stamp first: P's PDC `smp:shop-pseq` = k+1 (P's own counter, k = current), THEN only the
               changed storage slots; re-count P's real inventory against the plan (InvButtons.apply pattern).
               Any exception or mismatch here → put P's slots and stamp back, refuse; nothing durable happened yet
  5. journal   write S's file atomically (unique temp name, fsync, rename, fsync the directory) with the NEW stock/
               till AND the journal entry {realm, P, k+1, the shop's state BEFORE}, marked UNCONFIRMED.
               IOException → put P back as in 4, refuse, freeze shops, alert
  6. save      P.saveData(), then READ IT BACK from P's file (players/data/<uuid>.dat, then .dat_old: what a join
               loads; our NbtLite reads the PDC stamp) must show pseq k+1. Only then the entry is CONFIRMED (in
               memory; written with the next write of S, or at the next world save / clean stop at the latest). If the
               read-back fails (Paper's save swallows IO errors and logs only): take the change back out of P (memory,
               best-effort save), leave S's file as written (entry UNCONFIRMED), freeze all shops ("needs-recovery",
               a hard freeze no thaw lifts) and alert; recovery (restart, or `smppolish shops recover` with nobody
               online) decides from P's saved stamp. (As built 12-24: the plan first said "rewrite S to before";
               leaving the unconfirmed entry for recovery is the same outcome with one write fewer that can fail.)
  7. after     displays, notifications, stats, ledger line (shops-ledger.log, append-only)
```

Why stamp before slots (red team #4): if anything saves P between the two writes, P's file may hold the stamp without
the items (harmless: the shop file has the transaction and recovery keeps it… see below) but never the items without
the stamp. Dialog callbacks already run on the main thread (verified in Paper 26.3), so the transaction runs directly
in the callback: no extra tick.

### 4.1 Recovery
onEnable, before anyone can join (asserted in the kill -9 e2e), and `smppolish shops recover` (tests; refused unless
shops are frozen and nobody is online). For each shop file whose newest journal entry is UNCONFIRMED:
- **Realm check first** (red team #9): the entry carries a realm id (level name + a random id stored beside the
  playerdata). Recovery acts only if the realm matches, S's world is loaded and the playerdata directory exists;
  otherwise it keeps the journal and freezes the shop (a phase switch or a half-mounted restore must never "restore"
  every shop).
- Read P's saved pseq (`OfflinePlayer#getPersistentDataContainer`: the same `.dat` → `.dat_old` fallback as a join).
  pseq ≥ k+1 → the player's file has it: confirm. pseq < k+1 (or the file is missing in the right realm) → **restore S
  to `before`**.
- A shop recovery can't decide (its world isn't loaded yet, a realm mismatch, an unreadable player file) stays frozen,
  and **every player named in an undecided entry is refused every shop transaction** until it is decided (red team
  12-24 #2: otherwise their stamp would pass the entry's and a later recovery would confirm a buy that never reached
  their file). A world that loads later (testnether) re-runs recovery for its shops (WorldLoadEvent).
- Only the **newest** entry may ever be restored automatically. Older entries are confirmed by construction (step 6
  refuses to go on otherwise); an older unconfirmed entry is an anomaly: freeze + alert, never auto-restore (#10).
- Idempotent (running it twice changes nothing; property-tested).

Per-player counter, not a global or per-shop one (red team #1): P's PDC and the journal hold P's own sequence, so
nothing depends on other shop files surviving, on a counter file, on deleted shops or on the launch wipe (a wiped
season starts a new realm).

### 4.2 Confirmation and freezing
- A shop whose newest entry isn't confirmed refuses transactions; step 6's read-back confirms it in the same call, so
  in normal running nothing ever waits.
- `freeze` (all shops): any failed write or read-back, a backup in progress (H-16), a corrupt or missing shop file
  (H-33), `disablePlayerDataSaving` set at enable (then shops never run). Players see "the shopkeeper is counting, try
  again in a moment"; ops get a SEVERE log + a LagWatch-style Discord ops alert (no player names).

### 4.3 Ending a shop never deletes its journal (red team #5)
Close shop, break-empty and lost-shop collect leave a **tombstone** file (empty stock/till + the journal). It is deleted
only once its last entry is confirmed and at least one recovery has run since (next start), never before.

### 4.4 One writer (red team #12)
Every shop-file write is a full, current, main-thread write carrying the shop's write counter; a write with a lower
counter is refused. No async writer ever touches shop files. Sales counters, flags, owner summaries: in the shop
file through the same writer, or in `shops-owners.yml` (separate file, can't clobber stock).

Crash points and their outcome (each one has a test, § 7):
| Dies… | Shop file | Player file | Recovery | Result |
|---|---|---|---|---|
| in 0-4 | old | old | nothing | both old: no change |
| during 5 (temp written, not renamed) | old | old | temp ignored | no change |
| between 5 and 6 | new + unconfirmed k+1 | old (pseq k) | restore `before` | no change |
| during 6 (player temp written) | new + unconfirmed | old (`.dat` or `.dat_old`) | restore `before` | no change |
| after 6's save, before read-back | new + unconfirmed | new (pseq k+1) | confirm | the transaction happened |
| after 6 | new | new | nothing | the transaction happened |

The same `txn` runs every movement: buy, sell to a buy shop, owner stock in/out, till in/out, setup (sign in), close
(everything out), lost-shop collect, break-empty (sign out). There is no second code path that moves shop items.

## 5. Dupe threat model

The client is untrusted (CLAUDE.local.md: any member can join with a modified client and send any packet: clicks,
dialog actions with any payload, any slot/state id, at any rate). Every row: the hole → how it is prevented by design.

### 5.1 Concurrency
- **H-1 Two buyers at once / buy max racing stock changes.** → All transactions run on the main thread, one at a time;
  each reads the real contents at step 1 and computes n then. No cached "N left" is ever trusted.
- **H-2 The owner restocks or empties the till mid-purchase.** → The owner's menu clicks are transactions too, so they
  are ordered before or after the purchase, never inside. A buyer's open dialog shows stale numbers only; the buy uses
  the agreed terms (revision) and the current contents.
- **H-3 The owner changes price/amount while a buyer's dialog is open.** → Terms revision: the offer carries the
  revision it showed; a mismatch refuses and shows the new dialog ("the price changed").
- **H-4 Lag, two ticks, a click arriving late.** → Nothing spans ticks. Dialog callbacks run on the main thread
  (verified) and run the transaction directly, re-validating everything. A global cap of transactions per tick (the
  rest: "one moment") keeps the main thread short (red team #16).

### 5.2 The body and its neighbours
- **H-5 Hopper/dropper/minecart pulls out.** → Nothing to pull (body empty) and every pull from a shop body is
  cancelled (InventoryMoveItemEvent; § 3.4).
- **H-6 Hopper pushes the wrong item / into a buy shop.** → Cancelled; the item stays in the hopper.
- **H-7 Copper golem / Crafter / droppers with the wrong item.** → All refused at the source: the move event (fired by
  droppers and the Crafter even with `disable-move-event`, verified) and the golem target event. Copper chests aren't
  bodies. Whatever still gets in (op commands) is popped out as item entities at the body: same chunk, exact. Never
  taken through `txn` (that would put the player file ahead of the chunk: red team #8).
- **H-8 Double chests forming or splitting.** → Shops are single only; a placement that would join a shop is cancelled;
  a double chest can't become a shop. Nothing to split.
- **H-9 Pistons, explosions, fire, endermen, withers, the dragon.** → Removed from every block list / cancelled. Even
  if they got through, the body holds nothing.
- **H-10 /fill, /setblock, a region wipe.** → Stock is in the file; the shop becomes "lost" and its contents are
  collectable by the owner through `txn`. Never dropped, never deleted.
- **H-11 Breaking the shop during a purchase.** → Breaking and buying are both main-thread events: one comes first.
  Break is refused while the shop holds anything; a buy after a successful break finds no shop (step 0).

### 5.3 Crashes, unloads, saves
- **H-12 kill -9 / crash mid-transaction.** → § 4: journal + player stamp + recovery; every crash point restores both
  sides to the same state.
- **H-12b Hopper feed-in and a crash.** → The single world→file crossing: the item leaves the hopper (world, saved later)
  and enters the shop (file, saved now). With instant credit, a crash before the hopper's chunk is saved would double
  everything fed since the last save, and a lag machine that trips the watchdog's kill makes that player-triggerable
  (red team #7). **Design: "arriving" items** (§ 3.4): not stock until the second world save after they arrived;
  recovery drops the arriving list. Worst case after a crash: arriving items lost, never doubled. Plus a feed cap per
  shop per window. Owner decision § 9.1.
- **H-12c The hopper event itself** (red team #6). → Nothing is changed inside the event (cancel + record only); a
  later task re-reads the real source inventory and removes an exact count. Only Hopper and Dropper block sources.
- **H-13 Chunk unload mid-transaction.** → No transaction spans a tick and no shop state is in the chunk.
- **H-14 Save order chest vs till vs player.** → There is no chest store. Shop file (stock + till together) first,
  player second, recovery for the gap (§ 4).
- **H-15 Plugin reload / server stop.** → onDisable: close every shop menu and dialog offer (nothing is held in them),
  files are already current (arriving items stay arriving). onEnable runs recovery. `/reload` is unsupported anyway.
- **H-15b A failed player save that looks fine** (red team #2, verified: Paper's player save swallows IO errors and
  only logs). → Step 6 reads the stamp back through the join loader; no read-back = undo + freeze all + alert. A shop
  with an unconfirmed newest entry takes no transactions. `disablePlayerDataSaving` → shops never start.
- **H-15c An exception between the writes** (red team #3). → Memory first (stamp, then slots, re-counted), shop file
  second, player save third: a failure before the file write leaves nothing durable and is reverted; after it, the
  shop is rewritten to `before` and frozen.
- **H-15d Ending a shop** (red team #5). → Tombstone keeps the journal until confirmed + one recovery (§ 4.3).
- **H-15e The wrong player data at recovery** (phase switch, half-mounted restore; red team #9). → Realm id in every
  journal entry; mismatch or missing playerdata dir → keep the journal, freeze, never restore.
- **H-15f The counter** (red team #1). → Per-player sequence in the player's own PDC (§ 4.1): no global or per-shop
  counter that a deleted shop, a wipe or a restore could move backwards.
- **H-16 Backups and restore.** → The backup (itzg mc-backup: save-off, tar) copies the shop files and player files at
  slightly different moments. If a shop file is newer than the player file, recovery fixes it; if the player file is
  newer, it couldn't. So the backup **freezes shop transactions** while it copies: `PRE_BACKUP_SCRIPT` runs
  `smppolish shops freeze` over RCON and must see the "frozen" acknowledgement, else it aborts the backup (fail closed,
  red team #15); `POST_BACKUP_SCRIPT` thaws. No fixed-timer thaw: the plugin thaws on its own only if the backup
  container stops answering a liveness check (the worker confirms how mc-backup's hooks behave on failure). Frozen shops
  say "the shopkeeper is counting, try again in a moment". `plugins/SmpPolish/shops/` is inside the tar (EXCLUDES only
  drops `*.tmp`). A restore runs recovery on start. Restore drill (DEPLOY § 7) gets a shop step. (A docker-compose/backup
  change: owner-visible ops change, § 9.)
- **H-17 Power loss** (not kill -9). → Our file and directory are fsynced; Minecraft's player file is renamed without
  fsync (it falls back to `.dat_old`). The journal keeps the last 8 entries for the audit, but only the newest may ever
  be restored automatically; an older unconfirmed one freezes the shop for an op (red team #10). Same class as
  vanilla's own files on power loss; noted, not claimed exact.

### 5.4 Sessions and dialogs
- **H-18 Disconnect or relog mid-dialog / mid-menu.** → Offers and menu views live in memory per session and are
  dropped on quit; a callback from an old session finds no offer and does nothing.
- **H-19 Replayed or double clicks.** → Each offer has a one-time nonce consumed at step 0 (Buy 1, Buy max and Cancel of
  one dialog share it: the first wins); Paper callbacks are also `uses(1)` with a lifetime.
- **H-20 A callback id passed to another client** (two modified clients colluding). → Paper's callback map is global
  and not bound to a player (verified): our callback checks that the clicking audience is the player it was made for,
  and the offer lives in that player's per-session map; anything else is ignored and counted.
- **H-21 Forged dialog payloads** (made-up keys, NaN, Infinity, wrong types, huge or negative numbers; Paper hands the
  plugin unvalidated responses, verified). → Only registered callbacks, never static `customClick(Key)` actions; slider
  values rejected unless finite, then clamped; all quantity math in `long`; terms re-validated at commit and on load
  (amount and price ≥ 1); quantities are computed by the server (Buy 1 / Buy max), never taken from the client.
- **H-22 Forged menu clicks** (slot, window id, state id, action, a click in a stale view). → Every shop menu cancels
  every click and drag (top and bottom) and interprets it itself; the view remembers what each slot showed (listing
  fingerprint); a click on a slot whose fingerprint no longer matches the stock buys nothing. Window id must be the open
  shop view (MenuIds). Menus survive being opened again (DECISIONS: they hold no items).
- **H-23 Display copies escaping** (menu icons, dialog item bodies, floating items). → They are copies marked with
  `smp:shop-display` and never handed to anyone; every handed-out stack comes from the stored stock. A sweep on
  inventory open/join deletes anything carrying the marker (belt) and counts it (a test asserts zero).

### 5.5 Inventories
- **H-24 Inventory full / partial delivery.** → Never partial: the plan fits on copies with real stack sizes after
  taking the payment; buy max is the largest n that fits; nothing is ever dropped on the ground.
- **H-25 Payment from the cursor, off hand, armour, a bundle, the crafting grid.** → Only the 36 storage slots are read
  and written; the cursor must be empty; any open screen (crafting grid included, whose items would come back later
  and maybe drop) is closed and the request refused: the next tap starts from a settled inventory.
- **H-26 Shulker boxes inside shops, items with components (guns, armored elytra).** → Matching is `isSimilar` on the
  full item (every component). Stored as `serializeAsBytes` (data-version upgrades apply to stock and templates
  alike). Showcase listings are fingerprinted. Shulker box blocks can't be bodies.
- **H-27 Templates being real items.** → The sell/payment templates are 1-count byte copies, never handed out; the
  setup takes no items except the sign.

### 5.6 Modes and other features
- **H-28 Creative mode on the test plot.** → Creative and spectator players can't open the buyer dialog, the owner menu
  or setup; a gamemode change closes their shop views and offers. (Creative clients can write any slot of their own
  inventory, so nothing they do can be counted.)
- **H-29 /vault, ender chests, mailboxes, /trade, graves.** → The transaction only touches the player's storage slots
  in one call. Those features save on their own timers (Vault async after a few ticks, Graves next tick, the mailbox
  owner view after 40 ticks: verified), and a shop's `saveData` would put the player file ahead of theirs (red team
  #14). So: another open screen → closed and refused ("tap again"); a pending Vault/Mailbox/Grave write for that player
  → refused until it lands (each feature exposes `pendingFor(player)`). Shop menus are plugin GUIs: no sorting, no inventory buttons, no
  quick-stack, no trash (InvButtons only acts on real containers; tests check each).
- **H-30 Death mid-dialog.** → Dead players are refused; a respawned player is out of reach.
- **H-31 Owner and buyer the same player / a shop at its own limit.** → Own-shop buying is refused; limits are checked
  at setup.
- **H-32 Rate.** → 8 transactions per second per player (each writes a small file and saves the player); beyond that
  refused quietly.

- **H-29b The body's own screen** (red team #18: spectators open containers after the interact event unless denied).
  → Every interact with a body is DENIED for both hands in every game mode before anything else; pick-block and
  pick-entity on bodies and displays are cancelled; a body is identified by position + PDC shop id, never PDC alone.
- **H-29c Showcase listing swapped under a click** (two identical items, different prices; red team #19). → The offer
  carries listing id + price + listing revision; fingerprints are taken over the item re-serialized now.

### 5.7 Other
- **H-33 Shop file corrupt, missing, or a stack that won't decode** (red team #11). → The body's PDC holds the shop id
  and an index file lists every shop: a body or index entry without a readable file freezes that shop ("closed for
  repairs") + alert; a corrupt file is copied aside (SafeYaml); any stack that fails to decode (e.g. after a version
  bump) freezes the shop and the file is never saved over (Vault's "unreadable" pattern).
- **H-35 Huge items** (a showcase of shulkers full of max-size books; red team #17). → Byte caps per stack (setup and
  stocking refuse bigger ones) and per shop file; menu icons and the confirm dialog use the full item only under a
  size threshold, else the look-only copy + a tooltip summary + a "contents" page listing the inside items one by one.
- **H-36 Sweeps that delete.** → The display-marker sweep logs loudly with the full item and counts it (a test asserts
  zero), so a real item that got the marker by mistake is traceable.
- **H-34 Audit.** → `smppolish shops audit` totals every item kind over all shops; the append-only ledger lets an op
  trace any shop; e2e compares the ledger with the item counts.

## 6. Data

- `plugins/SmpPolish/shops/<id>.yml` per shop (SafeYaml with a unique temp name + directory fsync): owner, body
  (world, x, y, z, type), kind, templates (bytes), amount, price, terms revision, listing ids/prices/revisions, listed,
  paused, stock (54 × bytes), till (54 × bytes), arriving, write counter, journal (newest restorable + last 8 for the
  audit; each entry: realm, player, pseq, before, confirmed), sales counters; tombstones after a close (§ 4.3).
- `plugins/SmpPolish/shops/index.yml`: every shop id + body position (a missing file is noticed, H-33);
  `shops/realm.id` beside the data (H-15e). The body's PDC holds its shop id.
- `plugins/SmpPolish/shops-owners.yml`: offline summaries, hint/milestone flags.
- `plugins/SmpPolish/shops-ledger.log`: append-only, one line per transaction.
- All three in TEST_DATA (launch wipe) and in the backup.

## 7. Test plan (the gate for every worker)

### 7.1 JUnit (core, no server)
- `core/ShopRules`: n for buy 1 / buy max / sell max against every limit (stock, payment, inventory room with real stack
  sizes and partial stacks, till room, budget), terms revision, look-only copy whitelist, fingerprints.
- `core/ShopTxn` on a fake world (in-memory player inventories, shop store, a fake "disk" with crash injection):
  **the invariant**: for every item kind, total(players) + total(shops) changes only by the agreed exchange, after every
  operation.
- **Property tests** (jqwik or a seeded random loop, ≥ 10 000 runs): random interleavings of buyers, sellers, the owner
  stocking/taking, price changes, stale offers, replayed nonces, disconnects, creative switches, closes; the invariant
  after every step.
- **Crash property test**: random operation sequences with a crash injected at a random step (0-7) of a random
  transaction, then recovery: the invariant against the last durable state, and recovery is idempotent (run twice).
  Fault injection on the fake disk too: the player save silently not writing (step 6 read-back must catch it), the shop
  write throwing, an exception inside step 4, shop files deleted (closed shops), a realm mismatch, an undecodable stack.
- Hopper path on a fake: the source re-read removes exactly what is credited; a source emptied or changed between the
  record and the task credits nothing extra; arriving items only turn into stock after two world saves; recovery drops
  them.
- Mutation check (QOL convention): switch off each guard (nonce, revision, fit check, journal, recovery) → a test fails.

### 7.2 e2e (real clients, `client/test/qol/test_shops*.py`, `SMP_GPU=1`)
Every action counts items before and after with the ledger (extended: shop stock + till + display-marker count, by full
item fingerprint, not just material).
- Flows: setup (each kind, phone + controller + desktop), buy 1, buy max, sell to a buy shop, showcase scroll + buy, owner
  stock/till in and out, page 2, settings change, close shop, break empty, break refused, hopper feed (right item, wrong
  item, full stock), hopper below / hopper minecart below drain nothing, chest placed beside, explosion, /fill → lost →
  collect, display + look-at panel equal to the real stock after every step, notifications + offline summary, /shops,
  map markers, Discord /shops (stub, no names), the limit, hints once, /help entries.
- **Adversarial**: two clients buying the last item in the same tick; the owner emptying the till while a buyer clicks;
  replayed dialog clicks (`smppolish test replay`); a callback id used by the other client; forged menu clicks (stale
  state id, wrong window, every InventoryAction); disconnect with the dialog open, then reuse; breaking during a buy;
  creative switch with the menu open; a full inventory; shulkers, a gun with attachments and an armored elytra in a
  showcase (the buyer gets the exact bytes).
- **Hopper e2e**: a 64-stack in a hopper feeds one by one without the stack being lost or doubled (red team #6); a
  dropper and a Crafter facing a shop (refused, nothing taken, nothing on the ground); a copper golem ignores shops;
  arriving → stock after the saves.
- **Faults e2e**: the player-save read-back failing (test hook) freezes shops and changes nothing; a phase switch with an
  unconfirmed journal restores nothing (realm); a backup run (freeze ack, thaw) with a buyer clicking during it.
- **kill -9**: a test hook (`smppolish test shopcrash <point>`, TestHooks, SMP_POLISH_TEST=1) stops the main thread at
  a chosen step of the next transaction; the harness kills the server (`restart_server(hard=True)`), restarts, players
  rejoin, recovery runs, the ledger must equal the before (or the after, for "after 6") exactly, for every point of § 4's
  table. Plus a hopper-feed kill -9 that documents H-12b's bounded behaviour.
- Existing files re-run: mailbox, vault/trade, graves, sorting, inv buttons, chest peek, menu reopen, test plot.

### 7.3 Performance
- The move event on: MSPT with a 64-hopper sorter running, event on vs off, on the dev machine and the homelab profile.
- A transaction's cost (file write + saveData) under the 8/s cap.

### 7.4 Done means
gradle check, `tools/test-all.sh`, and the shops e2e plus the affected existing e2e files with SMP_GPU=1, all green; then
a fresh red-team pass on the BUILT code.

## 8. Build order (two workers)
- **Worker A: core + server**: ShopRules, ShopTxn (+ journal, recovery, freeze), the store files, all JUnit/property
  tests, the protection listeners, hopper handling, the body guards, audit + test hooks, TEST_DATA, the backup hooks.
- **Worker B: experience**: setup dialogs + picker, buyer dialogs, owner menu, showcase menu, displays, look-at line,
  notifications + summary, /shops + map markers + Discord export + bot command, hints, /help, milestones/stats; the e2e
  files (desktop, phone, controller). B calls only A's `txn` to move items.
- A lands ShopTxn first (interface agreed on day one: `ShopTxn.Result run(Player, Shop, Request)`), B builds against it.

## 8b. Red-team review (2026-12-24)
An independent reviewer read this plan and the existing code (and decompiled Paper 26.3 to check the claims). 20
findings, all folded in: the per-player counter (#1), the player-save read-back (#2), memory → file → save order (#3,
#4), tombstones (#5), the hopper event handled outside the event (#6), "arriving" items (#7), strays refused at the
source (#8), the realm id (#9), newest-entry-only restore (#10), missing files / undecodable stacks (#11), one writer
(#12), unvalidated dialog numbers (#13), refusing instead of settling other screens (#14), the backup freeze failing
closed (#15), the per-tick cap (#16), byte caps (#17), deny in every mode (#18), listing revisions (#19). Verified as
correct: `saveData` is synchronous and its file falls back to `.dat_old`; `OfflinePlayer#getPersistentDataContainer`
reads through the join loader; dialog callbacks run on the main thread with uses/lifetime; the facade holds.

**The hopper dupe, reproduced (2026-12-26).** Changing a hopper through Bukkit's live inventory never marks its chunk to be
written. In a quiet chunk the drained hopper came back full from disk and fed the shop again: 7 diamonds became 12, after a
chunk unload and after a kill -9. With `Shops.BlockEdit` (snapshot + `update`) it stays 7 in both. The earlier tests could
not see it: they didn't count "arriving" items, and they reloaded the chunk while it was still in memory
(`isChunkLoaded` is false seconds before the server writes and drops a chunk). `test_shops_redteam.py` now does both.

## 9. Owner decisions (answered 2026-12-24)
1. Hopper feed: "arriving" items become stock after the world save; never doubled (a crash can only lose arriving items).
2. A shop that holds anything can't be broken; "Close shop" returns everything exactly. A full owner inventory: what
   doesn't fit stays in the shop (no partial loss), "make room and close again".
3. Stock is managed through the shop menu (the body is empty).
4. The hopper move event: measured on the bench first; the number goes with the hand-in; the owner decides at deploy.
5. Backup freeze/thaw scripts: part of the feature's deploy; tests show a freeze failure aborts the backup and the thaw
   always runs.
6. Location in /shops and Discord: the owner picks per shop ("show location" toggle in setup and Settings). Hidden
   shops are listed by item and price only, with no map marker (web map or client map).
7. Defaults approved: Shop Sign = sign + gold ingot, 10 shops per player, barrels yes, only a chest/barrel you placed
   yourself, Buy 1 / Buy max.
