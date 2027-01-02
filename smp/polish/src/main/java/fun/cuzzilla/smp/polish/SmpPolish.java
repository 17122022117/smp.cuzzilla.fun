package fun.cuzzilla.smp.polish;

import io.papermc.paper.plugin.lifecycle.event.types.LifecycleEvents;
import org.bukkit.Bukkit;
import org.bukkit.command.Command;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.Listener;
import org.bukkit.event.server.ServerLoadEvent;
import org.bukkit.plugin.java.JavaPlugin;

import java.io.File;

/** smp.cuzzilla.fun server polish: branded chat + flair, /stats, milestone broadcasts, TAB placeholders. */
public final class SmpPolish extends JavaPlugin implements Listener {
    private volatile Settings settings;
    private Store store;
    private final Stats stats = new Stats();
    private ChatFormat chat;
    private Milestones milestones;
    private DiscordRelay relay;
    private final fun.cuzzilla.smp.polish.core.Clock clock = fun.cuzzilla.smp.polish.core.Clock.system();
    private final Messenger messenger = new Messenger(this);
    private final Hints hints = new Hints(this);
    private final Quiet quiet = new Quiet(this);            // is this a moment to read something?
    private ActivityNet activity;
    private Elevators elevators;
    private HowTo howTo;                                   // the how-it-works card
    private TestHooks testHooks = new TestHooks(this, false);
    private Afk afk;
    private Friends friends;
    private FriendNet friendNet;
    private FriendFire friendFire;
    private final InputBadges inputs = new InputBadges();
    private final VoiceTags voiceTags = new VoiceTags();
    private Radios radios;
    private Graves graves;
    private SeasonGuard seasonGuard;
    private LagWatch lagWatch;
    private Museum museum;
    private Season0 season0;
    private KitPvp kitpvp;
    private Brawl brawl;
    private TabLines tabLines;
    // --- QoL batch 4 (worker B)
    private Sorting sorting;
    private QolNet qolNet;
    private fun.cuzzilla.smp.polish.core.HandlerLog handlerLog;
    private ContainerAccess containerAccess;
    private InvButtons invButtons;
    private LookNet lookNet;
    private Warps warps;
    private ChunkLoaders loaders;
    private LuckyBlocks lucky;
    private Mailboxes mailboxes;
    private Seats seats;
    private volatile java.util.Set<String> handLight = java.util.Set.of();
    private SignalDrops drops;
    private Finale finale;
    private Fishing fishing;
    private Vault vault;
    private PlacedBlocks placed;
    private Trade trade;
    private ImageMaps images;
    private Guns guns;
    private CarNet carNet;
    private Deathmatch deathmatch;
    private Racing racing;
    private Builds builds;
    private Plots plots;
    private Gunsmith gunsmith;
    private GunBench gunBench;
    private SurvivalCars cars;
    private Counters counters;                             // the counter store + its gate (docs/COUNTERS.md)
    private Fair fair;
    private Airtime airtime;                               // whatever is said to more than one player (docs/AIRTIME.md)
    private CarWorkshop carWorkshop;
    private AttachMenu attachMenu;
    private Grenades grenades;
    private LookInfo lookInfo;
    private ItemChat itemChat;                             // QoL batch 4 (worker A): look-at lines for QolNet
    private Shops shops;
    private Bases bases;
    private Tvs tvs;
    private Herds herds;                                   // animal stacking
    private Combat combat;                                 // 1.8 combat (its item patch is a per-holder view: shops see through it)                                   // chest shops (docs/CHEST-SHOPS-PLAN.md)

    /**
     * Paper builds a table of every block state (its text and its BlockData) the first time anything asks for one, on the
     * main thread: 0.06-0.1 s right after the start, 0.25-0.33 s on a server some minutes old, when the first bullet hit
     * a block. The whole server stood still and the shots of that time were refused as too fast (2026-12-28). So it is
     * asked for here, before anyone is on.
     */
    private void blockStateTable() {
        long t = System.nanoTime();
        org.bukkit.Material.STONE.createBlockData();
        getLogger().info("block state table ready in " + (System.nanoTime() - t) / 1_000_000 + " ms");
    }

    @Override
    public void onEnable() {
        blockStateTable();
        testHooks = new TestHooks(this, TestHooks.fromEnv());
        if (testHooks.active()) getServer().getPluginManager().registerEvents(testHooks, this);
        // teardown helper: a test that died leaves the browser on the death screen; `state respawn <player>`
        testHooks.state("respawn", a -> {
            Player p = Bukkit.getPlayerExact(a);
            boolean dead = p != null && p.isDead();
            if (dead) p.spigot().respawn();
            return java.util.Map.of("respawned", dead);
        });
        testHooks.state("config-reads", a -> a == null || a.isBlank() ? java.util.Map.of("reads", configReads)
                : java.util.Map.of("public", publicConfig().getBoolean(a.strip()), "on", settings.on(a.strip())));   // "<switch>"
        reload();
        getDataFolder().mkdirs(); // holds data.yml only (config is read from the jar)
        store = new Store(new File(getDataFolder(), "data.yml"), getLogger());
        chat = new ChatFormat(this);
        milestones = new Milestones(this);
        relay = new DiscordRelay(this);
        if (store.broken) relay.admin("data.yml: " + store.brokenNote);
        getServer().getPluginManager().registerEvents(relay, this);
        getServer().getPluginManager().registerEvents(quiet, this);
        getServer().getPluginManager().registerEvents(hints, this);
        fair = new Fair(this);
        counters = new Counters(this);
        getServer().getPluginManager().registerEvents(counters, this);
        airtime = new Airtime(this);
        howTo = new HowTo(this, quiet);                        // before the features: they add their cards
        getServer().getPluginManager().registerEvents(howTo, this);
        getServer().getPluginManager().registerEvents(chat, this);
        getServer().getPluginManager().registerEvents(milestones, this);
        getServer().getPluginManager().registerEvents(this, this);
        getServer().getPluginManager().registerEvents(new Crops(this), this);
        getServer().getPluginManager().registerEvents(new Twerk(this), this);
        getServer().getPluginManager().registerEvents(new SeatLine(this), this);
        testHooks.state("input", a -> {                        // <player>: what they play with, as the gateway told us
            org.bukkit.entity.Player p = org.bukkit.Bukkit.getPlayerExact(a.strip());
            String m = p == null ? null : inputs.mode(p);
            return java.util.Map.of("mode", m == null ? "" : m);
        });
        getServer().getPluginManager().registerEvents(new GalleryHint(this), this);
        getServer().getPluginManager().registerEvents(new Anvil(this), this);
        combat = new Combat(this);
        getServer().getPluginManager().registerEvents(combat, this);
        guns = new Guns(this);                                 // guns (docs/GUNS-PLAN.md): on where guns.enabled
        getServer().getPluginManager().registerEvents(guns, this);
        handlerLog = new fun.cuzzilla.smp.polish.core.HandlerLog(getLogger());
        carNet = new CarNet(this);                             // cars (docs/CARS-PLAN.md § Netcode): off unless cars.enabled
        if (carNet.on()) getServer().getPluginManager().registerEvents(carNet, this);
        grenades = new Grenades(this);                         // frag / flash / smoke (no block damage)
        getServer().getPluginManager().registerEvents(grenades, this);
        attachMenu = new AttachMenu(this);
        getServer().getPluginManager().registerEvents(attachMenu, this);
        gunsmith = new Gunsmith(this);                         // the bench menu: parts + survival guns
        getServer().getPluginManager().registerEvents(gunsmith, this);
        gunBench = new GunBench(this);                         // the Gunsmith's Bench block (craftable)
        getServer().getPluginManager().registerEvents(gunBench, this);
        getServer().getPluginManager().registerEvents(new WorldRules(this), this);
        fishing = new Fishing(this);
        getServer().getPluginManager().registerEvents(fishing, this);
        getServer().getPluginManager().registerEvents(new Veinminer(this), this);
        placed = new PlacedBlocks(this);                       // after the veinminer: it reads a mark before it's cleared
        getServer().getPluginManager().registerEvents(placed, this);
        sorting = new Sorting(this);
        getServer().getPluginManager().registerEvents(sorting, this);
        // --- QoL batch 4 (worker B): smp:qol channel + inventory buttons (sort, quick-stack, crafting grid, trash)
        qolNet = new QolNet(this);
        getServer().getPluginManager().registerEvents(qolNet, this);
        containerAccess = new ContainerAccess(this);
        invButtons = new InvButtons(this);                    // (reads the other features lazily, at click time)
        new ClientTweaks(this);                               // client-side movement + click tweaks, switched over smp:qol
        lookNet = new LookNet(this);                          // server lines in the look-at panel (chest peek; A's look info)
        friends = new Friends(this);                          // friends (docs/FRIENDS-BASES-PLAN.md § 1-2)
        getServer().getPluginManager().registerEvents(friends, this);
        friendFire = new FriendFire(this, friends);
        getServer().getPluginManager().registerEvents(friendFire, this);
        friendNet = new FriendNet(this, friends);
        getServer().getPluginManager().registerEvents(friendNet, this);
        if (testHooks().active()) new FriendBot(this);         // e2e: every way to hurt somebody, really done
        new PingNet(this);                                    // ping a spot (key O): a marker for friends nearby
        activity = new ActivityNet(this);                      // typing / chest / book... icons by name tags nearby
        new TypingNet(this, activity);                        // the live line above a head
        activity.live(new LiveNet(this, activity));           // the menu in front of a player, typing arms, "name is typing"
        getServer().getPluginManager().registerEvents(invButtons, this);
        graves = new Graves(this);
        getServer().getPluginManager().registerEvents(graves, this);
        vault = new Vault(this);
        getServer().getPluginManager().registerEvents(vault, this);
        trade = new Trade(this);
        getServer().getPluginManager().registerEvents(trade, this);
        images = new ImageMaps(this);
        getServer().getPluginManager().registerEvents(images, this);
        loaders = new ChunkLoaders(this);
        getServer().getPluginManager().registerEvents(loaders, this);
        mailboxes = new Mailboxes(this);                       // owner 2026-12-21
        shops = new Shops(this);                               // chest shops (docs/CHEST-SHOPS-PLAN.md): recovery runs here, before any join
        getServer().getPluginManager().registerEvents(shops, this);
        getServer().getPluginManager().registerEvents(mailboxes, this);
        bases = new Bases(this);                               // bases (docs/FRIENDS-BASES-PLAN.md § 3-5): reads its file before any join
        tvs = new Tvs(this);                                   // TVs (docs/TV-PLAN.md): off unless tvs.enabled; reads its file before any join
        cars = new SurvivalCars(this, carNet);                 // cars in survival (docs/CARS-PLAN.md § Survival): season worlds only
        if (cars.on()) {
            getServer().getPluginManager().registerEvents(cars, this);
            getServer().getPluginManager().registerEvents(cars.menus(), this);
        } else {
            getServer().getPluginManager().registerEvents(cars.new Off(), this);   // (a car item here is refused with a line)
        }
        if (testHooks().active() && carNet.on()) new CarBot(this, carNet);   // real-server tests: a scripted car client
        carWorkshop = new CarWorkshop(this);                   // the Car Workshop block (refused as an item where cars are off)
        getServer().getPluginManager().registerEvents(carWorkshop, this);
        if (!sideServer()) {                                   // chest shops, the experience (worker B): menus, dialogs, displays
            shopUx = new ShopUx(this, shops);
            getServer().getPluginManager().registerEvents(shopUx, this);
        }
        // mod-style pack (owner 2026-12-10)
        getServer().getPluginManager().registerEvents(new FastLeafDecay(this), this);
        getServer().getPluginManager().registerEvents(new DurabilityWarning(this), this);
        seats = new Seats(this);
        getServer().getPluginManager().registerEvents(seats, this);
        new HorseStats(this);
        elevators = new Elevators(this);
        HangGlider glider = new HangGlider(this);
        getServer().getPluginManager().registerEvents(elevators, this);
        getServer().getPluginManager().registerEvents(glider, this);
        lucky = new LuckyBlocks(this, elevators, glider);                         // owner 2026-12-21: crafted gamble, CS2-case style
        getServer().getPluginManager().registerEvents(lucky, this);
        radios = new Radios(this);
        getServer().getPluginManager().registerEvents(radios, this);
        ArmoredElytra armored = new ArmoredElytra(this);
        getServer().getPluginManager().registerEvents(armored, this);
        // special items on vanilla bases never feed a vanilla recipe or the stonecutter (review MODS-14)
        getServer().getPluginManager().registerEvents(new SpecialItems(this, s -> elevators.isElevatorItem(s) || glider.isGlider(s) || radios.isRadio(s) || armored.isArmored(s) || guns.isGun(s) || guns.isAmmo(s) || gunsmith.isPart(s) || grenades.isGrenade(s)
                || (loaders != null && loaders.isLoaderItem(s)) || lucky.isLuckyItem(s) || gunBench.isBenchItem(s) || carWorkshop.isWorkshopItem(s) || cars.parts().ours(s)
                || (mailboxes != null && mailboxes.isMailboxItem(s)) || (shops != null && shops.isShopSign(s)) || (bases != null && (bases.isBaseItem(s) || bases.items().ours(s))) || tvs.isOurs(s), r -> tvs.items().isRecipe(r)), this);
        new LightOverlay(this);
        getServer().getPluginManager().registerEvents(new DynamicLights(this), this);
        drops = new SignalDrops(this);
        finale = new Finale(this);
        getServer().getPluginManager().registerEvents(finale, this);
        getServer().getPluginManager().registerEvents(drops, this);
        warps = new Warps(this);
        getServer().getPluginManager().registerEvents(warps, this);
        afk = new Afk(this);
        afk.onChange(activity::changed);
        getServer().getPluginManager().registerEvents(afk, this);
        registerQol4Server();
        builds = new Builds(this);                             // save a build from your own plot (docs/PLOTWORLD-PLAN.md): off without plots
        getServer().getPluginManager().registerEvents(builds, this);
        plots = new Plots(this);                               // the plot server (docs/PLOTWORLD-PLAN.md): only with plots.server
        if (plots.active()) {
            getServer().getPluginManager().registerEvents(plots, this);
            getServer().getPluginManager().registerEvents(new PlotGuard(this, plots), this);
        }
        PolishCommands commands = new PolishCommands(this);
        getLifecycleManager().registerEventHandler(LifecycleEvents.COMMANDS, e -> commands.register(e.registrar()));
        addServerLinks();
        TestGuard.start(this);
        getServer().getPluginManager().registerEvents(new TestPlotModes(this), this);   // /gamemode on the test plot
        getServer().getPluginManager().registerEvents(new TestPlotWorlds(this), this);  // plot animals + test nether
        seasonGuard = new SeasonGuard(this);
        getServer().getPluginManager().registerEvents(seasonGuard, this);
        lagWatch = new LagWatch(this, seasonGuard);
        museum = new Museum(this);
        if (!sideServer()) {                                   // penned animals stand together as one (DECISIONS.md)
            herds = new Herds(this);
            getServer().getPluginManager().registerEvents(herds, this);
        }
        season0 = new Season0(this);
        kitpvp = new KitPvp(this);
        deathmatch = new Deathmatch(this);
        brawl = new Brawl(this);                               // (docs/BRAWL-PLAN.md) only with brawl.server
        if (brawl.active()) getServer().getPluginManager().registerEvents(brawl, this);
        new Nudges(this);                                      // what nothing in the world leads to (docs/EXPLAIN-AUDIT.md § 4.3)
        getServer().getPluginManager().registerEvents(deathmatch, this);
        racing = new Racing(this);                             // racing (docs/RACING-PLAN.md): only with race.server
        if (racing.active()) getServer().getPluginManager().registerEvents(racing, this);
        new VoicePositions(this);
        new ViewDistance(this);                               // dynamic view distance per player (owner 12-23)
        new StatsExport(this);
        getServer().getPluginManager().registerEvents(season0, this);
        getServer().getPluginManager().registerEvents(kitpvp, this);
        getServer().getPluginManager().registerEvents(museum, this);
        Bukkit.getOnlinePlayers().forEach(stats::refresh);
        Bukkit.getScheduler().runTaskTimer(this, () -> {
            for (Player p : Bukkit.getOnlinePlayers()) milestones.update(p);
        }, 100, 100);
        Bukkit.getScheduler().runTaskTimer(this, milestones::dailyTick, 200, 1200);
        tabLines = new TabLines(this);
        if (Bukkit.getPluginManager().isPluginEnabled("PlaceholderAPI")) {
            tabLines.start();                                 // the tab list's numbers + network counts (TAB via PAPI)
            new PolishExpansion(this).register();
            getLogger().info("PlaceholderAPI placeholders registered (%smppolish_*%)");
        }
        new Warmup(this);                                      // the first hit and the first death after a start
        testHooks.startTabTap();                              // test mode only: what each client's tab list is sent
    }

    /** QoL batch 4, server group (docs/QOL4-PLAN.md; config `qol4-server:`). */
    private void registerQol4Server() {
        var pm = getServer().getPluginManager();
        pm.registerEvents(new Portals(this), this);             // #2 nether portals link back
        pm.registerEvents(new Slabs(this), this);               // #5 half-slab breaking
        pm.registerEvents(new Pets(this), this);                // #17 pet protection
        pm.registerEvents(new Doors(this), this);               // #18 double doors + knock
        pm.registerEvents(new Ladders(this), this);             // #21 ladders placed downward
        pm.registerEvents(new Frames(this), this);              // #20 invisible item frames (+ /image pictures)
        pm.registerEvents(new DeathRecaps(this), this);         // #16 death recap (after the grave line)
        pm.registerEvents(new Refills(this), this);             // #8 auto-refill hotbar
        lookInfo = new LookInfo(this);                          // #13 + #17 look-at lines (QolNet answers with them)
        lookNet.entityLines = lookInfo::lines;                  // A's animal lines through B's look requests
        itemChat = new ItemChat(this);                          // #15 [item] in chat (+ the card through the bot)
        pm.registerEvents(itemChat, this);
        pm.registerEvents(new Poser(this), this);               // #19 armor stand poser (dialog)
    }

    /** Players whose shader pack lights their own held light (client report via the gateway): DynamicLights skips them. */
    void handLight(java.util.Set<String> names) { this.handLight = java.util.Set.copyOf(names); }
    java.util.Set<String> handLight() { return handLight; }

    @Override
    public void onDisable() {
        if (builds != null) builds.shutdown();
        if (plots != null) plots.shutdown();
        if (shopUx != null) shopUx.shutdown();               // closes shop screens + dialogs (they hold no items)
        if (racing != null) racing.shutdown();               // the distance driven, while the cars are still there
        if (carNet != null) carNet.disable();               // (every standing car is shelved into the registry first)
        if (cars != null) cars.shutdown();
        if (graves != null) graves.shutdown();
        if (seats != null) seats.shutdown();
        if (trade != null) trade.shutdown();                 // before the vault and the mail: offers go home first
        if (vault != null) vault.shutdown();
        if (friends != null) friends.shutdown();
        if (bases != null) bases.shutdown();
        if (tvs != null) tvs.shutdown();
        if (mailboxes != null) mailboxes.shutdown();
        if (herds != null) herds.shutdown();
        if (shops != null) shops.shutdown();             // arriving items back to their hoppers before the final save
        if (lucky != null) lucky.shutdown();
        if (images != null) images.shutdown();
        if (season0 != null) season0.shutdown();
        if (kitpvp != null) kitpvp.shutdown();
        if (brawl != null) brawl.shutdown();
        if (counters != null) counters.shutdown();           // last: closing a feature may still count
        if (store != null) store.save();
    }

    /**
     * Web map privacy (owner: players never on the map): squaremap still lists online players (name, dimension) for
     * its sidebar even with the tracker off, so every player is marked hidden there on join. nginx also answers
     * /map/tiles/players.json with an empty list (defence in depth).
     */
    @EventHandler
    void onJoinHideFromMap(org.bukkit.event.player.PlayerJoinEvent e) {
        if (!settings().on("map.hide-players") || !getServer().getPluginManager().isPluginEnabled("squaremap")) return;
        String name = e.getPlayer().getName();
        Bukkit.getScheduler().runTask(this, () -> Bukkit.dispatchCommand(Bukkit.getConsoleSender(), "squaremap hide " + name));
    }

    /** Season welcome: the first time a player is in a QoL world, one chat line naming what exists (owner rule). */
    @EventHandler
    void onJoinWelcome(org.bukkit.event.player.PlayerJoinEvent e) {
        Player p = e.getPlayer();
        Bukkit.getScheduler().runTaskLater(this, () -> {
            if (p.isOnline() && settings().qol(p.getWorld())) hints.offerChat(p, "welcome", "welcome",
                    net.kyori.adventure.text.minimessage.tag.resolver.Placeholder.unparsed("racing", raceLive() ? ", racing" : ""));
        }, 40);
    }

    /** The deathmatch, the kitpvp arena, the racing server, the plots, Brawl or the Season 0 museum: not the smp itself. */
    boolean sideServer() {
        return settings().on("fps.server") || settings().on("kitpvp.server") || settings().on("race.server") || settings().on("season0.server")
                || settings().on("plots.server") || settings().on("brawl.server");
    }

    /** Racing is open to players (operator env RACE_LIVE, off by default): only then does anything point at it. */
    boolean raceLive() {
        return fun.cuzzilla.smp.polish.core.race.Live.on(System.getenv("RACE_LIVE"));
    }

    /** The plots are open to players (operator env PLOTS_LIVE, off by default): only then does anything point at them. */
    boolean plotsLive() {
        return fun.cuzzilla.smp.polish.core.race.Live.on(System.getenv("PLOTS_LIVE"));
    }

    /** Brawl is open to players (operator env BRAWL_LIVE, off by default). */
    boolean brawlLive() {
        return fun.cuzzilla.smp.polish.core.race.Live.on(System.getenv("BRAWL_LIVE"));
    }

    /** What is open to players of the side servers that opened one by one: {@code live:} and [[...]] marks in the config; and "medals" (race.medals). */
    java.util.Set<String> live() {
        java.util.Set<String> out = new java.util.HashSet<>();
        if (raceLive()) out.add("race");
        if (plotsLive()) out.add("plots");
        if (brawlLive()) out.add("brawl");
        if (settings().merged().getBoolean("race.medals")) out.add("medals");
        if (settings().on("kitpvp.duels.enabled")) out.add("duels");
        return out;
    }

    /** Pause menu → "Server Links…" (vanilla dialog). https only; anything else in the config is refused loudly. */
    private void addServerLinks() {
        // a side server (deathmatch, arena, season 0) puts the way back first: from there the smp was nowhere in the menu
        var lists = new java.util.ArrayList<java.util.Map<?, ?>>();
        if (sideServer()) lists.addAll(publicConfig().getMapList("side-server-links"));
        lists.addAll(fun.cuzzilla.smp.polish.core.race.Live.links(publicConfig().getMapList("server-links"), live()));
        var added = new java.util.ArrayList<java.util.Map<String, String>>();
        var cards = new LinkCards(this);
        testHooks().state("server-links", a -> java.util.Map.of("links", java.util.List.copyOf(added)));
        for (var entry : lists) {
            String label = String.valueOf(entry.get("label"));
            java.net.URI url = java.net.URI.create(String.valueOf(entry.get("url")));
            if (!"https".equals(url.getScheme()) || url.getHost() == null) {
                getLogger().warning("server link refused (https only): " + url);
                continue;
            }
            getServer().getServerLinks().addLink(net.kyori.adventure.text.Component.text(label, Brand.GLOW), url);
            added.add(java.util.Map.of("label", label, "url", url.toString()));
            cards.add(url.toString(), entry);
            getLogger().info("server link: " + label + " -> " + url);
        }
    }

    /**
     * TAB, PlaceholderAPI and LuckPerms declare /tab, /papi and /lp without a command permission, so every player would
     * see them (config: hide-commands). Giving the command objects our admin permission removes them from players'
     * command trees and blocks execution. Console/RCON keep every permission, so ops.sh still works.
     */
    @EventHandler
    void onServerLoad(ServerLoadEvent e) {
        for (String name : publicConfig().getStringList("hide-commands")) {
            Command c = Bukkit.getCommandMap().getCommand(name);
            if (c == null) continue;
            c.setPermission("smppolish.admin");
            getLogger().info("hid /" + name + " from players");
        }
    }

    /** Bukkit's and Paper's own commands a player must not have (the bukkit/paper/spark nodes of `./ops.sh perms`). */
    static final java.util.List<String> SERVER_COMMAND_NODES = java.util.List.of(
            "bukkit.command.version", "bukkit.command.plugins", "bukkit.command.reload", "bukkit.command.timings",
            "bukkit.command.tps", "bukkit.command.paper", "bukkit.command.paper.callback", "paper.command.callback",
            "bukkit.command.mspt", "bukkit.command.restart", "bukkit.command.spark", "spark");

    /**
     * A server without a permission plugin (the arena, the deathmatch, Season 0): /plugins and /version are allowed to
     * everyone by Bukkit's defaults. Those servers only took them out of the tree a player is sent, so they were
     * invisible but ran: `/plugins` listed the plugins, `/version` the Paper build (hard-test phase 2026-12-22). Here
     * each non-op gets the same denials LuckPerms gives the default group on the smp, and the server then answers like
     * for a command that doesn't exist.
     */
    @EventHandler(priority = org.bukkit.event.EventPriority.LOWEST)
    void onJoinDenyServerCommands(org.bukkit.event.player.PlayerJoinEvent e) {
        Player p = e.getPlayer();
        if (getServer().getPluginManager().getPlugin("LuckPerms") != null || p.hasPermission("smppolish.admin")) return;
        org.bukkit.permissions.PermissionAttachment a = p.addAttachment(this);
        for (String node : SERVER_COMMAND_NODES) a.setPermission(node, false);
        p.updateCommands();
    }

    /**
     * Some plugins register commands through their own frameworks (squaremap: cloud), out of reach of the Bukkit
     * command map above. Removing the names from the tree each player receives hides them for every framework;
     * running them stays denied by permissions (ops.sh perms).
     */
    @EventHandler(priority = org.bukkit.event.EventPriority.HIGHEST)
    void onCommandTree(org.bukkit.event.player.PlayerCommandSendEvent e) {
        var hidden = new java.util.HashSet<>(publicConfig().getStringList("hide-commands"));
        e.getCommands().removeIf(c -> {
            int i = c.indexOf(':');
            return hidden.contains(c) || (i >= 0 && hidden.contains(c.substring(i + 1)));
        });
    }

    private int configReads;                               // how often config.yml was parsed (test state config-reads)
    private org.bukkit.configuration.file.YamlConfiguration publicConfig;

    /**
     * The bundled config.yml as the last {@link #reload} read it. Parsing its 170 KB holds the main thread for 16 ms and
     * more, so nothing else parses it (the test plot's timer did, every 5 s). Shared: read only.
     */
    org.bukkit.configuration.file.YamlConfiguration publicConfig() { return publicConfig; }

    /**
     * Straight from the jar (never copied to the plugin folder, so updated defaults always arrive with a new jar).
     * Overrides go in the private file only.
     */
    private org.bukkit.configuration.file.YamlConfiguration readPublicConfig() {
        configReads++;
        try (var in = new java.io.InputStreamReader(getResource("config.yml"), java.nio.charset.StandardCharsets.UTF_8)) {
            return org.bukkit.configuration.file.YamlConfiguration.loadConfiguration(in);
        } catch (java.io.IOException e) {
            throw new java.io.UncheckedIOException(e);
        }
    }

    void reload() {
        publicConfig = readPublicConfig();
        settings = Settings.load(publicConfig, getLogger());
        if (seasonGuard != null) seasonGuard.reload();
        if (lagWatch != null) lagWatch.reload();
        if (racing != null) racing.reloaded();              // the medal times
        if (qolNet != null) qolNet.resendAll();             // QoL batch 4: switches changed, the buttons follow
    }

    Settings settings() { return settings; }
    Store store() { return store; }
    Stats stats() { return stats; }
    ChatFormat chat() { return chat; }
    DiscordRelay relay() { return relay; }
    fun.cuzzilla.smp.polish.core.Clock clock() { return clock; }
    Messenger messenger() { return messenger; }
    Hints hints() { return hints; }
    /** This block belongs to a feature with rules of its own (a shop, a mailbox, a grave...): bases leave it to that. */
    boolean guarded(org.bukkit.block.Block b) {
        return shops != null && shops.guarded(b) || mailboxes != null && mailboxes.guarded(b) || graves != null && graves.guarded(b) || loaders != null && loaders.guarded(b)
                || elevators != null && elevators.guarded(b) || lucky != null && lucky.isLucky(b) || gunBench != null && gunBench.isBench(b)
                || carWorkshop != null && carWorkshop.isWorkshop(b) || drops != null && drops.guarded(b) || tvs != null && tvs.at(b) != null;
    }

    /** ... and lets only its own owner break it: a stranger's mailbox in a base stays theirs to move. */
    boolean keepsItself(org.bukkit.block.Block b) {
        return shops != null && shops.guarded(b) || mailboxes != null && mailboxes.guarded(b) || graves != null && graves.guarded(b);
    }

    /** ... and this is that owner: they dig it up at their own speed, also where a stranger's base came over it later. */
    boolean ownThing(org.bukkit.entity.Player p, org.bukkit.block.Block b) {
        return shops != null && shops.owns(p, b) || mailboxes != null && mailboxes.owns(p, b);
    }

    Quiet quiet() { return quiet; }
    ActivityNet activity() { return activity; }
    /** The how-it-works card: {@code add} one per feature, {@code offer} or {@code first} it once, {@code open} it from a menu. */
    HowTo howTo() { return howTo; }
    TestHooks testHooks() { return testHooks; }
    Guns guns() { return guns; }
    Deathmatch deathmatch() { return deathmatch; }
    Racing racing() { return racing; }
    Builds builds() { return builds; }
    Plots plots() { return plots; }
    Gunsmith gunsmith() { return gunsmith; }
    GunBench gunBench() { return gunBench; }
    SurvivalCars cars() { return cars; }
    CarWorkshop carWorkshop() { return carWorkshop; }
    CarNet carNet() { return carNet; }
    /** Named numbers per player; ask {@link #fair} first. */
    Counters counters() { return counters; }
    Fair fair() { return fair; }
    Airtime airtime() { return airtime; }
    /** Survival guns are on here: the bench, its recipe, ammo recipes. */
    boolean gunsmithOn() { return guns != null && guns.survival(); }
    AttachMenu attachMenu() { return attachMenu; }
    Grenades grenades() { return grenades; }
    Afk afk() { return afk; }
    InputBadges inputs() { return inputs; }
    VoiceTags voiceTags() { return voiceTags; }
    Radios radios() { return radios; }
    ChunkLoaders loaders() { return loaders; }

    LuckyBlocks lucky() { return lucky; }
    Mailboxes mailboxes() { return mailboxes; }
    SignalDrops drops() { return drops; }
    Finale finale() { return finale; }
    Warps warps() { return warps; }
    Fishing fishing() { return fishing; }
    Vault vault() { return vault; }
    Graves graves() { return graves; }
    // --- QoL batch 4 (worker B)
    Sorting sorting() { return sorting; }
    QolNet qolNet() { return qolNet; }

    /** For what throws while a client's message is handled. */
    fun.cuzzilla.smp.polish.core.HandlerLog handlerLog() { return handlerLog; }
    ContainerAccess containerAccess() { return containerAccess; }
    /** Server lines in the look-at panel; A's LookInfo plugs in through {@code lookNet().entityLines}. */
    LookNet lookNet() { return lookNet; }
    PlacedBlocks placed() { return placed; }
    Trade trade() { return trade; }

    /** Saves a player who isn't doing anything right now that the caller knows of (mail arrives, a car is written): they may be trading. */
    void savePlayer(Player p) {
        if (trade != null) trade.fresh(p);
        p.saveData();
    }
    /** Who is friends with whom: {@code areFriends(a, b)}, {@code friendsOf(a)}, {@code onChange(...)}. */
    Friends friends() { return friends; }
    FriendNet friendNet() { return friendNet; }
    FriendFire friendFire() { return friendFire; }
    ImageMaps images() { return images; }
    Museum museum() { return museum; }
    Season0 season0() { return season0; }
    KitPvp kitpvp() { return kitpvp; }
    Brawl brawl() { return brawl; }
    TabLines tabLines() { return tabLines; }
    LookInfo lookInfo() { return lookInfo; }
    ItemChat itemChat() { return itemChat; }
    /** Chest shops: the core API (worker A). B builds on this only. */
    ShopsApi shops() { return shops; }
    /** Bases: whose land it is ({@code baseAt}, {@code allowed}), what happens to it ({@code listen}). */
    Bases bases() { return bases; }
    Tvs tvs() { return tvs; }
    Herds herds() { return herds; }
    /** How many animals this entity stands for (animal stacking): what every animal cap counts. */
    int animals(org.bukkit.entity.Entity e) { return herds == null ? 1 : herds.size(e); }
    Shops shopsCore() { return shops; }
    Combat combat() { return combat; }

    /** Chest shops: what players see and touch (worker B). Null until the core is up (or on a side server). */
    ShopUx shopUx() { return shopUx; }
    private ShopUx shopUx;

    /** A season first of a feature's own ("tv"): said once, kept on the stats page; nothing before the season. */
    void seasonFirst(String id, Player p) {
        if (milestones != null) milestones.shopFirst(id, p);
    }

    void milestonesShop(String id, Player p) {
        if (milestones != null) milestones.shopFirst(id, p);
    }

}
