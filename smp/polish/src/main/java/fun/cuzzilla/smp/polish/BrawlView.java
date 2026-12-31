package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.brawl.Arenas;
import fun.cuzzilla.smp.polish.core.brawl.Drops;
import fun.cuzzilla.smp.polish.core.brawl.Effect;
import fun.cuzzilla.smp.polish.core.brawl.Fighter;
import fun.cuzzilla.smp.polish.core.brawl.Match;
import fun.cuzzilla.smp.polish.core.brawl.Match.Seat;
import fun.cuzzilla.smp.polish.core.brawl.Match.State;
import fun.cuzzilla.smp.polish.core.brawl.Portraits;
import fun.cuzzilla.smp.polish.core.brawl.Ticker;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.event.player.PlayerClientLoadedWorldEvent;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.bossbar.BossBar;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import net.kyori.adventure.text.format.NamedTextColor;
import net.kyori.adventure.text.format.ShadowColor;
import net.kyori.adventure.text.format.TextDecoration;
import net.kyori.adventure.text.minimessage.tag.resolver.Placeholder;
import net.kyori.adventure.text.minimessage.tag.resolver.TagResolver;
import net.kyori.adventure.title.Title;
import org.bukkit.Bukkit;
import org.bukkit.Material;
import org.bukkit.Sound;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.block.Action;
import org.bukkit.event.entity.EntityPickupItemEvent;
import org.bukkit.event.inventory.InventoryClickEvent;
import org.bukkit.event.inventory.InventoryDragEvent;
import org.bukkit.event.player.PlayerInteractEvent;
import org.bukkit.event.player.PlayerToggleSneakEvent;
import org.bukkit.inventory.Inventory;
import org.bukkit.inventory.InventoryHolder;
import org.bukkit.inventory.ItemStack;
import org.bukkit.persistence.PersistentDataType;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.concurrent.ConcurrentHashMap;

/**
 * What a player on the Brawl server sees and hears beyond the chat lines: the bar that counts to the start, the sidebar
 * (what to do next, what a fighter can do, everybody's lives), titles and sounds, the things in the hotbar that save a walk
 * or a command, the first line about every item. Called by {@link Brawl}; it looks at the match and never decides
 * anything: a click here says the same to {@link Match} as a plate or a command does.
 */
final class BrawlView implements Listener {
    /** The things in the hotbar, by what they do. */
    enum Tool {
        AGAIN(Material.CLOCK, 0), FIGHTERS(Material.NETHER_STAR, 0), CHANGE(Material.NETHER_STAR, 8), LEAVE(Material.OAK_DOOR, 8);

        final Material look;
        final int slot;

        Tool(Material look, int slot) {
            this.look = look;
            this.slot = slot;
        }
    }

    private static final class Menu implements InventoryHolder {
        Inventory inv;

        @Override
        public Inventory getInventory() {
            return inv;
        }
    }

    private static final ClickCallback.Options ONCE = ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(10)).build();
    /** Closer to the portraits than this, one of them is looked at and the others are out of the panel's way. */
    private static final double CARD_FROM_X = -2.5;
    /** The sidebar has no shadow of its own, and over the sky (most of these arenas) red and blue were as bright as its ground. */
    private static final ShadowColor SHADOW = ShadowColor.shadowColor(0xE0101010);
    private static final net.kyori.adventure.text.format.TextColor DEEP_BLUE = net.kyori.adventure.text.format.TextColor.color(0x3050FF);
    private static final int LIVES = Match.Rules.DEFAULT.lives();

    private final SmpPolish plugin;
    private final Brawl brawl;
    private final Map<UUID, Integer> safeFor = new HashMap<>();             // ticks nobody can hurt them, counted down on the action bar
    private static final Map<UUID, String> TAGS = new ConcurrentHashMap<>();        // (TAB asks from its own thread)
    private final Map<UUID, Fighter> lookedAt = new HashMap<>();
    private final Map<UUID, List<Component>> shown = new HashMap<>();
    private final Map<UUID, BossBar> bars = new HashMap<>();
    /** What Match says that stands in a title or at the top of the screen: in the chat it would run into the hearts and the line above them. */
    static final java.util.Set<String> SHOWN_ABOVE = java.util.Set.of("start-in", "fight", "out");
    /** Who knocked whom off, one after the other at the top of the screen. */
    private final Ticker<java.util.function.Function<Player, Component>> news = new Ticker<>(80, 30, 4);
    private final java.util.Set<UUID> asked = new java.util.HashSet<>();   // whether to play the next one: it may still be on their screen
    private long longest = 1;                                               // of the wait that is on, for the bar's length
    private UUID knocker;                                                   // of the fall that is being told next
    private int ticks;

    BrawlView(SmpPolish plugin, Brawl brawl) {
        this.plugin = plugin;
        this.brawl = brawl;
        plugin.qolNet().addFeatures(p -> QolNet.F_NO_MAP | QolNet.F_NEAR_NAMES);           // (made on the Brawl server only)
        plugin.testHooks().state("brawl-leave", a -> {              // (the console can't: `execute as` knows vanilla's commands only)
            Player p = Bukkit.getPlayerExact(a.trim());
            if (p != null && brawl.match() != null) {
                brawl.match().leave(p.getUniqueId());
                brawl.carryOut();
            }
            return Map.of();
        });
        plugin.testHooks().state("brawl-view", a -> {
            Player p = Bukkit.getPlayerExact(a.trim());
            if (p == null) return Map.of();
            BossBar bar = bars.get(p.getUniqueId());
            return Map.of("sidebar", shown.getOrDefault(p.getUniqueId(), List.of()).stream().map(BrawlView::plain).toList(),
                    "tool", tool(p) == null ? "" : tool(p).name(), "tag", tag(p.getUniqueId()), "glowing", p.isGlowing(),
                    "bar", bar == null ? "" : plain(bar.name()),
                    "lives", shown.getOrDefault(p.getUniqueId(), List.of()).stream().mapToInt(BrawlView::hearts).sum());
        });
    }

    /** The hearts in a row that still beat (the lost ones are grey). */
    private static int hearts(Component c) {
        int n = c instanceof net.kyori.adventure.text.TextComponent t && !NamedTextColor.DARK_GRAY.equals(t.color()) ? (int) t.content().chars().filter(x -> x == '❤').count() : 0;
        for (Component k : c.children()) n += hearts(k);
        return n;
    }

    private static String plain(Component c) {
        return net.kyori.adventure.text.serializer.plain.PlainTextComponentSerializer.plainText().serialize(c);
    }

    // ------------------------------------------------------------------ texts

    private Component text(Player p, String key, TagResolver... v) {
        Component c = plugin.messenger().render(plugin.messenger().keyFor(p, "brawl-" + key), Messenger.Channel.ACTIONBAR, v);
        return c == null ? Component.text(key) : c;
    }

    private static TagResolver n(long n) {
        return Placeholder.unparsed("n", Long.toString(n));
    }

    private TagResolver fighter(Fighter f) {
        return Placeholder.unparsed("fighter", brawl.gear.text("fighters", f.id()));
    }

    private TagResolver arena() {
        return Placeholder.unparsed("arena", brawl.gear.text("arenas", Arenas.ALL.get(Math.max(0, brawl.match().arena())).id()));
    }

    private static String name(UUID who) {
        return java.util.Objects.requireNonNullElse(Bukkit.getOfflinePlayer(who).getName(), "?");
    }

    private static TagResolver person(String slot, UUID who, int colour) {
        return Placeholder.component(slot, Component.text(name(who), Brawl.COLOURS[colour]).decorate(TextDecoration.BOLD));
    }

    /** The same in the line at the top: it has no panel behind it, and P3's light blue is the sky's own colour there. */
    private static TagResolver above(String slot, UUID who, int colour) {
        return Placeholder.component(slot, Component.text(name(who), colour == 3 ? DEEP_BLUE : Brawl.COLOURS[colour]).decorate(TextDecoration.BOLD));
    }

    private static TagResolver number(int colour) {
        return Placeholder.component("number", Component.text("P" + colour, Brawl.COLOURS[colour]).decorate(TextDecoration.BOLD));
    }

    /** The three lines about a fighter ({@code brawl.about}). */
    List<Component> about(Fighter f) {
        return plugin.settings().merged().getStringList("brawl.about." + f.id()).stream()
                .map(l -> (Component) Component.text(l, Brand.TEXT).decoration(TextDecoration.ITALIC, false)).toList();
    }

    /** What stands before the name over somebody's head and colours it (TAB, %smppolish_tag%). */
    static String tag(UUID who) {
        return TAGS.getOrDefault(who, "");
    }

    private static void title(Player p, Component big, Component small, int millis) {
        p.showTitle(Title.title(big, small, Title.Times.times(Duration.ZERO, Duration.ofMillis(millis), Duration.ofMillis(250))));
    }

    private static void sound(Player p, Sound s, float volume, float pitch) {
        p.playSound(p.getLocation(), s, org.bukkit.SoundCategory.MASTER, volume, pitch);
    }

    private static void everybody(java.util.function.Consumer<Player> what) {
        for (Player p : Bukkit.getOnlinePlayers()) what.accept(p);
    }

    // ------------------------------------------------------------------ coming in

    /** The whole welcome once, ever; later one line. Once their screen shows the world. */
    @EventHandler(priority = EventPriority.MONITOR)
    void onLoaded(PlayerClientLoadedWorldEvent e) {
        Player p = e.getPlayer();
        Seat s = seat(p);
        if (s == null) return;
        plugin.messenger().send(p, plugin.hints().firstTime(p, "brawl-welcome") ? "brawl-welcome" : "brawl-welcome-short", Messenger.Channel.CHAT);
        if (s.state() == State.LOBBY) title(p, text(p, "title-lobby"), text(p, "title-lobby-how"), 4000);
        else if (s.state() == State.WATCH) askToPlay(p);
    }

    /** Left the server. */
    void gone(Player p) {
        UUID id = p.getUniqueId();
        safeFor.remove(id);
        TAGS.remove(id);
        lookedAt.remove(id);
        shown.remove(id);
        bars.remove(id);
        asked.remove(id);
        p.setGlowing(false);
    }

    private Seat seat(Player p) {
        return brawl.match() == null ? null : brawl.match().seat(p.getUniqueId());
    }

    /** A watcher has no hotbar (spectator mode), so whether they want to play next is asked, once a round. */
    private void askToPlay(Player p) {
        UUID id = p.getUniqueId();
        if (seat(p) == null || seat(p).state() != State.WATCH || brawl.match().wantsIn(id)) return;
        ActionButton yes = ActionButton.builder(text(p, "ask-yes")).tooltip(text(p, "ask-yes-how")).width(200).action(DialogAction.customClick((view, who) -> {
            if (!(who instanceof Player x) || !x.getUniqueId().equals(id)) return;
            asked.remove(id);
            brawl.match().wantIn(id, true);
            brawl.carryOut();
        }, ONCE)).build();
        ActionButton no = ActionButton.builder(text(p, "ask-no")).width(200).build();
        DialogBase base = DialogBase.builder(text(p, "ask-title")).canCloseWithEscape(true).pause(false)
                .afterAction(DialogBase.DialogAfterAction.CLOSE).build();        // (no text lines: Tab would stop at each before the first button)
        asked.add(id);
        p.showDialog(Dialog.create(f -> f.empty().base(base).type(DialogType.multiAction(List.of(yes, no), null, 1))));
        plugin.testHooks().log("SMPBRAWL", Map.of("event", "ask", "player", p.getName()));
    }

    // ------------------------------------------------------------------ what just happened

    /** Something Match decided was just carried out (lines, moves, lamps, the start and the end ...). */
    void did(Effect e) {
        switch (e) {
            case Effect.Say s -> said(s);
            case Effect.Tell t -> {
                Player p = Bukkit.getPlayer(t.to());
                if (p != null && t.key().equals("watch")) Bukkit.getScheduler().runTaskLater(plugin, () -> { if (p.isOnline()) askToPlay(p); }, 20);
            }
            case Effect.Count c -> counted(c);
            case Effect.Protect pr -> {
                Player p = Bukkit.getPlayer(pr.who());
                if (p == null) break;
                safeFor.put(pr.who(), pr.ticks());
                p.setGlowing(true);
            }
            case Effect.Undress u -> {
                Player p = Bukkit.getPlayer(u.who());
                safeFor.remove(u.who());
                if (p != null) p.setGlowing(false);
            }
            case Effect.Move m -> {
                Player p = Bukkit.getPlayer(m.who());
                Seat s = p == null ? null : seat(p);
                if (s != null && m.place() == Effect.Place.PODIUM && s.fighter() != null)
                    title(p, text(p, "title-podium", arena()), brawl.match().practice() ? text(p, "title-practice")
                            : text(p, "title-podium-you", number(s.colour()), fighter(s.fighter())), 4500);
            }
            default -> { }
        }
    }

    private void said(Effect.Say s) {
        String how = brawl.match().practice() ? "title-practice" : "title-how";
        switch (s.key()) {
            case "start-in" -> everybody(p -> {
                title(p, text(p, "title-count", n(s.n())), text(p, how), 1100);
                sound(p, Sound.BLOCK_NOTE_BLOCK_HAT, 1, 1);
            });
            case "fight" -> everybody(p -> {
                title(p, text(p, "title-fight"), text(p, how), 1100);
                sound(p, Sound.BLOCK_NOTE_BLOCK_PLING, 1, 1.4f);
            });
            case "out" -> {
                news.add(x -> text(x, "out", above("player", s.who(), s.n())));
                Player p = Bukkit.getPlayer(s.who());
                if (p == null) break;
                title(p, text(p, "title-out"), text(p, "title-out-how"), 2500);
                sound(p, Sound.BLOCK_BEACON_DEACTIVATE, 1, 1);
            }
            case "winner" -> everybody(p -> {
                title(p, text(p, "title-winner", person("player", s.who(), s.n())),
                        text(p, p.getUniqueId().equals(s.who()) ? "title-winner-you" : "title-winner-how"), 3500);
                sound(p, Sound.UI_TOAST_CHALLENGE_COMPLETE, 0.8f, 1);
            });
            case "draw" -> everybody(p -> title(p, text(p, "title-draw"), text(p, "title-draw-how"), 3500));
            default -> { }
        }
    }

    /** A fall, and who caused it: Match counts the one who did it right before the one who fell. */
    private void counted(Effect.Count c) {
        if (c.what() == Effect.What.KNOCKED_OFF) {
            knocker = c.who();
            return;
        }
        if (c.what() != Effect.What.FALL) return;
        UUID by = knocker;
        knocker = null;
        Seat fell = brawl.match().seat(c.who()), did = by == null ? null : brawl.match().seat(by);
        if (fell == null || did == null && fell.lives() <= 0) return;       // ("is out of the game!" says the last one)
        String key = (did == null ? "fell" : "knocked") + (fell.lives() == 1 ? "-one" : fell.lives() <= 0 ? "-last" : "");
        TagResolver[] v = {did == null ? TagResolver.empty() : above("player", by, did.colour()), above("victim", c.who(), fell.colour()), n(fell.lives())};
        news.add(p -> text(p, key, v));
        Player killer = by == null ? null : Bukkit.getPlayer(by);
        if (killer != null) sound(killer, Sound.ENTITY_EXPERIENCE_ORB_PICKUP, 1, 1);
    }

    /** This fighter's kit was just put on. */
    void dressed(Player p, Fighter f) {
        Seat s = seat(p);
        if (s == null || s.state() != State.READY) return;
        List<Component> about = about(f);
        title(p, text(p, "title-fighter", fighter(f)), about.isEmpty() ? Component.empty() : about.getFirst(), 2500);
        sound(p, Sound.ITEM_ARMOR_EQUIP_LEATHER, 1, 1);
    }

    // ------------------------------------------------------------------ every tick

    /** Every tick, after everything else. */
    void tick() {
        ticks++;
        if (brawl.match().phase() == Match.Phase.FIGHT || brawl.match().phase() == Match.Phase.RESULT) news.tick();
        else news.clear();
        if (brawl.match().startsIn() < 0) longest = 1;
        else longest = Math.max(longest, brawl.match().startsIn());
        for (Player p : Bukkit.getOnlinePlayers()) {
            Seat s = seat(p);
            if (s == null) continue;
            if (s.state() == State.COLOUR) lookedAt.put(p.getUniqueId(), Portraits.at(p.getLocation().getX(), p.getLocation().getZ(), p.getLocation().getYaw()));
            waiting(p, s);
            bar(p, s);
            if (s.state() != State.WATCH && asked.remove(p.getUniqueId())) p.closeDialog();       // the fight is over: they can walk again
            if ((ticks + p.getEntityId()) % 5 != 0) continue;
            TAGS.put(p.getUniqueId(), s.colour() == 0 ? "" : List.of("", "&c", "&a", "&#8FB4FF", "&e").get(s.colour()) + "P" + s.colour() + " ");
            tools(p);
            sidebar(p, s);
            if (s.state() == State.READY) buttonName(p);
        }
    }

    /** The signs over the arenas' buttons are small from where you arrive: the one you look at is named, before you press it. */
    private void buttonName(Player p) {
        var b = p.getTargetBlockExact(9);
        int a = b == null ? -2 : Arenas.button(b.getX(), b.getY(), b.getZ());
        if (a == -2 && b != null) a = Arenas.button(b.getX() + 1, b.getY(), b.getZ());         // the wall behind it counts too
        if (a > -2 && !plugin.hints().holdsActionBar(p)) plugin.messenger().send(p, a < 0 ? "brawl-button-random" : "brawl-button", Messenger.Channel.ACTIONBAR,
                Placeholder.unparsed("arena", a < 0 ? "" : brawl.gear.text("arenas", Arenas.ALL.get(a).id())));
    }

    /**
     * The start, counted on a bar at the top: how long still, and what this player has to do for it, or who is missing.
     * The time can jump (somebody picked a colour: they get time for a fighter), so it is read anew every tick.
     */
    private void bar(Player p, Seat s) {
        UUID id = p.getUniqueId();
        long left = brawl.match().startsIn();
        BossBar bar = bars.get(id);
        if (left < 0) {
            // for whoever fights or watches, also somebody who came just now; not for who went to the lobby
            boolean there = switch (s.state()) {
                case FIGHT, DOWN, OUT, WATCH -> true;
                default -> false;
            };
            var line = there ? news.now() : null;
            if (line == null) {
                if (bar != null) p.hideBossBar(bars.remove(id));
                return;
            }
            Component says = line.apply(p);
            if (bar == null) {
                bars.put(id, bar = BossBar.bossBar(says, news.part(), BossBar.Color.WHITE, BossBar.Overlay.PROGRESS));
                p.showBossBar(bar);
            }
            bar.name(says);
            bar.color(BossBar.Color.WHITE);
            bar.progress(news.part());
            return;
        }
        long sec = (left + 19) / 20;
        List<UUID> missing = brawl.match().waitingFor();
        boolean me = missing.contains(id);
        Component says = s.state() == State.COLOUR ? text(p, "bar-fighter", n(sec)) : s.state() == State.LOBBY ? text(p, "bar-colour", n(sec))
                : missing.isEmpty() ? text(p, "bar-start", n(sec), arena())
                : missing.size() == 1 ? text(p, "bar-waiting", n(sec), Placeholder.unparsed("player", name(missing.getFirst())))
                : text(p, "bar-waiting-many", n(sec), Placeholder.unparsed("count", Integer.toString(missing.size())));
        float part = Math.clamp((float) left / longest, 0, 1);
        BossBar.Color colour = me && sec <= 10 ? BossBar.Color.RED : BossBar.Color.GREEN;
        if (bar == null) {
            bar = BossBar.bossBar(says, part, colour, BossBar.Overlay.PROGRESS);
            bars.put(id, bar);
            p.showBossBar(bar);
            return;
        }
        if (!bar.name().equals(says)) {
            bar.name(says);
            if (sec <= 5 && sec > 0 && left % 20 == 0) sound(p, Sound.BLOCK_NOTE_BLOCK_HAT, 0.6f, 1);
        }
        bar.color(colour);
        if (left % 4 == 0) bar.progress(part);
    }

    /** The action bar counts what has to be waited for: down and back in, and how long nobody can hurt you. */
    private void waiting(Player p, Seat s) {
        UUID id = p.getUniqueId();
        if (s.state() == State.DOWN) {
            long left = brawl.match().left(id);
            if (left > 0 && (left % 20 == 0 || left == Match.Rules.DEFAULT.downTicks() - 1))
                plugin.messenger().send(p, brawl.match().practice() ? "brawl-down-practice" : s.lives() == 1 ? "brawl-down-one" : "brawl-down",
                        Messenger.Channel.ACTIONBAR, n((left + 19) / 20), Placeholder.unparsed("lives", Integer.toString(s.lives())));
            return;
        }
        Integer safe = safeFor.get(id);
        if (safe == null) return;
        if (safe <= 0 || s.state() != State.FIGHT) {
            safeFor.remove(id);
            p.setGlowing(false);
            if (s.state() == State.FIGHT) plugin.messenger().send(p, "brawl-safe-over", Messenger.Channel.ACTIONBAR);
            return;
        }
        if (safe % 20 == 0) plugin.messenger().send(p, "brawl-safe", Messenger.Channel.ACTIONBAR, n(safe / 20));
        safeFor.put(id, safe - 1);
    }

    // ------------------------------------------------------------------ the sidebar

    private void sidebar(Player p, Seat s) {
        Match m = brawl.match();
        List<Component> rows = new ArrayList<>();
        Component title;
        boolean round = m.phase() == Match.Phase.PODIUM || m.phase() == Match.Phase.FIGHT || m.phase() == Match.Phase.RESULT;
        if (s.state() == State.COLOUR) {
            // Only in front of a portrait: from where you arrive the panel would cover the last two of the row.
            Fighter f = p.getLocation().getX() < CARD_FROM_X ? lookedAt.get(p.getUniqueId()) : null;
            if (f == null) {
                if (shown.remove(p.getUniqueId()) != null) RaceHud.clearSidebar(p);
                if ((ticks + p.getEntityId()) % 20 < 5 && !plugin.hints().holdsActionBar(p)) plugin.messenger().send(p, "brawl-pick", Messenger.Channel.ACTIONBAR);
                return;
            }
            title = text(p, "side-fighter", fighter(f));
            rows.addAll(about(f));
            rows.add(Component.empty());
            rows.add(text(p, "side-pick"));
            rows.add(text(p, "side-pick-menu"));
        } else if (s.state() == State.READY) {
            title = text(p, "side-fighter", fighter(s.fighter()));
            rows.addAll(about(s.fighter()));
            rows.add(Component.empty());
            rows.add(m.phase() == Match.Phase.GATHER ? text(p, "side-starting", arena()) : text(p, "side-arena"));
            rows.add(text(p, "side-change"));
        } else if (round && !(m.practice() && s.state() == State.LOBBY)) {
            title = text(p, "side-round", arena());
            if (m.practice()) rows.add(text(p, "side-practice"));
            else for (int c = 1; c <= Match.COLOURS; c++) livesRow(p, c, rows);
            if (s.state() == State.OUT || s.state() == State.WATCH) {
                rows.add(Component.empty());
                rows.add(text(p, m.wantsIn(p.getUniqueId()) ? "side-in-line" : "side-watching"));
            }
        } else {
            title = text(p, "side-lobby");
            rows.add(text(p, m.canAgain(p.getUniqueId()) ? "side-again" : "side-colour"));
            rows.add(Component.empty());
            for (int c = 1; c <= Match.COLOURS; c++) {
                UUID has = m.holder(c), kept = has == null ? m.keptFor(c) : null;
                rows.add(has != null ? text(p, "side-has", number(c), person("player", has, c))
                        : kept != null ? text(p, "side-kept", number(c), person("player", kept, c)) : text(p, "side-free", number(c)));
            }
        }
        List<Component> all = new ArrayList<>(rows);
        all.addFirst(title);
        if (all.equals(shown.put(p.getUniqueId(), all))) return;
        List<RaceHud.Row> lines = new ArrayList<>();
        for (Component r : rows) lines.add(new RaceHud.Row(r.shadowColor(SHADOW), plain(r).isEmpty() ? 1 : 0));      // a phone drops the empty ones first
        RaceHud.sidebar(p, title.shadowColor(SHADOW), lines);
    }

    private void livesRow(Player p, int colour, List<Component> rows) {
        for (Seat o : brawl.match().seats()) {
            if (o.colour() != colour || o.fighter() == null) continue;
            int lives = Math.max(0, o.lives());
            Component hearts = Component.text("❤".repeat(lives), Brawl.COLOURS[colour]).append(Component.text("❤".repeat(Math.max(0, LIVES - lives)), NamedTextColor.DARK_GRAY));
            rows.add(text(p, o.state() == State.AWAY ? "side-away" : "side-lives", person("player", o.id(), colour), Placeholder.component("hearts", hearts)));
        }
    }

    // ------------------------------------------------------------------ the things in the hotbar

    /** Which one this player should have now, or null. */
    private Tool tool(Player p) {
        Seat s = seat(p);
        if (s == null) return null;
        return switch (s.state()) {
            case LOBBY -> brawl.match().canAgain(p.getUniqueId()) ? Tool.AGAIN : null;
            case COLOUR -> Tool.FIGHTERS;
            case READY -> Tool.CHANGE;
            case FIGHT -> brawl.match().practice() ? Tool.LEAVE : null;
            default -> null;
        };
    }

    private Tool toolOf(ItemStack it) {
        String v = it == null || it.isEmpty() ? null : it.getPersistentDataContainer().get(brawl.gear.kitKey, PersistentDataType.STRING);
        return v == null || !v.startsWith("tool-") ? null : Tool.valueOf(v.substring(5));
    }

    private void tools(Player p) {
        if (p.getGameMode() == org.bukkit.GameMode.CREATIVE) return;                  // an op at work
        Tool want = tool(p);
        boolean has = toolOf(p.getItemOnCursor()) != null;
        for (int i = 0; i < p.getInventory().getSize(); i++) {
            Tool t = toolOf(p.getInventory().getItem(i));
            if (t == null) continue;
            if (t == want && !has) has = true;
            else p.getInventory().setItem(i, null);
        }
        if (want == null || has) return;
        ItemStack it = new ItemStack(want.look);
        it.editMeta(m -> {
            m.displayName(text(p, "tool-" + want.name().toLowerCase(java.util.Locale.ROOT)).decoration(TextDecoration.ITALIC, false));
            m.getPersistentDataContainer().set(brawl.gear.kitKey, PersistentDataType.STRING, "tool-" + want.name());
        });
        p.getInventory().setItem(want.slot, it);
        if (want.slot == 0) p.getInventory().setHeldItemSlot(0);                      // in the hand: its name shows, one click is enough
    }

    @EventHandler(priority = EventPriority.LOW)
    void onUse(PlayerInteractEvent e) {
        Tool t = toolOf(e.getItem());
        if (t == null || e.getAction() == Action.PHYSICAL) return;
        var b = e.getClickedBlock();
        if (b != null && Arenas.button(b.getX(), b.getY(), b.getZ()) > -2) return;    // the button it is, whatever is in the hand
        e.setCancelled(true);
        Player p = e.getPlayer();
        if (tool(p) != t) return;
        switch (t) {
            case FIGHTERS, CHANGE -> openMenu(p);
            case AGAIN -> {
                brawl.match().again(p.getUniqueId());
                brawl.carryOut();
            }
            case LEAVE -> {
                brawl.match().leave(p.getUniqueId());
                brawl.carryOut();
            }
        }
    }

    /** All eight, with what they can do. The second way to choose: the plates stay. */
    void openMenu(Player p) {
        Menu m = new Menu();
        m.inv = Bukkit.createInventory(m, 9, text(p, "menu-title"));
        for (Fighter f : Fighter.values()) {
            ItemStack it = brawl.gear.mask(f);
            it.editMeta(meta -> {
                meta.setUnbreakable(false);
                meta.lore(about(f));
            });
            m.inv.setItem(f.ordinal(), it);
        }
        p.openInventory(m.inv);
        plugin.testHooks().log("SMPBRAWL", Map.of("event", "menu", "player", p.getName()));
    }

    @EventHandler(priority = EventPriority.LOW)
    void onClick(InventoryClickEvent e) {
        if (!(e.getInventory().getHolder() instanceof Menu)) return;
        e.setCancelled(true);
        if (e.getClickedInventory() != e.getInventory() || !(e.getWhoClicked() instanceof Player p) || e.getSlot() < 0 || e.getSlot() >= Fighter.values().length) return;
        Fighter f = Fighter.values()[e.getSlot()];
        Bukkit.getScheduler().runTask(plugin, () -> {
            p.closeInventory();
            brawl.match().fighter(p.getUniqueId(), f);
            brawl.carryOut();
        });
    }

    @EventHandler
    void onDrag(InventoryDragEvent e) {
        if (e.getInventory().getHolder() instanceof Menu) e.setCancelled(true);
    }

    // ------------------------------------------------------------------ in the fight

    /**
     * Sneaking is allowed and hides nobody: the others aren't told about it, so the name stays as it is (and so does the
     * height, as in 1.4.7). It still keeps the one who sneaks from walking off an edge: that part is the client's own.
     */
    @EventHandler(ignoreCancelled = true)
    void onSneak(PlayerToggleSneakEvent e) {
        Seat s = seat(e.getPlayer());
        if (e.isSneaking() && s != null && s.state() == State.FIGHT) e.setCancelled(true);
    }

    /** What the thing they just picked up does: a line, the first time ever. */
    @EventHandler(priority = EventPriority.MONITOR, ignoreCancelled = true)
    void onPickup(EntityPickupItemEvent e) {
        if (!(e.getEntity() instanceof Player p)) return;
        Drops d = brawl.gear.drop(e.getItem().getItemStack());
        if (d != null) plugin.hints().offer(p, "brawl-" + d.kind());
    }
}
