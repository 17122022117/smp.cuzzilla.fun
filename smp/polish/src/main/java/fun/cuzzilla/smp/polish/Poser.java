package fun.cuzzilla.smp.polish;

import fun.cuzzilla.smp.polish.core.Poses;
import io.papermc.paper.dialog.Dialog;
import io.papermc.paper.dialog.DialogResponseView;
import io.papermc.paper.registry.data.dialog.ActionButton;
import io.papermc.paper.registry.data.dialog.DialogBase;
import io.papermc.paper.registry.data.dialog.action.DialogAction;
import io.papermc.paper.registry.data.dialog.body.DialogBody;
import io.papermc.paper.registry.data.dialog.input.DialogInput;
import io.papermc.paper.registry.data.dialog.type.DialogType;
import net.kyori.adventure.text.Component;
import net.kyori.adventure.text.event.ClickCallback;
import org.bukkit.Bukkit;
import org.bukkit.Sound;
import org.bukkit.entity.ArmorStand;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;
import org.bukkit.event.EventHandler;
import org.bukkit.event.EventPriority;
import org.bukkit.event.Listener;
import org.bukkit.event.player.PlayerInteractAtEntityEvent;
import org.bukkit.event.player.PlayerQuitEvent;
import org.bukkit.inventory.EquipmentSlot;
import org.bukkit.util.EulerAngle;

import java.time.Duration;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;

/**
 * Armor stand poser (QoL batch 4 #19): sneak + right-click an armor stand with an empty hand opens a dialog (26.3
 * dialogs: mouse, touch and controller all work natively). Presets (stand, wave, walk, sit, salute, zombie, point),
 * one slider dialog per part (X/Y/Z in 5° steps), and toggles: arms, small, base plate, name shown. Every answer is
 * checked again on the server (the stand still exists, is near, is still poseable). Never on marker stands or stands
 * a plugin owns (persistent data or invulnerable).
 */
final class Poser implements Listener {
    static final double RANGE = 8;

    private final SmpPolish plugin;
    private final Map<UUID, UUID> editing = new HashMap<>();             // player -> stand
    private volatile Map<String, Object> last = Map.of();

    Poser(SmpPolish plugin) {
        this.plugin = plugin;
        // test hook = the dialog's answers: "<player> preset <name>", "<player> part <part> <x> <y> <z>",
        // "<player> toggles <arms> <small> <base> <name>", "<player> done"; any answer returns the stand's pose
        plugin.testHooks().state("poser", a -> {
            String[] p = a == null ? new String[0] : a.strip().split("\\s+");
            Player pl = p.length >= 1 ? Bukkit.getPlayerExact(p[0]) : null;
            if (pl == null) return Map.of("error", "state poser <player> [preset|part|toggles|done ...]");
            if (p.length >= 3 && p[1].equals("preset")) preset(pl.getUniqueId(), p[2], null, false);
            else if (p.length == 6 && p[1].equals("part"))
                part(pl.getUniqueId(), p[2], Float.parseFloat(p[3]), Float.parseFloat(p[4]), Float.parseFloat(p[5]), false);
            else if (p.length == 6 && p[1].equals("toggles"))
                toggles(pl.getUniqueId(), Boolean.parseBoolean(p[2]), Boolean.parseBoolean(p[3]), Boolean.parseBoolean(p[4]), Boolean.parseBoolean(p[5]));
            else if (p.length == 2 && p[1].equals("done")) editing.remove(pl.getUniqueId());
            ArmorStand s = stand(pl);
            return s == null ? Map.of("editing", false, "last", last) : Map.of("editing", true, "pose", pose(s), "arms", s.hasArms(),
                    "small", s.isSmall(), "base", s.hasBasePlate(), "name", s.isCustomNameVisible(), "last", last);
        });
        plugin.testHooks().reset("poser", () -> { editing.clear(); last = Map.of(); });
    }

    // ------------------------------------------------------------------ opening
    @EventHandler(priority = EventPriority.HIGH, ignoreCancelled = true)
    void onClick(PlayerInteractAtEntityEvent e) {
        if (!(e.getRightClicked() instanceof ArmorStand s) || e.getHand() != EquipmentSlot.HAND) return;
        Player p = e.getPlayer();
        if (!p.isSneaking() || !p.getInventory().getItemInMainHand().isEmpty()) {
            if (!p.isSneaking() && poseable(s) && on(p)) plugin.hints().offer(p, "poser");
            return;
        }
        if (!on(p) || p.getGameMode() == org.bukkit.GameMode.SPECTATOR || p.getGameMode() == org.bukkit.GameMode.ADVENTURE) return;
        if (!poseable(s)) {
            log(p, "refused", s);
            return;
        }
        e.setCancelled(true);                                // an empty-handed click would take its armour off
        editing.put(p.getUniqueId(), s.getUniqueId());
        p.playSound(p.getLocation(), Sound.ENTITY_ARMOR_STAND_HIT, 0.5f, 1.4f);
        p.showDialog(mainDialog(p, s));
        log(p, "dialog", s);
    }

    private boolean on(Player p) {
        return plugin.settings().on("qol4-server.poser.enabled") && plugin.settings().play(p.getWorld()) && !plugin.museum().here(p.getWorld());
    }

    /** Ours to pose: not a marker, not invulnerable, no plugin data on it. */
    static boolean poseable(ArmorStand s) {
        return s.isValid() && !s.isMarker() && !s.isInvulnerable() && s.getPersistentDataContainer().isEmpty();
    }

    /** The stand this player is editing, if it is still there, near and poseable. */
    private ArmorStand stand(Player p) {
        UUID id = editing.get(p.getUniqueId());
        Entity e = id == null ? null : Bukkit.getEntity(id);
        if (!(e instanceof ArmorStand s) || !poseable(s) || !s.getWorld().equals(p.getWorld())
                || s.getLocation().distanceSquared(p.getLocation()) > RANGE * RANGE || !on(p)) return null;
        return s;
    }

    // ------------------------------------------------------------------ dialogs
    private Component text(String key) {
        Component c = plugin.messenger().render(key, Messenger.Channel.ACTIONBAR);
        return c == null ? Component.text(key) : c;
    }

    private static final ClickCallback.Options ONCE = ClickCallback.Options.builder().uses(1).lifetime(Duration.ofMinutes(10)).build();

    private Dialog mainDialog(Player p, ArmorStand s) {
        UUID who = p.getUniqueId();
        List<ActionButton> buttons = new ArrayList<>();
        for (String name : Poses.presets())
            buttons.add(ActionButton.builder(text("poser-preset-" + name)).width(100)
                    .action(DialogAction.customClick((view, au) -> preset(who, name, view, true), ONCE)).build());
        for (String part : Poses.PARTS)
            buttons.add(ActionButton.builder(text("poser-part-" + part)).width(100)
                    .action(DialogAction.customClick((view, au) -> run(() -> { togglesFrom(who, view); openPart(who, part); }), ONCE)).build());
        buttons.add(ActionButton.builder(text("poser-apply")).width(100)
                .action(DialogAction.customClick((view, au) -> run(() -> { togglesFrom(who, view); reopen(who); }), ONCE)).build());
        ActionButton done = ActionButton.builder(text("poser-done")).width(100)
                .action(DialogAction.customClick((view, au) -> run(() -> { togglesFrom(who, view); finish(who); }), ONCE)).build();
        return Dialog.create(f -> f.empty()
                .base(DialogBase.builder(text("poser-title")).canCloseWithEscape(true).pause(false)
                        .afterAction(DialogBase.DialogAfterAction.WAIT_FOR_RESPONSE)
                        .body(List.of(DialogBody.plainMessage(text("poser-body"), 220)))
                        .inputs(toggleInputs(s))
                        .build())
                .type(DialogType.multiAction(buttons, done, 2)));
    }

    /** Arms, small, base plate; "show its name" only on a stand that has a name (named with a name tag). */
    private List<DialogInput> toggleInputs(ArmorStand s) {
        List<DialogInput> l = new ArrayList<>(List.of(
                DialogInput.bool("arms", text("poser-arms")).initial(s.hasArms()).build(),
                DialogInput.bool("small", text("poser-small")).initial(s.isSmall()).build(),
                DialogInput.bool("base", text("poser-base")).initial(s.hasBasePlate()).build()));
        if (s.customName() != null) l.add(DialogInput.bool("name", text("poser-name")).initial(s.isCustomNameVisible()).build());
        return l;
    }

    private Dialog partDialog(Player p, ArmorStand s, String part) {
        UUID who = p.getUniqueId();
        double[] now = pose(s).get(part);
        List<DialogInput> sliders = new ArrayList<>();
        String[] axes = {"x", "y", "z"};
        for (int i = 0; i < 3; i++)
            sliders.add(DialogInput.numberRange(axes[i], text("poser-axis-" + axes[i]), -180f, 180f)
                    .step((float) Poses.STEP).initial((float) Poses.snap((float) now[i], 0)).width(220).build());
        ActionButton apply = ActionButton.builder(text("poser-apply")).width(100)
                .action(DialogAction.customClick((view, au) -> part(who, part, view.getFloat("x"), view.getFloat("y"), view.getFloat("z"), true), ONCE)).build();
        ActionButton back = ActionButton.builder(text("poser-back")).width(100)
                .action(DialogAction.customClick((view, au) -> run(() -> reopen(who)), ONCE)).build();
        return Dialog.create(f -> f.empty()
                .base(DialogBase.builder(text("poser-part-" + part)).canCloseWithEscape(true).pause(false)
                        .afterAction(DialogBase.DialogAfterAction.WAIT_FOR_RESPONSE).inputs(sliders).build())
                .type(DialogType.multiAction(List.of(apply), back, 2)));
    }

    private void run(Runnable r) {
        if (Bukkit.isPrimaryThread()) r.run(); else Bukkit.getScheduler().runTask(plugin, r);
    }

    private void reopen(UUID who) {
        Player p = Bukkit.getPlayer(who);
        if (p == null) return;
        ArmorStand s = stand(p);
        if (s == null) { close(p); return; }
        p.showDialog(mainDialog(p, s));
    }

    private void openPart(UUID who, String part) {
        Player p = Bukkit.getPlayer(who);
        if (p == null) return;
        ArmorStand s = stand(p);
        if (s == null) { close(p); return; }
        p.showDialog(partDialog(p, s, part));
    }

    private void finish(UUID who) {
        Player p = Bukkit.getPlayer(who);
        if (p != null) close(p);
    }

    /** Ends the dialog (see Mailboxes.dismiss: the client only leaves "waiting for response" for a new dialog). */
    private void close(Player p) {
        editing.remove(p.getUniqueId());
        p.showDialog(Dialog.create(f -> f.empty().base(DialogBase.builder(Component.empty()).canCloseWithEscape(true).build())
                .type(DialogType.notice())));
        p.closeDialog();
    }

    // ------------------------------------------------------------------ answers
    private void preset(UUID who, String name, DialogResponseView view, boolean reopen) {
        run(() -> {
            Player p = Bukkit.getPlayer(who);
            ArmorStand s = p == null ? null : stand(p);
            double[][] pose = Poses.preset(name);
            if (s == null || pose == null) { if (p != null && reopen) close(p); return; }
            if (view != null) togglesFrom(who, view);
            apply(s, pose);
            s.getWorld().playSound(s.getLocation(), Sound.ENTITY_ARMOR_STAND_PLACE, 0.6f, 1.2f);
            log(p, "preset " + name, s);
            if (reopen) p.showDialog(mainDialog(p, s));
        });
    }

    private void part(UUID who, String part, Float x, Float y, Float z, boolean reopen) {
        run(() -> {
            Player p = Bukkit.getPlayer(who);
            ArmorStand s = p == null ? null : stand(p);
            int i = Poses.PARTS.indexOf(part);
            if (s == null || i < 0) { if (p != null && reopen) close(p); return; }
            double[][] pose = toArray(pose(s));
            pose[i] = new double[] {Poses.snap(x, pose[i][0]), Poses.snap(y, pose[i][1]), Poses.snap(z, pose[i][2])};
            apply(s, pose);
            log(p, "part " + part, s);
            if (reopen) p.showDialog(mainDialog(p, s));
        });
    }

    private void togglesFrom(UUID who, DialogResponseView view) {
        Boolean a = view.getBoolean("arms"), sm = view.getBoolean("small"), b = view.getBoolean("base"), n = view.getBoolean("name");
        Player p = Bukkit.getPlayer(who);
        ArmorStand s = p == null ? null : stand(p);
        if (s == null) return;
        toggles(who, a == null ? s.hasArms() : a, sm == null ? s.isSmall() : sm, b == null ? s.hasBasePlate() : b,
                n == null ? s.isCustomNameVisible() : n);
    }

    private void toggles(UUID who, boolean arms, boolean small, boolean base, boolean name) {
        Player p = Bukkit.getPlayer(who);
        ArmorStand s = p == null ? null : stand(p);
        if (s == null) return;
        s.setArms(arms);
        s.setSmall(small);
        s.setBasePlate(base);
        s.setCustomNameVisible(name && s.customName() != null);
    }

    private static void apply(ArmorStand s, double[][] d) {
        s.setHeadPose(angle(d[0]));
        s.setBodyPose(angle(d[1]));
        s.setLeftArmPose(angle(d[2]));
        s.setRightArmPose(angle(d[3]));
        s.setLeftLegPose(angle(d[4]));
        s.setRightLegPose(angle(d[5]));
    }

    private static EulerAngle angle(double[] deg) {
        return new EulerAngle(Math.toRadians(deg[0]), Math.toRadians(deg[1]), Math.toRadians(deg[2]));
    }

    static Map<String, double[]> pose(ArmorStand s) {
        Map<String, double[]> m = new LinkedHashMap<>();
        EulerAngle[] a = {s.getHeadPose(), s.getBodyPose(), s.getLeftArmPose(), s.getRightArmPose(), s.getLeftLegPose(), s.getRightLegPose()};
        for (int i = 0; i < 6; i++)
            m.put(Poses.PARTS.get(i), new double[] {round(a[i].getX()), round(a[i].getY()), round(a[i].getZ())});
        return m;
    }

    private static double round(double rad) {
        return Math.round(Poses.wrap(Math.toDegrees(rad)) * 10) / 10.0;
    }

    private static double[][] toArray(Map<String, double[]> m) {
        double[][] d = new double[6][];
        for (int i = 0; i < 6; i++) d[i] = m.get(Poses.PARTS.get(i)).clone();
        return d;
    }

    private void log(Player p, String what, ArmorStand s) {
        Map<String, Object> m = new LinkedHashMap<>();
        m.put("player", p.getName());
        m.put("event", what);
        m.put("stand", s.getUniqueId().toString());
        last = m;
        plugin.testHooks().log("SMPPOSER", m);
    }

    @EventHandler
    void onQuit(PlayerQuitEvent e) { editing.remove(e.getPlayer().getUniqueId()); }
}
