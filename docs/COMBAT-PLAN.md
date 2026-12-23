# 1.8 combat for smp.cuzzilla.fun (smp + kitpvp + museum)

## Progress
- [x] Plan + decisions (2026-12-09)
- [x] Spike: Paper 26.3 has BLOCKS_ATTACKS / ATTRIBUTE_MODIFIERS / CONSUMABLE components, the ARMOR damage modifier is
      still settable, Paper's knockback event vector is the change (server bytecode). Sword block needs an EMPTY off
      hand (else the off hand's shield/food never gets the click). Vanilla raises no knockback for a 0.0001 rod hit: the
      rod pushes itself.
- [x] core/CombatMath + CombatMathTest (every formula), ConfigTest legacy-combat section
- [x] Combat.java + legacy-combat config + kits + hint/welcome + /help Combat on smp, kitpvp, museum
- [x] Client: SmpCombat (swing-sound + sweep filter via a ClientPacketListener patch, touch/pad hold re-hits every 500 ms, the hit window (was 550 until 2026-12-14))
- [x] e2e: qol/test_combat.py (12 real-server tests), touch + pad hold-repeat tests, sorting test waits for the stamp
- [x] Deploy (2026-12-09, nobody online): `./ops.sh build-polish`, restart smp + kitpvp + museum, production client (no PACKS_DIR) pushed; watchdog all ok
- [x] Wind charges + Wind Burst launch again (owner 12-22 "wind charges barely push players"): Paper names the thrower as
      the source of a wind charge's burst (and the smasher of Wind Burst's), so the bow boost's self-hit rule cancelled
      every self-launch (measured: 6.1 blocks up vanilla, 0 under 1.8). Blasts are now left alone entirely. Pushes on
      OTHER players were never touched (same server vectors both ways; direct hit ~4 back + ~4 up, at the feet ~2.3 back
      + ~1.6 up). e2e `qol/test_wind_charge.py`, `qol/test_kitpvp_mace.py`
- [x] Wind charges throw OTHER players harder (owner 12-23): `wind-charge.push-others: 1.6` (config.yml, not part of
      legacy-combat, every server with smp-polish) multiplies the burst's push on another player (vanilla ~0.62 on a
      direct hit, ~0.70 at the feet → ~1.0-1.1, a self-launch is 1.09), same direction + fall-off. Paper names the thrower
      as the knockback's source, so the burst is matched by the charge's ExplosionPrimeEvent (same tick, same thrower,
      victim within reach). Own launch, Wind Burst, breezes, TNT/creepers, frags: vanilla. e2e `qol/test_wind_charge.py`
      (+ TNT unchanged), `qol/test_kitpvp_mace.py`
- [ ] Owner: try it (PC + phone), tune numbers in legacy-combat (private polish.yml overrides work too)

## Context
The owner wants 1.8-style combat across the whole network: SMP (season + testworld), KitPvP arena, and the Season 0 museum.
It must be balanced and must account for every vanilla system it replaces (shields still matter, Sweeping Edge keeps a job, and so on).
References: OldCombatMechanics (OCM, MPL-2.0, its numbers), legacy-combat-experience (bow boost idea),
sweetkombat (attack-speed approach). This **reverses** DECISIONS.md:339 ("Vanilla 26.3 combat, no 1.8 plugin") and
KITPVP-PLAN.md:5, so both get rewritten.

## Decisions (owner, 2026-12-09, all asked in planning)
| Area | Decision |
|---|---|
| Where | `Combat` module inside smp-polish, with one switch `legacy-combat.enabled` (on all 3 servers) |
| Scope | Everything: PvP and PvE |
| Cooldown | Gone (player base attack speed high). Mace, spear and trident keep their own slow speeds (mace 0.6, trident 1.1, spear vanilla) |
| Hit delay | Exact 1.8: 20-tick invulnerability (already vanilla: assert it, don't change it) |
| Damage | 1.8 table from OCM (swords wood/gold 5, stone 6, copper 6, iron 7, diamond 8, netherite 9; axes 4/4/5/6/6/7/8; pick/shovel/hoe per OCM), trident melee 8, mace base 6, spear untouched |
| Sharpness | 1.25 per level (1.8). Smite, Bane, Impaling, Knockback, Fire Aspect: vanilla (same as 1.8) |
| Crits | 1.5×, also while sprinting |
| Sweep | Plain swords never sweep. Swords with **Sweeping Edge** still sweep (vanilla formula), so the enchant keeps a purpose (mob grinding) |
| Sword block | Hold right-click: **melee only**, damage → (d+1)/2, use-item move speed, knockback still applies, no delay. Arrows and blasts go straight through |
| Shields | Kept and craftable, but their job is now different: **100%** block of projectiles and explosions (front), only **50%** of melee ((d−1)×0.5 blocked), axes still disable them |
| Knockback | Exact 1.8 (OCM): h 0.4, v 0.4, v-cap 0.4, friction 2.0, sprint extra 0.5/0.1. Knockback resistance ignored when a **player** hits a player; still works vs mobs |
| Regen | 1.8: ½ heart every 4 s at food ≥ 18, 3 exhaustion; no saturation burst (`natural_regeneration` off + our own tick) |
| Gapples | Normal: vanilla. Notch: 1.8 effects (Regen V 30 s, Resistance 5 min, Fire Res 5 min, Absorption I 2 min), **not craftable** |
| Potions | Vanilla (unchanged) |
| Armour | **Player vs player only** (owner 2026-12-13; mobs, explosions, mace smash: vanilla): 1.8 flat 4% per point + 0.5% per toughness point, cap 86%. Protection enchants vanilla. Breach lowers armour points by 15%/level before the formula |
| Projectiles | 1.8 rod: a bobber hitting a **player** = tiny hit + 1.8 knockback, no pull (mobs: vanilla pull). **No** ender pearl cooldown. **Bow boosting** (Punch bow self-hit launches you). **1.8 arrow/pearl/snowball trajectory** (OCM `old-projectile-trajectory` + shoot offset) |
| Kept modern | Offhand, totems, elytra, mace smash + wind charges (+ Wind Burst), spear jab/charge. Explosion pushes are vanilla, your own included (the launch), except a player's wind charge on **another** player: x1.6 (`wind-charge.push-others`, owner 2026-12-23) |
| KitPvP kits | Warrior + fishing rod; axe kit's iron axe gets Sharpness I; archer bow gets Punch I; tank, spear unchanged; mace gets Wind Burst I + Density III (owner 2026-12-22); `about` texts updated |
| Touch/pad | Holding Attack (touch) / R trigger (pad) on a mob or player re-hits every 10 ticks; holding on blocks still breaks |
| Sounds | Client mutes `entity.player.attack.{strong,weak,crit,knockback,nodamage}`; sweep sound and particle muted unless the held sword has Sweeping Edge |
| Discovery | One-time hint on first sword swing; a `/help` combat page on all 3 servers; half a line in the first-join welcome (SMP + kitpvp) |

## Implementation

### smp-polish server side (`smp/polish/`)
- **`core/CombatMath.java`** (pure, unit-tested, ≥90% coverage gate): 1.8 damage table lookup, Sharpness bonus,
  crit, armour formula (+ toughness, cap, Breach), sword-block / shield reduction per damage type, 1.8 knockback vector
  (from OCM `old-player-knockback`), regen tick decision (food, interval, exhaustion), rod knockback, bow-boost vector, 1.8
  projectile launch velocity/spread, Notch-apple effect list. All numbers come from config, not constants.
- **`Combat.java`** (listeners, registered in `SmpPolish.onEnable` like the other features, gated by `legacy-combat.enabled`):
  - *Cooldown:* on join/respawn/world change, set the player's base `ATTACK_SPEED` (e.g. 40). Undo it on disable or quit.
  - *Item normalizer:* gives weapons native components so tooltips show the truth, and tags them with PDC `smp:combat=1`:
    `ATTRIBUTE_MODIFIERS` (base-id damage modifier = 1.8 value − 1; **no** speed modifier on swords, axes and tools, so their
    speed line disappears; mace and trident speed modifier = wanted − base). Swords get `BLOCKS_ATTACKS` (melee damage types
    only, base −0.5, factor 0.5, delay 0) and the block use animation. Shields get `BLOCKS_ATTACKS` with
    projectile/explosion factor 1, melee (d−1)×0.5, axe disable kept. Runs on join (whole inventory), item held/swap,
    pickup, craft/smithing/anvil result, creative set-slot, open container (player half), and `PrePlayerAttackEntityEvent`
    as the final guarantee. `enabled: false` → `ItemStack.resetData(...)` on tagged items, which restores vanilla exactly.
  - *Damage:* `EntityDamageByEntityEvent` (melee): Sharpness 1.25/level instead of vanilla, crit while sprinting.
    Armour formula via the damage-modifier path (spike first, see below).
  - *Sweep:* cancel `ENTITY_SWEEP_ATTACK` damage unless the attacker's sword has Sweeping Edge.
  - *Knockback:* `EntityKnockbackByEntityEvent` (Paper) → replace with the CombatMath 1.8 vector. Victims hit by a player
    ignore knockback resistance. Attackers lose sprint after a sprint hit (W-tap matters).
  - *Regen:* game rule `natural_regeneration=false` in every world the plugin manages + a 1-tick-rate scheduler that
    heals on the 1.8 interval through `clock()`. kitpvp's pinned saturation 0 / full food still works.
  - *Gapple:* `PlayerItemConsumeEvent` for enchanted golden apples → replace the effects. The vanilla recipe stays absent.
  - *Projectiles:* `ProjectileHitEvent` on fishing hook vs player → small damage + knockback, cancel the pull.
    `PlayerLaunchProjectileEvent` / `ProjectileLaunchEvent` → 1.8 trajectory. Clear ender pearl cooldown after a throw.
    Bow boost: allow an arrow to hit its shooter after it leaves the hitbox (shooter-hit tolerance), apply Punch velocity.
- **`config.yml`**: new `legacy-combat:` section (not inside the existing `combat:` tag section): enabled, base-attack-speed,
  damage table, sharpness-per-level, crit, sweep, sword-block, shield, knockback, regen, notch-apple, armour, rod,
  pearl-cooldown, bow-boost, projectile-trajectory. `messages:` gets `hint-combat` and a welcome fragment (brand tags only).
  `hints:` gets `combat`.
- **KitPvP** (`config.yml` `kitpvp.kits`): warrior + `fishing_rod`; axe `"iron_axe sharpness:1"`; archer
  `"bow power:2 infinity:1 punch:1"`; `about` texts updated. Kit items still go through the normalizer (unbreakable kept).
- **TestHooks**: `smppolish test combat <id>` dumps a player's attack speed, held item damage, components and regen timer.
  Combat logs `SMPCOMBAT` lines for knockback/regen/block, so e2e can assert them.
- **Spike before building** (30 min, on the test stack): confirm on 26.3 that (1) a `BLOCKS_ATTACKS` sword with a
  partial reduction still shows the block pose in the webcraft client and doesn't stop knockback, (2) the armour damage
  modifier can still be set (deprecated API), otherwise compute the final damage and bypass armour, (3) the tooltip hides the speed
  line when the base-id speed modifier is absent. Adjust the implementation to whatever the spike shows.

### Client (`client/`)
- `SmpTouch.java` (holdClick on `keyAttack`) and `SmpGamepad.java:181`: while held and the crosshair hits an entity,
  re-click every 10 ticks. Blocks keep hold-to-break.
- Sound/particle filter in the overlay (where SmpLock or the sound hook lives; port263 classes need a static hook field set at boot):
  drop `entity.player.attack.*` (strong, weak, crit, knockback, nodamage). Sweep sound and particle only when the main
  hand has Sweeping Edge.
- Rebuild with `client/build.sh`, then `./ops.sh push-client`.

### Help, docs, deploy
- `smp/config/help.yml`, `kitpvp/config/help.yml`, `museum/config/help.yml`: a "combat" page.
- DECISIONS.md: replace line 339 and add a `## 1.8 combat (2026-12-09, owner)` section with the table above. KITPVP-PLAN.md:5 updated.
  STATUS.md: NEXT SESSION updated. New `docs/COMBAT-PLAN.md` (this plan, checkbox list). CLAUDE.md: link it.
- No new commands (nothing to hide). Deploy: `./ops.sh build-polish`, then restart smp, kitpvp and museum.

## Verification
- `cd smp/polish && JAVA_HOME=/usr/lib/jvm/java-25-openjdk ./gradlew check`: CombatMathTest (every table value,
  Sharpness I–V, crit, armour leather→netherite with and without toughness/Breach and the cap, block/shield by damage type, knockback
  vectors incl. sprint and resistance, regen intervals, rod and bow-boost vectors). ConfigTest: the legacy-combat config is valid,
  kit items are real, the new messages use brand tags.
- New e2e `client/test/qol/test_combat.py` (QolStack, two real browser players): fast hits each land after 10 ticks
  (no cooldown); an iron sword does 7 on an unarmoured target; a sprint hit knocks further; a sword-blocking victim takes (d+1)/2 from
  melee but full arrow damage; a shield blocks an arrow fully and half a melee hit; plain-sword swings don't sweep and Sweeping Edge ones
  do; regen ticks ½ heart / 4 s via clock jumps; the Notch apple's effects; a rod hit knocks back without a pull; pearl spam is
  allowed; `enabled: false` → items reset to vanilla. Extend `test_kitpvp.py` for the new kit items.
- Client: lockdown and touch e2e for hold-repeat (attack count over 1 s held on a mob ≈ 2) and for the attack sounds being filtered.
- `tools/test-all.sh`, then `--slow` before deploy. Then a live check on the testworld and kitpvp with the owner (phone + PC).
