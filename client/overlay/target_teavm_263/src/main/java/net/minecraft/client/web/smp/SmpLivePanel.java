// SMP: what floats around a busy player: their open menu, items on their way, the zZ of a sleeper. Smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import com.mojang.math.Axis;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.client.renderer.rendertype.RenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.util.LightCoordsUtil;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.PlayerModelType;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;

/**
 * The panel is drawn in the player model's own space (a render layer), so it sneaks, scales, sits and rides with the body.
 * Vanilla's own menu texture, see-through; the items stand a little proud of it on both sides, so whoever looks from the
 * front sees them as well as the player does (mirrored, like any sheet of glass). A slot's item model is resolved when the
 * slot changes, not per frame.
 */
final class SmpLivePanel {
	/** Counts and wear bars are a few pixels: only from close by. Squared blocks. */
	private static final double SMALL = 7 * 7;
	private static final Identifier WHITE = Identifier.withDefaultNamespace("textures/block/white_concrete.png");
	private static final int ALPHA = 0xB4;
	private static final FormattedCharSequence[] DIGITS = new FormattedCharSequence[128], ZZ = new FormattedCharSequence[2];

	private static final class Flight {
		int player;
		boolean toPlayer;
		double x, y, z;
		float bend, spin;
		long start;
		ItemStackRenderState item;
	}

	private static final int MAX_FLIGHTS = 48;
	private static final float FLIGHT_MS = 620;
	private static final List<Flight> FLIGHTS = new ArrayList<>();
	private static long nextFlight;
	static int flown;

	private SmpLivePanel() {
	}

	static void install() {
		AvatarRenderer.webBody = SmpLivePanel::draw;
		var before = LevelRenderer.webWorldSubmit;
		LevelRenderer.webWorldSubmit = (collector, cam) -> {
			if (before != null) {
				before.accept(collector, cam);
			}
			if (!FLIGHTS.isEmpty() && cam != null && cam.pos != null) {
				flights(collector, cam);
			}
		};
		var bubble = EntityRenderer.webNameBubble;
		EntityRenderer.webNameBubble = (to, pose, state, offset, camera) -> {
			if (bubble != null) {
				bubble.draw(to, pose, state, offset, camera);
			}
			if (state instanceof AvatarRenderState a) {
				zz(to, pose, a, offset, camera);
			}
		};
	}

	static void clear() {
		FLIGHTS.clear();
	}

	static int flights() {
		return FLIGHTS.size();
	}

	// ------------------------------------------------------------------ the panel

	private static void draw(final PoseStack ps, final SubmitNodeCollector to, final int light, final AvatarRenderState s) {
		SmpLiveBody b = SmpLive.bodyOf(s.id);
		if (b == null) {
			return;
		}
		b.shown = false;
		if (!b.drawn || b.menu == null || b.open.at < 0.02f || s.distanceToCameraSq > SmpLive.PANEL_RANGE * SmpLive.PANEL_RANGE) {
			return;
		}
		b.shown = true;
		SmpLiveMenus.Menu m = b.menu;
		float o = Mth.clamp(b.open.at, 0, 1), k = b.panelScale() * (0.55f + 0.45f * o);
		int alpha = (int) (ALPHA * o), glow = LightCoordsUtil.max(light, LightCoordsUtil.pack(8, 0));   // readable at night, not a lamp
		ps.pushPose();
		ps.scale(1 / 16f, 1 / 16f, 1 / 16f);
		ps.translate(0, b.panelY() + (1 - o) * 1.5f, b.panelZ() + (1 - o) * 3.5f);
		ps.rotate(Axis.XP, b.tilt());
		ps.rotate(Axis.YP, b.sway.at);
		ps.rotate(Axis.ZP, (float) Math.PI + b.sway.at * 0.35f);
		ps.scale(k, k, k);
		// from here: menu pixels, x to the player's right, y up, z towards the player; 0 = the middle
		float left = -m.w() / 2f, top = m.h() / 2f;
		to.submitCustomGeometry(ps, RenderTypes.text(m.texture()), (pose, vc) -> {
			for (SmpLiveMenus.Piece p : m.pieces()) {
				quad(pose, vc, left + p.x(), top - p.y(), p.w(), p.h(), 0, p.u() / m.texW(), p.v() / 256, (p.u() + p.uw()) / m.texW(),
					(p.v() + p.vh()) / 256, alpha << 24 | 0xFFFFFF, glow);
			}
		});
		boolean near = s.distanceToCameraSq < SMALL;
		if (m.kind() == SmpLiveMenus.INVENTORY) {
			figure(ps, to, s, left + 50.5f, top - 11, alpha, glow);
		}
		int slot = b.kind == 0 ? -1 : slotAt(m, b.x.at, b.y.at);
		boolean bars = near && b.readable;
		if (slot >= 0 || bars) {
			float flash = b.pokeFlash();
			to.submitCustomGeometry(ps, RenderTypes.text(WHITE), (pose, vc) -> {
				if (slot >= 0) {                                       // vanilla's light square under the mouse, brighter on a click
					int c = (int) ((0x58 + 0x80 * flash) * o) << 24 | 0xFFFFFF;
					float x = left + m.slots()[slot * 2], y = top - m.slots()[slot * 2 + 1];
					quad(pose, vc, x, y, 16, 16, 0.7f, 0, 0, 1, 1, c, glow);
					quad(pose, vc, x, y, 16, 16, -0.7f, 0, 0, 1, 1, c, glow);
				}
				if (bars) {
					for (int i = 0; i < m.slots().length / 2; i++) {
						ItemStack it = b.stacks[i];
						if (it != null && it.isBarVisible()) {
							float x = left + m.slots()[i * 2] + 2, y = top - m.slots()[i * 2 + 1] - 13;
							for (int side = -1; side <= 1; side += 2) {
								quad(pose, vc, x, y, 13, 2, side * 3.2f, 0, 0, 1, 1, (int) (255 * o) << 24, glow);
								quad(pose, vc, x, y, it.getBarWidth(), 1, side * 3.4f, 0, 0, 1, 1, (int) (255 * o) << 24 | it.getBarColor() & 0xFFFFFF, glow);
							}
						}
					}
				}
			});
		}
		if (b.readable) {
			// the front of the glass is the player's side; numbers read right from whichever side we stand on
			boolean behind = near && facesCamera(ps);
			for (int i = 0; i < m.slots().length / 2; i++) {
				if (b.items[i] != null) {
					item(ps, to, b.items[i], left + m.slots()[i * 2] + 8, top - m.slots()[i * 2 + 1] - 8, 0, 16 * o, glow);
					if (near && o > 0.8f && b.stacks[i].getCount() > 1) {
						count(ps, to, b.stacks[i].getCount(), left + m.slots()[i * 2] + 17, top - m.slots()[i * 2 + 1] - 9, behind, glow);
					}
				}
			}
			if (b.items[90] != null) {                                // held by the mouse: in front of everything
				item(ps, to, b.items[90], left + b.x.at, top - b.y.at, 7, 17 * o, glow);
			}
		}
		ps.popPose();
	}

	private static int slotAt(final SmpLiveMenus.Menu m, final float x, final float y) {
		int[] s = m.slots();
		for (int i = 0; i < s.length / 2; i++) {
			if (x >= s[i * 2] - 1 && x < s[i * 2] + 17 && y >= s[i * 2 + 1] - 1 && y < s[i * 2 + 1] + 17) {
				return i;
			}
		}
		return -1;
	}

	/** Is the player's side of the panel towards us? (Poses are relative to the camera, so the panel's place is the view.) */
	private static boolean facesCamera(final PoseStack ps) {
		var m = ps.last().pose();
		return m.m20() * m.m30() + m.m21() * m.m31() + m.m22() * m.m32() < 0;
	}

	private static void item(final PoseStack ps, final SubmitNodeCollector to, final SmpLiveItem item, final float x, final float y,
			final float z, final float size, final int light) {
		ps.pushPose();
		ps.translate(x, y, z);
		ps.scale(size, size, size * 0.3f);                            // nearly flat, a little proud of the glass on both sides
		item.submit(ps, to, light);
		ps.popPose();
	}

	private static void count(final PoseStack ps, final SubmitNodeCollector to, final int n, final float right, final float y, final boolean front, final int light) {
		int c = Math.min(127, n);
		if (DIGITS[c] == null) {
			DIGITS[c] = Component.literal(String.valueOf(c)).getVisualOrderText();
		}
		int w = Minecraft.getInstance().font.width(DIGITS[c]);
		ps.pushPose();
		ps.translate(right - w / 2f, y, front ? 3.6f : -3.6f);
		ps.scale(front ? 1 : -1, -1, front ? 1 : -1);
		to.submitText(ps, -w / 2f, 0, DIGITS[c], true, Font.DisplayMode.NORMAL, light, 0xFFFFFFFF, 0, 0);   // a shadow like in any menu (an outline is nine times the letters)
		ps.popPose();
	}

	/** The player's own picture in their inventory, from their skin (front of each part, 2 menu pixels per skin pixel). */
	private static void figure(final PoseStack ps, final SubmitNodeCollector to, final AvatarRenderState s, final float cx, final float top, final int alpha, final int light) {
		int arm = s.skin.model() == PlayerModelType.SLIM ? 3 : 4, c = Math.min(255, alpha + 40) << 24 | 0xFFFFFF;
		to.submitCustomGeometry(ps, RenderTypes.text(s.skin.body().texturePath()), (pose, vc) -> {
			for (int side = -1; side <= 1; side += 2) {
				float z = side * 0.6f;
				part(pose, vc, cx - 8, top, 8, 8, 8, 8, z, c, light);
				part(pose, vc, cx - 8, top - 16, 8, 12, 20, 20, z, c, light);
				part(pose, vc, cx - 8 - arm * 2, top - 16, arm, 12, 44, 20, z, c, light);
				part(pose, vc, cx + 8, top - 16, arm, 12, 36, 52, z, c, light);
				part(pose, vc, cx - 8, top - 40, 4, 12, 4, 20, z, c, light);
				part(pose, vc, cx, top - 40, 4, 12, 20, 52, z, c, light);
				if (s.showHat) {
					part(pose, vc, cx - 8, top, 8, 8, 40, 8, side * 0.9f, c, light);
				}
			}
		});
	}

	private static void part(final PoseStack.Pose pose, final VertexConsumer vc, final float x, final float y, final int w, final int h, final int u, final int v,
			final float z, final int colour, final int light) {
		quad(pose, vc, x, y, w * 2, h * 2, z, u / 64f, v / 64f, (u + w) / 64f, (v + h) / 64f, colour, light);
	}

	/**
	 * x, y = the top left corner. In the text render type: lit by the light around it but not shaded by where it faces, so the
	 * panel is as bright from the front as from the player's side. That type draws one side of a quad, hence two of them.
	 */
	private static void quad(final PoseStack.Pose pose, final VertexConsumer vc, final float x, final float y, final float w, final float h, final float z,
			final float u0, final float v0, final float u1, final float v1, final int colour, final int light) {
		vertex(pose, vc, x, y, z, u0, v0, colour, light);
		vertex(pose, vc, x, y - h, z, u0, v1, colour, light);
		vertex(pose, vc, x + w, y - h, z, u1, v1, colour, light);
		vertex(pose, vc, x + w, y, z, u1, v0, colour, light);
		vertex(pose, vc, x + w, y, z, u1, v0, colour, light);
		vertex(pose, vc, x + w, y - h, z, u1, v1, colour, light);
		vertex(pose, vc, x, y - h, z, u0, v1, colour, light);
		vertex(pose, vc, x, y, z, u0, v0, colour, light);
	}

	private static void vertex(final PoseStack.Pose pose, final VertexConsumer vc, final float x, final float y, final float z, final float u, final float v,
			final int colour, final int light) {
		vc.addVertex(pose, x, y, z).setColor(colour).setUv(u, v).setLight(light);
	}

	// ------------------------------------------------------------------ items on their way

	/** A move of many stacks leaves one after the other; a big stack goes as two or three. */
	static void fly(final int player, final boolean toPlayer, final double x, final double y, final double z, final ItemStack it) {
		Minecraft mc = Minecraft.getInstance();
		if (it.isEmpty() || mc.level == null || !Double.isFinite(x + y + z)) {
			return;
		}
		int copies = it.getCount() > 32 ? 3 : it.getCount() > 8 ? 2 : 1;
		ItemStackRenderState look = new ItemStackRenderState();
		mc.getItemModelResolver().updateForTopItem(look, it, ItemDisplayContext.GROUND, mc.level, null, player);
		long now = System.currentTimeMillis();
		var random = mc.level.getRandom();
		for (int i = 0; i < copies && FLIGHTS.size() < MAX_FLIGHTS; i++) {
			Flight f = new Flight();
			f.player = player;
			f.toPlayer = toPlayer;
			f.x = x;
			f.y = y;
			f.z = z;
			f.item = look;
			f.bend = (random.nextFloat() - 0.5f) * 0.9f;
			f.spin = random.nextFloat() * 360;
			f.start = nextFlight = Math.max(now, nextFlight + 75);
			FLIGHTS.add(f);
			flown++;
		}
	}

	private static void flights(final SubmitNodeCollector to, final CameraRenderState cam) {
		Minecraft mc = Minecraft.getInstance();
		long now = System.currentTimeMillis();
		float partial = mc.getDeltaTracker().getGameTimeDeltaPartialTick(true);
		PoseStack ps = new PoseStack();
		for (int i = FLIGHTS.size() - 1; i >= 0; i--) {
			Flight f = FLIGHTS.get(i);
			Entity p = mc.level == null ? null : mc.level.getEntity(f.player);
			float t = (now - f.start) / FLIGHT_MS;
			if (p == null || t >= 1) {
				FLIGHTS.remove(i);
				continue;
			}
			if (t < 0) {
				continue;
			}
			// the player's end: their hands on the panel, wherever they are by now
			float yaw = p instanceof net.minecraft.world.entity.LivingEntity l ? Mth.rotLerp(partial, l.yBodyRotO, l.yBodyRot) : p.getYRot();
			double fx = -Math.sin(Math.toRadians(yaw)), fz = Math.cos(Math.toRadians(yaw));
			var at = p.getPosition(partial);
			double hx = at.x + fx * 0.5, hy = at.y + (p.isCrouching() ? 0.9 : 1.1), hz = at.z + fz * 0.5;
			float e = t * t * (3 - 2 * t), w = f.toPlayer ? e : 1 - e;      // 0 = container, 1 = hands
			double x = Mth.lerp(w, f.x, hx), y = Mth.lerp(w, f.y, hy), z = Mth.lerp(w, f.z, hz);
			float arc = 4 * e * (1 - e);
			double sx = -(hz - f.z), sz = hx - f.x, sl = Math.max(0.2, Math.sqrt(sx * sx + sz * sz));
			x += sx / sl * f.bend * arc * 0.5;
			z += sz / sl * f.bend * arc * 0.5;
			y += arc * (0.45 + Math.abs(f.bend) * 0.3);
			float size = 0.7f * Math.min(1, t / 0.14f) * (t > 0.72f ? 1 - (t - 0.72f) / 0.28f * 0.85f : 1);    // appears, shrinks into its place
			ps.pushPose();
			ps.translate(x - cam.pos.x, y - cam.pos.y, z - cam.pos.z);
			ps.rotateDegrees(Axis.YP, f.spin + t * 300);
			ps.rotateDegrees(Axis.XP, 14 * Mth.sin(t * 7 + f.spin));
			ps.scale(size, size, size);
			ps.translate(0, -0.12f, 0);
			f.item.submit(ps, to, LightCoordsUtil.getLightCoords(mc.level, BlockPos.containing(x, y, z)), OverlayTexture.NO_OVERLAY, 0);
			ps.popPose();
		}
	}

	// ------------------------------------------------------------------ zZ

	/** In the name tag's pass, so it is there exactly when the name is: three letters drift up, grow and fade, one after another. */
	private static void zz(final SubmitNodeCollection to, final PoseStack pose, final AvatarRenderState s, final int offset, final CameraRenderState camera) {
		SmpLiveBody b = SmpLive.bodyOf(s.id);
		Minecraft mc = Minecraft.getInstance();
		if (b == null || !b.drawn || s.nameTagAttachment == null || mc.gui.hud.isHidden()) {
			return;
		}
		float w = b.asleep && b.strong ? 1 : b.sleep.at;               // (in a boat or in bed: no pose, still away)
		if (w < 0.05f) {
			return;
		}
		if (ZZ[0] == null) {
			ZZ[0] = Component.literal("z").getVisualOrderText();
			ZZ[1] = Component.literal("Z").getVisualOrderText();
		}
		float time = (System.currentTimeMillis() % 3_600_000L) / 1000f + s.id * 0.37f;
		pose.pushPose();
		pose.translate(s.nameTagAttachment.x, s.nameTagAttachment.y + 0.5, s.nameTagAttachment.z);
		pose.rotate(camera.orientation);
		pose.scale(0.025F, -0.025F, 0.025F);
		pose.translate(0.0F, offset - 3.0F, 0.0F);
		for (int i = 0; i < 3; i++) {
			float t = time / 3.3f + i / 3f, p = t - (float) Math.floor(t);
			float fade = Math.min(1, Math.min(p / 0.18f, (1 - p) / 0.4f)) * w, size = 0.75f + p * 0.85f;
			int alpha = (int) (fade * 235);
			if (alpha < 12) {
				continue;
			}
			pose.pushPose();
			pose.translate(-9 + p * 24 + Mth.sin(p * 6 + i * 2) * 1.4f, -5 - p * 30, i * 0.03f);
			pose.rotate(Axis.ZP, Mth.sin(p * 5 + i) * 0.16f);
			pose.scale(size, size, size);
			to.submitText(pose, -2.5f, -4, ZZ[p > 0.45f ? 1 : 0], false, Font.DisplayMode.NORMAL, LightCoordsUtil.FULL_BRIGHT, alpha << 24 | 0xF4F2EE, 0, alpha << 24 | 0x3A4048);
			pose.popPose();
		}
		pose.popPose();
	}
}
