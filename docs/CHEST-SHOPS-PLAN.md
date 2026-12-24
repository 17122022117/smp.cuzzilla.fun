# Chest shops: plan (2026-12-24)

Status: PLAN, not built. Branch `chest-shops`. The owner's answers (barter, shop-sign tool, the extras, stock rules,
unique-item display) are the spec; the open points are listed in § 9. **The owner's top rule: no dupes, ever.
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
- Anything that still lands in the body's own inventory by a path we don't intercept (a Crafter's output, a golem, an
  op's /item) stays a plain world item: the owner's menu shows "N items got into the chest itself · take them". It is
  never counted as stock, so it can't be sold twice or vanish.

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
- Stray items (things that got into the body itself): "take them" button, a plain chest take.

### 3.4 Hopper feed-in
- Hoppers, droppers and hopper minecarts **pushing into** a shop: only the shop's exact item (sell shop) is accepted,
  moved by us from the source inventory into the stock (stock full or wrong item → refused, the item stays in the hopper).
  Buy shops and showcases accept nothing from hoppers.
- **Pulling out** of a shop (hopper below, hopper minecart below): always cancelled (and there is nothing to pull).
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
- Only the owner can break the body, and only when the shop is empty (else: "close the shop from its menu first:
  everything comes back to you"). Breaking an empty shop returns the sign (stamped transaction) and the block drops as
  normal.
- Explosions (entity + block), fire/burn (barrels), pistons (barrels; chests are immovable anyway), endermen/withers/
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
  0. settle    P online, not dead, in S's world, within reach (6), survival/adventure, no other plugin screen open
               (a non-shop view is closed first so its own close logic settles: trade, parcel, vault), cursor empty,
               S exists, body is still S's block, not frozen (§ 5.12), R's nonce unused, R's terms revision == S's
  1. read      the REAL current contents: P's 36 storage slots, S's stock + till (never a cached count)
  2. plan      n = min(requested, what each side can give and take) on COPIES (temp inventories, real stack sizes);
               n == 0 → explain which limit, change nothing
  3. check     conservation on the copies: for every item kind (isSimilar), before(P)+before(S) == after(P)+after(S);
               every moved stack is a stack that was read in step 1 (showcase: the listing's fingerprint == the stored
               item's sha-256 of serializeAsBytes); a mismatch aborts (SEVERE log, test counter), nothing written
  4. journal   txn id N = ++S.seq (global counter). Write S's file atomically (temp, fsync, rename) with the NEW
               stock/till AND a journal entry {N, P, the shop's state BEFORE N}
  5. apply     P's storage = the planned copy; P's PDC `smp:shop-txn` = N
  6. save      P.saveData()  (synchronous; the player's file is replaced atomically, PDC included)
  7. after     displays, notifications, stats, ledger line (shops-ledger.log, append-only)
```

**Recovery** (onEnable, before anyone can join; also `smppolish shops recover` for tests): for each shop file with a
journal entry {N, P, before}: read P's saved stamp (`OfflinePlayer#getPersistentDataContainer`, present in
paper-api 26.3). Stamp ≥ N → the player's file has the transaction: drop the journal. Stamp < N → the player's file
doesn't have it (the server died between 4 and 6): **restore the shop to `before`**. Both stores then agree.

Why only one entry per shop: step 6 finishes before the call returns, so when transaction N+1 on the same shop starts,
N is already in the player's file. The only transaction that can be in doubt is the last one of each shop. (Gate: the
worker confirms in the Paper 26.3 server source that `saveData` writes synchronously and replaces the file atomically;
the kill -9 e2e of § 7.3 proves it.)

Crash points and their outcome (each one has a test, § 7):
| Dies… | Shop file | Player file | Recovery | Result |
|---|---|---|---|---|
| before 4 | old | old | nothing | both old: no change |
| during 4 (temp written, not renamed) | old | old | temp ignored | no change |
| between 4 and 6 | new + journal N | old (stamp < N) | restore `before` | no change |
| during 6 (temp written) | new + journal N | old | restore `before` | no change |
| after 6 | new + journal N | new (stamp N) | drop journal | the transaction happened |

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
- **H-4 Lag, two ticks, a click arriving late.** → Nothing spans ticks. Dialog callbacks (they may run off the main
  thread) only enqueue; the transaction runs on the main thread and re-validates everything.

### 5.2 The body and its neighbours
- **H-5 Hopper/dropper/minecart pulls out.** → Nothing to pull (body empty) and every pull from a shop body is
  cancelled (InventoryMoveItemEvent; § 3.4).
- **H-6 Hopper pushes the wrong item / into a buy shop.** → Cancelled; the item stays in the hopper.
- **H-7 Copper golem / Crafter / other inserters without an event.** → The item lands in the body's own inventory: a
  plain world item, shown to the owner as stray, never counted as stock. Copper chests aren't allowed as bodies (golems
  take from them). Not a dupe, not a loss.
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
  and enters the stock (file, saved now). A crash before the hopper's chunk is saved brings the item back in the hopper
  while the stock keeps it. This is exactly the crash behaviour of a vanilla hopper feeding a chest across a chunk
  border (and of vanilla in general: chunks and players are never saved together); it needs a server crash, can't be
  triggered by a click, and is bounded by the world autosave. It can't be closed without a synchronous chunk save, which
  Paper doesn't offer. **Owner decision (§ 9.1)**: accept (recommended) or no hopper feed. Everything else in the shop
  is exact.
- **H-13 Chunk unload mid-transaction.** → No transaction spans a tick and no shop state is in the chunk.
- **H-14 Save order chest vs till vs player.** → There is no chest store. Shop file (stock + till together) first,
  player second, recovery for the gap (§ 4).
- **H-15 Plugin reload / server stop.** → onDisable: close every shop menu and dialog offer (nothing is held in them),
  files are already current. onEnable runs recovery. A `/reload` is unsupported anyway; the files make it harmless.
- **H-16 Backups and restore.** → The backup (itzg mc-backup: save-off, tar) copies the shop files and player files at
  slightly different moments. If a shop file is newer than the player file, recovery fixes it; if the player file is
  newer, it couldn't. So the backup **freezes shop transactions** while it copies: `PRE_BACKUP_SCRIPT` runs
  `smppolish shops freeze` over RCON, `POST_BACKUP_SCRIPT` `thaw`, with an automatic thaw after 15 min. Frozen shops say
  "the shopkeeper is counting, try again in a moment". A restore runs recovery on start. Restore drill (DEPLOY § 7)
  gets a shop step. (Needs a docker-compose/backup change: owner-visible ops change, § 9.)
- **H-17 Power loss** (not kill -9). → Our file is fsynced; Minecraft's player file is renamed without fsync. The
  journal keeps the last 8 entries per shop with the player of each, and recovery checks them all, but a reordered
  power-loss write can still disagree. Same class as vanilla's own files on power loss; noted, not claimed exact.

### 5.4 Sessions and dialogs
- **H-18 Disconnect or relog mid-dialog / mid-menu.** → Offers and menu views live in memory per session and are
  dropped on quit; a callback from an old session finds no offer and does nothing.
- **H-19 Replayed or double clicks.** → Each offer has a one-time nonce consumed at step 0 (Buy 1, Buy max and Cancel of
  one dialog share it: the first wins); Paper callbacks are also `uses(1)` with a lifetime.
- **H-20 A callback id passed to another client** (two modified clients colluding). → The callback is bound to the
  player it was made for and checks that the clicking audience is that player; anything else is ignored and counted.
- **H-21 Forged dialog payloads** (made-up custom-click keys, huge numbers, negative numbers). → Only registered
  callbacks are used, never static `customClick(Key)` actions; slider values are clamped and re-derived from the shop's
  terms; quantities are computed by the server (Buy 1 / Buy max), never taken from the client.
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
- **H-25 Payment from the cursor, off hand, armour, a bundle.** → Only the 36 storage slots are read and written; the
  cursor must be empty (refused otherwise); bundle contents don't count as payment (the bundle is an item).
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
  in one call; any other open plugin screen is closed first so its own close logic settles (trade offers back, parcel
  back, vault written) before step 1 reads. Shop menus are plugin GUIs: no sorting, no inventory buttons, no
  quick-stack, no trash (InvButtons only acts on real containers; tests check each).
- **H-30 Death mid-dialog.** → Dead players are refused; a respawned player is out of reach.
- **H-31 Owner and buyer the same player / a shop at its own limit.** → Own-shop buying is refused; limits are checked
  at setup.
- **H-32 Rate.** → 8 transactions per second per player (each writes a small file and saves the player); beyond that
  refused quietly.

### 5.7 Other
- **H-33 Shop file corrupt.** → `SafeYaml.load`: copied aside, the shop is frozen ("closed for repairs") and never saved
  over; ops see it in `smppolish shops audit`.
- **H-34 Audit.** → `smppolish shops audit` totals every item kind over all shops; the append-only ledger lets an op
  trace any shop; e2e compares the ledger with the item counts.

## 6. Data

- `plugins/SmpPolish/shops/<id>.yml` per shop (SafeYaml): owner, body (world, x, y, z, type), kind, templates (bytes),
  amount, price, terms revision, listed, paused, stock (54 × bytes), till (54 × bytes), seq, journal (last 8), sales
  counters. Per shop, so a transaction writes a few KB, not every shop.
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

## 9. Owner decisions
1. **Hopper feed-in and crashes (H-12b)**: accept the vanilla-equivalent crash behaviour (recommended), or no hopper feed.
2. **Breaking a shop that holds items**: the agreed rule was "breaking drops stock + till". The plan refuses the break
   until the shop is closed from its menu (everything comes back into your inventory, exact). Drops would be world items
   (anyone nearby can grab them, lava eats them, and a crash can lose or double them). Recommended: refuse + Close shop.
3. **The chest's own screen goes away**: the shop owner manages stock through the shop menu (the body is empty, § 2).
4. **The move event on** (§ 3.4): costs some CPU on every hopper; measured first.
5. **Backup freeze** (H-16): a small change to the backup container (pre/post scripts).
6. Still open from the brainstorm: recipe (sign + gold ingot?), limit (10?), barrels too (yes in this plan), Buy 1 /
   Buy max (yes in this plan), coordinates in /shops (owner's choice per shop?), only chests you placed yourself.
