package fun.cuzzilla.smp.polish;

import java.lang.reflect.Constructor;
import java.lang.reflect.Field;
import java.lang.reflect.Method;
import java.util.List;
import org.bukkit.entity.Entity;
import org.bukkit.entity.Player;

/**
 * The game's own glow (an outline through walls), but only on the screens we say: the entity's shared flags go to that one
 * player with the glowing bit set, the entity itself never glows. So nobody else can see it, themselves included, and a vanilla client
 * draws it like any other glow. The API can't do that; read by reflection from the Mojang-mapped server, like {@link MenuIds}.
 * If a Minecraft update moves things, it switches itself off with one line in the log.
 * <p>
 * The server sends the real flags to everybody again whenever one of them changes (sneaking, sprinting, on fire), so whoever uses this
 * sends the glow again at the end of every tick (ServerTickEndEvent, after the server's own packets).
 */
final class PrivateGlow {
    private static final int GLOWING = 1 << 6;

    private final SmpPolish plugin;
    private boolean broken;
    private Method handle, data, get, create, send;
    private Field connection;
    private Object flags;
    private Constructor<?> packet;

    PrivateGlow(SmpPolish plugin) { this.plugin = plugin; }

    boolean works() { return !broken; }

    private void ready(Player p) throws ReflectiveOperationException {
        if (packet != null) return;
        ClassLoader l = p.getClass().getClassLoader();
        Class<?> entity = Class.forName("net.minecraft.world.entity.Entity", false, l);
        Class<?> synced = Class.forName("net.minecraft.network.syncher.SynchedEntityData", false, l);
        Class<?> accessor = Class.forName("net.minecraft.network.syncher.EntityDataAccessor", false, l);
        handle = Class.forName("org.bukkit.craftbukkit.entity.CraftEntity", false, l).getMethod("getHandle");
        data = entity.getMethod("getEntityData");
        get = synced.getMethod("get", accessor);
        create = Class.forName("net.minecraft.network.syncher.SynchedEntityData$DataValue", false, l).getMethod("create", accessor, Object.class);
        connection = Class.forName("net.minecraft.server.level.ServerPlayer", false, l).getField("connection");
        send = connection.getType().getMethod("send", Class.forName("net.minecraft.network.protocol.Packet", false, l));
        Field f = entity.getDeclaredField("DATA_SHARED_FLAGS_ID");
        f.setAccessible(true);
        flags = f.get(null);
        packet = Class.forName("net.minecraft.network.protocol.game.ClientboundSetEntityDataPacket", false, l).getConstructor(int.class, List.class);
    }

    /** What everybody is told about this entity right now (sneaking, on fire, invisible...); -1 when it can't be read. */
    int flags(Player who) {
        if (broken) return -1;
        try {
            ready(who);
            return (byte) get.invoke(data.invoke(handle.invoke(who)), flags) & 0xFF;
        } catch (ReflectiveOperationException | RuntimeException e) {
            return off(e);
        }
    }

    /** {@code viewer} sees {@code who} glow from now on, or as they really are again. */
    void show(Player viewer, Entity who, int real, boolean glow) {
        if (broken || real < 0) return;
        try {
            Object item = create.invoke(null, flags, (byte) (glow ? real | GLOWING : real));
            send.invoke(connection.get(handle.invoke(viewer)), packet.newInstance(who.getEntityId(), List.of(item)));
        } catch (ReflectiveOperationException | RuntimeException e) {
            off(e);
        }
    }

    private int off(Exception e) {
        broken = true;
        plugin.getLogger().warning("the base alarm's glow is off, the server's insides have changed: " + e);
        return -1;
    }
}
