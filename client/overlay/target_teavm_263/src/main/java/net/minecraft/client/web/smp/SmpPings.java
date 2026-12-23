package net.minecraft.client.web.smp;

import java.util.ArrayList;
import java.util.List;
import java.util.function.DoubleUnaryOperator;
import net.minecraft.client.Camera;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;

/**
 * QoL batch 4 #14 (docs/QOL4-PLAN.md): ping a spot. The ping key (default O; controller: hold D-pad up; phones: the top
 * bar's ping button) sends the looked-at block (up to 128 blocks) to the server (smp:qol PING), which relays it to
 * friends within 256 blocks (PINGED, the sender included). Each ping shows for 8 s: a marker with the name and distance
 * (pinned to the screen edge when it's behind you, clear of the map and the bottom corners), a dot on the minimap and
 * the world map, and a short sound. One ping per player at a time (a new one replaces theirs).
 *
 * <p>Drawn through {@link #draw} from SmpHud (webHudExtra), in SmpHudKit's colours, panels and text.
 */
public final class SmpPings {
	private SmpPings() {}

	static final long SHOW_MS = 8000;
	static final double REACH = 128;
	static KeyMapping keyPing;                                   // SmpHud.bootOptions registers it

	static final class Ping {
		final int x, y, z;
		final String name;
		final long at;

		Ping(int x, int y, int z, String name, long at) {
			this.x = x;
			this.y = y;
			this.z = z;
			this.name = name;
			this.at = at;
		}
	}

	private static final List<Ping> pings = new ArrayList<>();
	static long version;

	/** Every frame (SmpLock.frame): the key. */
	static void frame(final Minecraft mc) {
		while (keyPing != null && keyPing.consumeClick()) {
			request();
		}
	}

	/** Pings the looked-at block (key, pad, touch). */
	public static void request() {
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null || mc.level == null || !SmpQolNet.has(SmpQolNet.F_PING)) {
			return;
		}
		HitResult hit = mc.player.pick(REACH, 1f, false);
		if (hit instanceof BlockHitResult b && hit.getType() == HitResult.Type.BLOCK) {
			SmpQolNet.ping(b.getBlockPos().getX(), b.getBlockPos().getY(), b.getBlockPos().getZ());
		}
	}

	/** A PINGED message (SmpQolNet.drain). */
	static void received(final int x, final int y, final int z, final String name) {
		long now = System.currentTimeMillis();
		pings.removeIf(p -> p.name.equals(name) || now - p.at > SHOW_MS);
		pings.add(new Ping(x, y, z, name, now));
		version++;
		Minecraft.getInstance().getSoundManager().play(SimpleSoundInstance.forUI(SoundEvents.NOTE_BLOCK_BELL.value(), 1.8f, 0.6f));
	}

	static List<Ping> live() {
		long now = System.currentTimeMillis();
		pings.removeIf(p -> now - p.at > SHOW_MS);
		return pings;
	}

	/** Screen markers; true while any shows (they follow the camera: the HUD redraws every frame meanwhile). */
	static boolean draw(final GuiGraphicsExtractor g) {
		List<Ping> l = live();
		Minecraft mc = Minecraft.getInstance();
		Camera cam = mc.gameRenderer.mainCamera();
		if (l.isEmpty() || !cam.isInitialized()) {
			return !l.isEmpty();
		}
		Vec3 c = cam.position();
		double yaw = Math.toRadians(cam.yRot()), pitch = Math.toRadians(cam.xRot());
		double fx = -Math.sin(yaw) * Math.cos(pitch), fy = -Math.sin(pitch), fz = Math.cos(yaw) * Math.cos(pitch);
		double rx = -fz, rz = fx, rl = Math.sqrt(rx * rx + rz * rz);
		rx /= rl;
		rz /= rl;
		double ux = -rz * fy, uy = rz * fx - rx * fz, uz = rx * fy;
		int w = g.guiWidth(), h = g.guiHeight();
		double k = (h / 2.0) / Math.tan(Math.toRadians(cam.getFov()) / 2.0);
		long now = System.currentTimeMillis();
		for (Ping p : l) {
			double dx = p.x + 0.5 - c.x, dy = p.y + 1.0 - c.y, dz = p.z + 0.5 - c.z;
			double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
			double depth = dx * fx + dy * fy + dz * fz;
			double px = dx * rx + dz * rz, py = dx * ux + dy * uy + dz * uz;
			double sx, sy;
			boolean on = depth > 0.5;
			if (on) {
				sx = w / 2.0 + px / depth * k;
				sy = h / 2.0 - py / depth * k;
				on = sx >= 0 && sx <= w && sy >= 0 && sy <= h;
			} else {
				sx = w / 2.0 + px * 1e3;                             // behind: only its side matters
				sy = h / 2.0 - py * 1e3;
			}
			int[] e = edge(w, h, sx, sy, on);
			int x = e[0], y = e[1];
			float fade = Math.max(0.15f, Math.min(1f, (SHOW_MS - (now - p.at)) / 600f));
			int a = (int) (0xFF * fade) << 24;
			int col = a | (SmpHudKit.EMBER & 0xFFFFFF), dark = a | (SmpHudKit.VOID & 0xFFFFFF);
			if (on) {
				g.fill(x - 3, y - 3, x + 4, y + 4, dark);
				g.fill(x - 2, y - 2, x + 3, y + 3, col);
			} else {
				arrow(g, x, y, sx - w / 2.0, sy - h / 2.0, col, dark);
			}
			String label = SmpHudKit.fit(mc.font, p.name, 90) + " · " + (int) dist + " m";
			int lw = mc.font.width(label);
			int ly = y > h / 2 ? y - 19 : y + 7;
			int lx = Math.max(lw / 2 + 5, Math.min(w - lw / 2 - 5, x));
			if (fade >= 1f) {
				SmpHudKit.panel(g, lx - lw / 2 - 4, ly, lx + lw / 2 + 4, ly + 13);
			} else {
				g.fill(lx - lw / 2 - 3, ly, lx + lw / 2 + 3, ly + 13, ((int) (0xE0 * fade) << 24) | (SmpHudKit.VOID & 0xFFFFFF));
			}
			SmpHudKit.text(g, label, lx - lw / 2, ly + 3, col);
		}
		return true;
	}

	/** On screen: where it is. Off screen: on the edge towards it, pushed out of the HUD's corner slots (SmpHudKit:
	 *  the look-at panel, the map, the voice badge, the car / gun panel) so it never sits on them. */
	static int[] edge(final int w, final int h, final double sx, final double sy, final boolean on) {
		if (on) {
			return new int[] {(int) sx, (int) sy};
		}
		double cx = w / 2.0, cy = h / 2.0, dx = sx - cx, dy = sy - cy;
		double m = 10, sc = Math.min(Math.abs((cx - m) / (dx == 0 ? 1e-9 : dx)), Math.abs((cy - m) / (dy == 0 ? 1e-9 : dy)));
		int x = (int) (cx + dx * sc), y = (int) (cy + dy * sc);
		for (SmpHudKit.Slot s : new SmpHudKit.Slot[] {SmpHudKit.Slot.LOOK_AT, SmpHudKit.Slot.MAP, SmpHudKit.Slot.VOICE, SmpHudKit.Slot.CAR}) {
			SmpHudKit.Rect r = SmpHudKit.slot(s, w, h);
			if (x >= r.x0() - 6 && x <= r.x1() + 6 && y >= r.y0() - 6 && y <= r.y1() + 6) {
				y = r.y0() <= 4 ? r.y1() + 8 : r.y0() - 8;            // top slots: below them; bottom slots: above them
			}
		}
		return new int[] {x, y};
	}

	/** A small arrow at the screen edge pointing at the off-screen ping (four ways, by the stronger direction). */
	static void arrow(final GuiGraphicsExtractor g, final int x, final int y, final double dx, final double dy, final int col, final int dark) {
		boolean side = Math.abs(dx) * 0.6 > Math.abs(dy);
		int dir = side ? (dx > 0 ? 0 : 2) : (dy > 0 ? 1 : 3);       // 0 right, 1 down, 2 left, 3 up
		for (int pass = 0; pass < 2; pass++) {
			int grow = pass == 0 ? 1 : 0, c = pass == 0 ? dark : col;
			for (int i = 0; i < 5; i++) {                             // rows of 9, 7, 5, 3, 1 towards the tip
				int half = 4 - i + grow;
				switch (dir) {
					case 0 -> g.fill(x - 2 + i, y - half, x - 1 + i + grow, y + half + 1, c);
					case 2 -> g.fill(x + 2 - i - grow, y - half, x + 3 - i, y + half + 1, c);
					case 1 -> g.fill(x - half, y - 2 + i, x + half + 1, y - 1 + i + grow, c);
					default -> g.fill(x - half, y + 2 - i - grow, x + half + 1, y + 3 - i, c);
				}
			}
		}
	}

	static void drawOnMap(final GuiGraphicsExtractor g, final int x0, final int y0, final int s, final int px, final int pz) {
		for (Ping p : live()) {
			int dx = Math.max(-s / 2 + 2, Math.min(s / 2 - 2, p.x - px)), dz = Math.max(-s / 2 + 2, Math.min(s / 2 - 2, p.z - pz));
			int x = x0 + s / 2 + dx, y = y0 + s / 2 + dz;
			g.fill(x - 2, y - 2, x + 3, y + 3, 0xFF050607);
			g.fill(x - 1, y - 1, x + 2, y + 2, SmpHudKit.EMBER);
		}
	}

	static void drawOnWorldMap(final GuiGraphicsExtractor g, final Font font, final DoubleUnaryOperator screenX,
		final DoubleUnaryOperator screenY, final int w, final int h) {
		for (Ping p : live()) {
			int x = (int) Math.max(6, Math.min(w - 6, screenX.applyAsDouble(p.x + 0.5)));
			int y = (int) Math.max(18, Math.min(h - 30, screenY.applyAsDouble(p.z + 0.5)));
			g.fill(x - 3, y - 3, x + 4, y + 4, 0xFF050607);
			g.fill(x - 2, y - 2, x + 3, y + 3, SmpHudKit.EMBER);
			int lw = font.width(p.name);
			g.fill(x - lw / 2 - 2, y - 15, x + lw / 2 + 2, y - 5, 0xA0050607);
			g.centeredText(font, p.name, x, y - 14, SmpHudKit.EMBER);
		}
	}

	/** Test probe: the pings showing. */
	static String state() {
		StringBuilder b = new StringBuilder("[");
		for (Ping p : live()) {
			b.append(b.length() > 1 ? "," : "").append("{\"name\":").append(SmpHud.json(p.name)).append(",\"x\":").append(p.x)
				.append(",\"y\":").append(p.y).append(",\"z\":").append(p.z).append("}");
		}
		return b.append("]").toString();
	}
}
