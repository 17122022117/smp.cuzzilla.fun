// SMP: friends, client half (smp:qol types 9 out / 8 in). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.UUID;
import java.util.function.DoubleUnaryOperator;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.components.PlayerFaceExtractor;
import net.minecraft.client.multiplayer.PlayerInfo;
import net.minecraft.client.resources.DefaultPlayerSkin;
import net.minecraft.world.entity.player.PlayerSkin;

/**
 * Friends (docs/FRIENDS-BASES-PLAN.md § 1-2): what the server said about them, their heads on the minimap and the world
 * map, and the messages the Friends page (SmpFriendsScreen) sends. The layouts are smp-polish FriendNet's; change both
 * together.
 *
 * <p>Fair: the maps show no players (SmpMinimap). Friends are the one exception and the SERVER makes it: this class draws
 * the positions FriendNet sent and nothing else. It must never look for a player in the world itself (test_configs.py
 * checks), so someone who hides, isn't a friend or is in another world can't be drawn: their position never came here.
 */
public final class SmpFriends {
	static final int OPEN = 0, ASK = 1, ACCEPT = 2, DENY = 3, WITHDRAW = 4, END = 5, SWITCH = 6;
	/** Switch numbers (SWITCH) and their bits in the list. */
	static final int HIDE = 0, FIRE = 1, QUIET = 2;
	/** The server sends once a second: nothing for this long means they are gone. */
	private static final long GONE_MS = 3500;
	private static final int FACE = 8;

	record Friend(UUID id, String name, boolean here, boolean afk, boolean fire, String where) {}

	record Request(UUID id, String name, int minutes) {}

	private static final class Head {
		String name = "";
		double x, z, fromX, fromZ;
		int y;
		boolean afk;
		long at;
	}

	private static final Map<UUID, Head> heads = new HashMap<>();
	private static String headsDim = "";
	private static long headsAt;
	static List<Friend> friends = List.of();
	static List<Request> incoming = List.of(), outgoing = List.of();
	static int switches;
	static boolean listed;
	static String reply = "";
	static long replyAt;
	/** Changes with every list (the page rebuilds) and with every head message (the HUD redraws). */
	static int listVersion;
	static long version;

	private SmpFriends() {
	}

	/** A new connection knows nothing yet. */
	static void reset() {
		heads.clear();
		friends = List.of();
		incoming = outgoing = List.of();
		switches = 0;
		listed = false;
		reply = "";
		version++;
		listVersion++;
	}

	static boolean on() {
		return SmpQolNet.has(SmpQolNet.F_FRIENDS);
	}

	// ------------------------------------------------------------------ in

	static void received(final DataInputStream in) throws IOException {
		switch (in.readByte()) {
			case 0 -> readHeads(in);
			case 1 -> readList(in);
			case 2 -> {
				reply = in.readUTF();
				replyAt = System.currentTimeMillis();
			}
			default -> {
			}
		}
	}

	private static String dim() {
		Minecraft mc = Minecraft.getInstance();
		return mc.level == null ? "" : mc.level.dimension().identifier().toString();
	}

	private static void readHeads(final DataInputStream in) throws IOException {
		long now = System.currentTimeMillis();
		int n = in.readShort();
		String dim = dim();
		if (!dim.equals(headsDim)) {
			heads.clear();
		}
		headsDim = dim;
		headsAt = now;
		Map<UUID, Head> got = new HashMap<>();
		for (int i = 0; i < n; i++) {
			UUID id = new UUID(in.readLong(), in.readLong());
			Head h = heads.get(id);
			boolean fresh = h == null;
			if (fresh) {
				h = new Head();
			}
			double[] was = fresh ? null : at(h, now);
			h.name = in.readUTF();
			h.x = in.readInt() + 0.5;
			h.y = in.readInt();
			h.z = in.readInt() + 0.5;
			h.afk = (in.readByte() & 1) != 0;
			// a step of a second is glided over; a teleport isn't
			boolean glide = !fresh && Math.abs(h.x - was[0]) < 100 && Math.abs(h.z - was[1]) < 100;
			h.fromX = glide ? was[0] : h.x;
			h.fromZ = glide ? was[1] : h.z;
			h.at = now;
			got.put(id, h);
		}
		heads.clear();
		heads.putAll(got);
		version++;
	}

	private static double[] at(final Head h, final long now) {
		double t = Math.min(1, (now - h.at) / 1000.0);
		return new double[] {h.fromX + (h.x - h.fromX) * t, h.fromZ + (h.z - h.fromZ) * t};
	}

	private static List<Request> readRequests(final DataInputStream in) throws IOException {
		List<Request> l = new ArrayList<>();
		for (int i = in.readShort(); i > 0; i--) {
			l.add(new Request(new UUID(in.readLong(), in.readLong()), in.readUTF(), in.readInt()));
		}
		l.sort((a, b) -> a.name.compareToIgnoreCase(b.name));
		return l;
	}

	private static void readList(final DataInputStream in) throws IOException {
		int sw = in.readUnsignedByte();
		List<Friend> l = new ArrayList<>();
		for (int i = in.readShort(); i > 0; i--) {
			UUID id = new UUID(in.readLong(), in.readLong());
			String name = in.readUTF();
			int f = in.readUnsignedByte();
			l.add(new Friend(id, name, (f & 1) != 0, (f & 2) != 0, (f & 4) != 0, in.readUTF()));
		}
		// whoever is around first, then by name
		l.sort((a, b) -> rank(a) != rank(b) ? rank(a) - rank(b) : a.name.compareToIgnoreCase(b.name));
		List<Request> to = readRequests(in), from = readRequests(in);
		boolean same = listed && sw == switches && l.equals(friends) && names(to).equals(names(incoming)) && names(from).equals(names(outgoing));
		switches = sw;
		friends = l;
		incoming = to;
		outgoing = from;
		listed = true;
		if (!same) {
			listVersion++;
		}
	}

	private static List<UUID> names(final List<Request> l) {
		List<UUID> out = new ArrayList<>();
		for (Request r : l) {
			out.add(r.id);
		}
		return out;
	}

	private static int rank(final Friend f) {
		return f.here ? 0 : f.where.isEmpty() ? 2 : 1;
	}

	// ------------------------------------------------------------------ out

	static void open() {
		SmpQolNet.send(9, o -> o.writeByte(OPEN));
	}

	static void ask(final String name) {
		SmpQolNet.send(9, o -> {
			o.writeByte(ASK);
			o.writeUTF(name);
		});
	}

	/** ACCEPT, DENY, WITHDRAW or END. */
	static void act(final int op, final UUID who) {
		SmpQolNet.send(9, o -> {
			o.writeByte(op);
			o.writeLong(who.getMostSignificantBits());
			o.writeLong(who.getLeastSignificantBits());
		});
	}

	static void flip(final int which, final boolean on) {
		SmpQolNet.send(9, o -> {
			o.writeByte(SWITCH);
			o.writeByte(which);
			o.writeByte(on ? 1 : 0);
		});
	}

	static boolean switched(final int which) {
		return (switches >> which & 1) != 0;
	}

	// ------------------------------------------------------------------ faces + maps

	/** Their face from the tab list's skin (a default one while it loads, or for someone who isn't here). */
	static void face(final GuiGraphicsExtractor g, final UUID id, final int x, final int y, final int size, final boolean dim) {
		Minecraft mc = Minecraft.getInstance();
		PlayerInfo i = mc.getConnection() == null ? null : mc.getConnection().getPlayerInfo(id);
		PlayerSkin s = i != null ? i.getSkin() : DefaultPlayerSkin.get(id);
		PlayerFaceExtractor.extractRenderState(g, s, x, y, size, dim ? 0xFF808080 : -1);
	}

	private static boolean shown() {
		return !heads.isEmpty() && System.currentTimeMillis() - headsAt < GONE_MS && headsDim.equals(dim());
	}

	/** SmpMinimap: a face each, the far ones pinned to the edge (smaller), like waypoints. */
	static void drawOnMap(final GuiGraphicsExtractor g, final int x0, final int y0, final int s, final int px, final int pz) {
		if (!shown()) {
			return;
		}
		long now = System.currentTimeMillis();
		for (Map.Entry<UUID, Head> e : heads.entrySet()) {
			double[] p = at(e.getValue(), now);
			int dx = (int) Math.floor(p[0]) - px, dz = (int) Math.floor(p[1]) - pz, half = s / 2;
			boolean far = Math.abs(dx) > half - FACE / 2 - 1 || Math.abs(dz) > half - FACE / 2 - 1;
			int size = far ? 6 : FACE, m = half - size / 2 - 1;
			int x = x0 + half + Math.max(-m, Math.min(m, dx)) - size / 2, y = y0 + half + Math.max(-m, Math.min(m, dz)) - size / 2;
			g.fill(x - 1, y - 1, x + size + 1, y + size + 1, far ? SmpHudKit.VOID : SmpHudKit.GLOW);
			face(g, e.getKey(), x, y, size, e.getValue().afk);
		}
	}

	/** SmpMapScreen: a face + name each, the ones outside the view at its edge. Returns the line for the one under the cursor. */
	static String drawOnWorldMap(final GuiGraphicsExtractor g, final Font font, final DoubleUnaryOperator screenX,
		final DoubleUnaryOperator screenY, final int w, final int h, final int mouseX, final int mouseY) {
		if (!shown()) {
			return null;
		}
		String hover = null;
		long now = System.currentTimeMillis();
		Minecraft mc = Minecraft.getInstance();
		for (Map.Entry<UUID, Head> e : heads.entrySet()) {
			Head f = e.getValue();
			double[] p = at(f, now);
			double wx = screenX.applyAsDouble(p[0]), wy = screenY.applyAsDouble(p[1]);
			boolean inside = wx >= 8 && wy >= 20 && wx <= w - 8 && wy <= h - 34;
			int x = (int) Math.max(8, Math.min(w - 8, wx)), y = (int) Math.max(20, Math.min(h - 34, wy));
			g.fill(x - 6, y - 6, x + 6, y + 6, SmpHudKit.VOID);
			g.fill(x - 5, y - 5, x + 5, y + 5, f.afk ? SmpHudKit.IRON : SmpHudKit.GLOW);
			face(g, e.getKey(), x - 4, y - 4, 8, f.afk);
			if (inside) {
				int lw = font.width(f.name);
				g.fill(x - lw / 2 - 2, y - 17, x + lw / 2 + 2, y - 7, 0xA0050607);
				g.centeredText(font, f.name, x, y - 16, SmpHudKit.GLOW);
			}
			if (mc.player != null && Math.abs(x - mouseX) <= 6 && Math.abs(y - mouseY) <= 6) {
				double d = Math.sqrt(Math.pow(p[0] - mc.player.getX(), 2) + Math.pow(p[1] - mc.player.getZ(), 2));
				hover = f.name + " · " + (int) Math.floor(p[0]) + " " + f.y + " " + (int) Math.floor(p[1]) + " · " + (int) d + " m"
					+ (f.afk ? " · afk" : "");
			}
		}
		return hover;
	}

	// ------------------------------------------------------------------ test probe

	static String state() {
		StringBuilder b = new StringBuilder("{\"on\":").append(on()).append(",\"switches\":").append(switches).append(",\"reply\":")
			.append(SmpHud.json(reply)).append(",\"heads\":[");
		if (shown()) {
			for (Head h : heads.values()) {
				b.append(b.charAt(b.length() - 1) == '[' ? "" : ",").append("{\"name\":").append(SmpHud.json(h.name)).append(",\"x\":").append(h.x)
					.append(",\"y\":").append(h.y).append(",\"z\":").append(h.z).append(",\"afk\":").append(h.afk).append('}');
			}
		}
		b.append("],\"friends\":[");
		for (Friend f : friends) {
			b.append(b.charAt(b.length() - 1) == '[' ? "" : ",").append("{\"name\":").append(SmpHud.json(f.name)).append(",\"here\":").append(f.here)
				.append(",\"afk\":").append(f.afk).append(",\"fire\":").append(f.fire).append(",\"where\":").append(SmpHud.json(f.where)).append('}');
		}
		return b.append("],\"incoming\":").append(list(incoming)).append(",\"outgoing\":").append(list(outgoing)).append('}').toString();
	}

	private static String list(final List<Request> l) {
		StringBuilder b = new StringBuilder("[");
		for (Request r : l) {
			b.append(b.length() > 1 ? "," : "").append(SmpHud.json(r.name));
		}
		return b.append(']').toString();
	}
}
