package fun.cuzzilla.smp.polish;

import org.bukkit.entity.Player;

import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.logging.Logger;

/**
 * The window id and state id of a player's open menu (QoL batch 4, smp:qol). The Bukkit API doesn't expose them, but an
 * item mover must act only on the view the client clicked in, as the client saw it: a request names the window id and
 * the state id its screen had, and anything else is refused. Read by reflection from the server player
 * (Paper runs Mojang-mapped: {@code ServerPlayer.containerMenu.containerId / getStateId()}); looked up once.
 * When the lookup fails (a Paper change), {@link #of} returns null and every mover refuses: never a guess.
 */
final class MenuIds {
    private static volatile boolean tried;
    private static Method handle;
    private static Field menu, id;
    private static Method state;

    private MenuIds() {}

    /** {containerId, stateId} of the player's open menu (0 = their own inventory), or null when unknown. */
    static int[] of(Player p, Logger log) {
        try {
            if (!tried) look(p, log);
            if (handle == null) return null;
            Object h = handle.invoke(p);
            Object m = menu.get(h);
            return m == null ? null : new int[]{id.getInt(m), (int) state.invoke(m)};
        } catch (ReflectiveOperationException | RuntimeException e) {
            log.warning("smp:qol: can't read the open menu's ids: " + e);
            return null;
        }
    }

    private static synchronized void look(Player p, Logger log) {
        if (tried) return;
        tried = true;
        try {
            Method h = p.getClass().getMethod("getHandle");
            Object sp = h.invoke(p);
            Field m = field(sp.getClass(), "containerMenu");
            Object cm = m.get(sp);
            Class<?> menuType = m.getType();
            Field i = field(menuType, "containerId");
            Method s = menuType.getMethod("getStateId");
            if (cm != null) { i.getInt(cm); s.invoke(cm); }                // works on a real one before we trust it
            handle = h;
            menu = m;
            id = i;
            state = s;
        } catch (ReflectiveOperationException | RuntimeException e) {
            log.severe("smp:qol: the open menu's window id can't be read (" + e + "): the inventory buttons stay off");
        }
    }

    private static Field field(Class<?> c, String name) throws NoSuchFieldException {
        for (Class<?> k = c; k != null; k = k.getSuperclass()) {
            try {
                Field f = k.getDeclaredField(name);
                f.setAccessible(true);
                return f;
            } catch (NoSuchFieldException ignored) {
            }
        }
        throw new NoSuchFieldException(c.getName() + "." + name);
    }
}
