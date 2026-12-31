// SMP: what a player is typing, live, in a bubble above their head (owner 2026-12-26). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.vertex.PoseStack;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import java.util.TreeSet;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Font;
import net.minecraft.client.gui.screens.SmpChatAccess;
import net.minecraft.client.renderer.SubmitNodeCollection;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.util.FormattedCharSequence;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.phys.Vec3;

/**
 * The typing bubble. Out: the chat line as the game has it (keyboard, phone field and controller keyboard all end up in
 * the same box), read once a frame, at most 5 a second, "" the moment it is sent, closed or emptied.
 * <p>
 * Never sent: a line whose first visible character is a slash ({@link #isCommand}, the same rule as smp-polish
 * TypingText, which refuses it again), and everything else in that line until the box has been empty once: taking the
 * slash off "/msg bob secret" must not show the rest of it.
 * <p>
 * In: the server sends the line of players within 32 blocks we may see and clears it when it ends; without news for 3 s
 * it goes. Drawn in the name tag's own pass and only when vanilla draws that tag (so never for an invisible player, under
 * F1, or over your own head), but never through walls. Layout around a head, bottom to top: the name tag; right of it the
 * marks (SmpNameMarks: what they're busy with, then the voice mic); above the tag, centred, the bubble with its tip on
 * the tag. The bubble grows upwards, so it can't touch the others.
 */
public final class SmpTyping {
	private SmpTyping() {}

	/** 0 = on, 1 = only read (yours isn't sent), 2 = off. */
	static int mode;
	static final String[] MODES = {"on", "read", "off"};
	private static final long GAP_MS = 200, REPEAT_MS = 2000, FORGET_MS = 3000;
	private static final int WIDTH = 150, MAX_LINES = 4, PLATE = 0xD0101416, EDGE = 0xFF8FD19E, INK = 0xFFE8E6E1;
	private static final float SCALE = 0.8f;

	private static final class Bubble {
		String text;
		List<FormattedCharSequence> lines;
		int width;
		long heard;
	}

	private static final Map<Integer, Bubble> others = new HashMap<>();
	private static String sent = "";
	private static long sentAt;
	private static boolean quiet;
	private static TreeSet<String> drawn = new TreeSet<>(), drawnLast = new TreeSet<>();

	static void install() {
		EntityRenderer.webNameBubble = SmpTyping::draw;
	}

	private static boolean blank(final int c) {
		int t = Character.getType(c);
		return Character.isWhitespace(c) || Character.isSpaceChar(c) || t == Character.CONTROL || t == Character.FORMAT
			|| t == Character.PRIVATE_USE || t == Character.SURROGATE || t == Character.UNASSIGNED
			|| t == Character.NON_SPACING_MARK || t == Character.ENCLOSING_MARK
			|| c == 0x115F || c == 0x1160 || c == 0x3164 || c == 0xFFA0 || c == 0x2800;
	}

	/** The first thing you can see in the line is a slash (keep equal to smp-polish TypingText.isCommand). */
	static boolean isCommand(final String line) {
		for (int i = 0; i < line.length(); ) {
			int c = line.codePointAt(i);
			i += Character.charCount(c);
			if (c == '§') {
				if (i < line.length() && "0123456789abcdefklmnorxABCDEFKLMNORX".indexOf(line.charAt(i)) >= 0) {
					i++;
				}
				continue;
			}
			if (blank(c)) {
				continue;
			}
			return c == '/' || c == 0xFF0F || c == 0x2215 || c == 0x2044;
		}
		return false;
	}

	/** Every frame (SmpHud.frame). */
	static void frame(final Minecraft mc) {
		drawnLast = drawn;
		drawn = new TreeSet<>();
		String line = mc.player == null || mc.player.isDeadOrDying() ? null : SmpChatAccess.text(mc.gui.screen());
		if (line == null || line.isBlank()) {
			quiet = false;
			line = "";
		} else if (isCommand(line)) {
			quiet = true;
		}
		if (quiet || mode != 0) {
			line = "";
		}
		if (!SmpQolNet.has(SmpQolNet.F_TYPING)) {
			sent = "";
			return;
		}
		long now = System.currentTimeMillis();
		boolean changed = !line.equals(sent);
		if (changed ? line.isEmpty() || now - sentAt >= GAP_MS : !line.isEmpty() && now - sentAt >= REPEAT_MS) {
			final String say = line;
			if (SmpQolNet.send(8, o -> o.writeUTF(say))) {
				sent = say;
				sentAt = now;
			}
		}
	}

	/** The open chat line is a command, or what is left of one. */
	static boolean commandLine() {
		return quiet;
	}

	/** TYPED from the server (SmpQolNet.drain). */
	static void received(final int entityId, final String text) {
		if (text.isEmpty() || mode == 2) {
			others.remove(entityId);
			return;
		}
		Bubble b = others.computeIfAbsent(entityId, k -> new Bubble());
		b.heard = System.currentTimeMillis();
		if (!text.equals(b.text)) {
			b.text = text.length() > 200 ? text.substring(0, 200) : text;
			b.lines = null;
		}
	}

	/** Per connection (SmpQolNet's hello). */
	static void reset() {
		others.clear();
		sent = "";
		sentAt = 0;
	}

	static void setMode(final int m) {
		mode = m;
		if (m == 2) {
			others.clear();
		}
	}

	private static Bubble of(final int entityId) {
		Bubble b = others.get(entityId);
		if (b != null && System.currentTimeMillis() - b.heard > FORGET_MS) {
			others.remove(entityId);
			return null;
		}
		return b;
	}

	/** Their line is over their head: the typing icon beside the name says nothing more. */
	static boolean shows(final Player p) {
		return !others.isEmpty() && of(p.getId()) != null;
	}

	/** EntityRenderer, right after a name tag was submitted; {@code pose} is the entity's, as the tag used it. */
	private static void draw(final SubmitNodeCollection to, final PoseStack pose, final EntityRenderState state, final int offset, final CameraRenderState camera) {
		if (others.isEmpty() || state.nameTagAttachment == null || !(state instanceof AvatarRenderState a)) {
			return;
		}
		Bubble b = of(a.id);
		Minecraft mc = Minecraft.getInstance();
		if (b == null || mc.level == null || mc.gui.hud.isHidden()) {
			return;
		}
		Entity e = mc.level.getEntity(a.id);
		if (!(e instanceof Player p) || p == mc.player) {
			return;
		}
		Font font = mc.font;
		if (b.lines == null) {
			List<FormattedCharSequence> l = font.split(Component.literal(b.text), WIDTH);
			b.lines = l.size() > MAX_LINES ? l.subList(l.size() - MAX_LINES, l.size()) : l;
			b.width = 0;
			for (FormattedCharSequence s : b.lines) {
				b.width = Math.max(b.width, font.width(s));
			}
		}
		pose.pushPose();
		pose.translate(state.nameTagAttachment.x, state.nameTagAttachment.y + 0.5, state.nameTagAttachment.z);
		pose.rotate(camera.orientation);
		SubmitNodeCollection.webNear(pose);
		pose.scale(0.025F, -0.025F, 0.025F);
		pose.translate(0.0F, offset - 3.0F, 0.0F);                       // the tag's plate starts one above its text
		pose.scale(SCALE, SCALE, SCALE);
		// 0 = the tip's lowest row; everything goes up from here
		int light = 15728880;
		float half = Math.max(b.width, 12) / 2.0F + 4.0F, bottom = -4.0F, top = bottom - b.lines.size() * 10 - 5;
		Font.DisplayMode m = Font.DisplayMode.NORMAL;
		to.submitTextBackground(pose, -half, top, half, bottom, PLATE, m, light);
		to.submitTextBackground(pose, -half, bottom, half, bottom + 1, EDGE, m, light);
		to.submitTextBackground(pose, -2.5F, bottom + 1, 2.5F, bottom + 2, EDGE, m, light);
		to.submitTextBackground(pose, -1.5F, bottom + 2, 1.5F, bottom + 3, EDGE, m, light);
		to.submitTextBackground(pose, -0.5F, bottom + 3, 0.5F, bottom + 4, EDGE, m, light);
		float y = top + 3;
		for (FormattedCharSequence s : b.lines) {
			to.submitText(pose, -b.width / 2.0F, y, s, false, Font.DisplayMode.POLYGON_OFFSET, light, INK, 0, 0);
			y += 10;
		}
		pose.popPose();
		drawn.add(p.getGameProfile().name());
	}

	/** Test probe: what we last sent, and the bubbles we have (by name) and drew last frame. */
	static String state() {
		Minecraft mc = Minecraft.getInstance();
		StringBuilder b = new StringBuilder("{\"mode\":\"").append(MODES[mode]).append("\",\"sent\":").append(SmpHud.json(sent))
			.append(",\"quiet\":").append(quiet).append(",\"bubbles\":{");
		boolean first = true;
		if (mc.level != null) {
			for (Player p : mc.level.players()) {
				Bubble u = of(p.getId());
				if (u != null) {
					b.append(first ? "" : ",").append(SmpHud.json(p.getName().getString())).append(":").append(SmpHud.json(u.text));
					first = false;
				}
			}
		}
		b.append("},\"drawn\":[");
		first = true;
		for (String n : drawnLast) {
			b.append(first ? "" : ",").append(SmpHud.json(n));
			first = false;
		}
		return b.append("]}").toString();
	}
}
