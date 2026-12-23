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
 * <p>Drawn through {@link #draw} from SmpHud (webHudExtra), so it can move onto SmpHudKit's panel/text once that lands.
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
			float fade = Math.min(1f, (SHOW_MS - (now - p.at)) / 600f);
			int a = (int) (0xFF * Math.max(0.15f, fade)) << 24;
			int col = a | 0xFFD24A;                                   // the brand's ember/gold
			g.fill(x - 3, y - 3, x + 4, y + 4, a | 0x050607);
			g.fill(x - 2, y - 2, x + 3, y + 3, col);
			String label = p.name + " · " + (int) dist + " m";
			int lw = mc.font.width(label);
			int ly = on ? y - 15 : (y > h / 2 ? y - 15 : y + 6);
			int lx = Math.max(lw / 2 + 3, Math.min(w - lw / 2 - 3, x));
			g.fill(lx - lw / 2 - 2, ly, lx + lw / 2 + 2, ly + 10, ((int) (0xA0 * Math.max(0.15f, fade)) << 24) | 0x050607);
			g.centeredText(mc.font, label, lx, ly + 1, col);
		}
		return true;
	}

	/** On screen: where it is. Off screen: on the edge towards it, clear of the map (top right) and the bottom corners
	 *  (voice, car / gun panel), the way SmpHudKit's slots lay the HUD out. */
	static int[] edge(final int w, final int h, final double sx, final double sy, final boolean on) {
		if (on) {
			return new int[] {(int) sx, (int) sy};
		}
		double cx = w / 2.0, cy = h / 2.0, dx = sx - cx, dy = sy - cy;
		double m = 12, sc = Math.min(Math.abs((cx - m) / (dx == 0 ? 1e-9 : dx)), Math.abs((cy - m) / (dy == 0 ? 1e-9 : dy)));
		int x = (int) (cx + dx * sc), y = (int) (cy + dy * sc);
		int mapBottom = SmpHud.minimap ? SmpHud.size + 30 : 12;
		if (x > w - SmpHud.size - 20 && y < mapBottom) {
			y = mapBottom;                                            // under the map
		}
		if (y > h - 64 && (x < 120 || x > w - 90)) {
			y = h - 64;                                               // above the voice badge and the car panel
		}
		return new int[] {x, y};
	}

	static void drawOnMap(final GuiGraphicsExtractor g, final int x0, final int y0, final int s, final int px, final int pz) {
		for (Ping p : live()) {
			int dx = Math.max(-s / 2 + 2, Math.min(s / 2 - 2, p.x - px)), dz = Math.max(-s / 2 + 2, Math.min(s / 2 - 2, p.z - pz));
			int x = x0 + s / 2 + dx, y = y0 + s / 2 + dz;
			g.fill(x - 2, y - 2, x + 3, y + 3, 0xFF050607);
			g.fill(x - 1, y - 1, x + 2, y + 2, 0xFFFFD24A);
		}
	}

	static void drawOnWorldMap(final GuiGraphicsExtractor g, final Font font, final DoubleUnaryOperator screenX,
		final DoubleUnaryOperator screenY, final int w, final int h) {
		for (Ping p : live()) {
			int x = (int) Math.max(6, Math.min(w - 6, screenX.applyAsDouble(p.x + 0.5)));
			int y = (int) Math.max(18, Math.min(h - 30, screenY.applyAsDouble(p.z + 0.5)));
			g.fill(x - 3, y - 3, x + 4, y + 4, 0xFF050607);
			g.fill(x - 2, y - 2, x + 3, y + 3, 0xFFFFD24A);
			int lw = font.width(p.name);
			g.fill(x - lw / 2 - 2, y - 15, x + lw / 2 + 2, y - 5, 0xA0050607);
			g.centeredText(font, p.name, x, y - 14, 0xFFFFD24A);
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
