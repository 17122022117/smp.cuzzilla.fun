// SMP: live player activity: the menu somebody has open, their typing hands, AFK sleepers, "name is typing". Smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.vertex.PoseStack;
import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.SmpChatAccess;
import net.minecraft.client.gui.screens.inventory.SmpEditAccess;
import net.minecraft.client.model.HumanoidModel;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.entity.player.AvatarRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.core.component.DataComponents;
import net.minecraft.core.registries.BuiltInRegistries;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.sounds.SoundEvents;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.entity.Avatar;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.Pose;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemDisplayContext;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.phys.Vec3;

/**
 * The client half of smp-polish LiveNet (smp:qol 12 both ways, the format is written down there).
 * <p>
 * Out: where our mouse is on the open menu (at most ten times a second), how many keys were hit (never which), our switch.
 * In: what others have open; the items in it only if the server lets us read them. {@link SmpLiveBody} moves a body,
 * {@link SmpLivePanel} draws the panel, the flying items and the zZ.
 * <p>
 * Whoever is doing something stronger keeps the game's own pose ({@link #strong}): dead, asleep in a bed, swimming, gliding,
 * driving, drawing a bow, behind a shield. The icon beside the name (SmpActivity) comes back exactly then, or from
 * {@link #PANEL_RANGE} blocks on, where a panel is too small to say anything.
 */
public final class SmpLive {
	static final double PANEL_RANGE = 20;
	static final String[] MODES = {"on", "read", "off"};
	private static final long CURSOR_GAP_MS = 100, CLICK_GAP_MS = 65, KEYS_GAP_MS = 250, FORGET_MS = 3500, WHO_FORGET_MS = 8000;

	/** 0 = on, 1 = only see others, 2 = off. */
	static int mode;
	private static int toldMode = -1;
	private static final Map<Integer, SmpLiveBody> BODIES = new HashMap<>();
	private static boolean installed;
	private static ClientLevel level;

	// what we send
	private static int lastX = Integer.MIN_VALUE, lastY, clicks, keys, textHash;
	private static boolean lastDown, wasLeft, wasRight, counted;
	private static long cursorAt, keysAt;
	private static boolean saidKeys;
	private static Screen textScreen;
	private static final int[] CORNER = new int[2];

	// "name is typing"
	private static List<String> who = List.of();
	private static long whoHeard;
	private static String whoShown = "";
	static int sounds;                                           // tests: how many we played

	private SmpLive() {
	}

	private static void install() {
		installed = true;
		AvatarRenderer.WebRide ride = AvatarRenderer.webRide;     // SmpCarRiders first: it says who sits where
		AvatarRenderer.webRide = new AvatarRenderer.WebRide() {
			@Override
			public void extract(final Avatar a, final AvatarRenderState s, final float partial) {
				if (ride != null) {
					ride.extract(a, s, partial);
				}
				SmpLive.extract(a, s);
			}

			@Override
			public boolean turn(final AvatarRenderState s, final PoseStack ps) {
				return ride != null && ride.turn(s, ps);
			}
		};
		java.util.function.BiConsumer<PlayerModel, AvatarRenderState> pose = PlayerModel.webPose;
		PlayerModel.webPose = (m, s) -> {
			SmpLiveBody b = BODIES.isEmpty() ? null : BODIES.get(s.id);
			if (b != null && b.drawn) {
				b.pose(m, s);
			}
			if (pose != null) {
				pose.accept(m, s);                                // a driver's hands have the last word
			}
		};
		SmpLivePanel.install();
	}

	// ------------------------------------------------------------------ out, every frame

	/** SmpHud.frame, after SmpTyping's (which knows whether the chat line is a command). */
	static void frame(final Minecraft mc) {
		if (!installed) {
			install();
		}
		if (level != mc.level) {                                 // another world: its entity numbers mean somebody else
			level = mc.level;
			BODIES.clear();
			SmpLivePanel.clear();
		}
		if (!SmpQolNet.has(SmpQolNet.F_LIVE)) {
			if (!BODIES.isEmpty()) {
				BODIES.clear();
			}
			toldMode = -1;
			who = List.of();
			return;
		}
		if (toldMode != mode && SmpQolNet.send(12, o -> {
			o.writeByte(0);
			o.writeByte(mode);
		})) {
			toldMode = mode;
			lastX = Integer.MIN_VALUE;
		}
		long now = System.currentTimeMillis();
		if (!BODIES.isEmpty()) {
			BODIES.values().removeIf(b -> {
				if (now - b.heard > FORGET_MS) {                  // (the server repeats every second)
					b.kind = 0;
					b.readable = false;
				}
				b.activity = SmpActivity.idOf(b.id);
				b.sleeping(b.activity == SmpActivity.AWAY && SmpQolNet.has(SmpQolNet.F_SLEEP));
				return b.done();
			});
		}
		if (!who.isEmpty() && now - whoHeard > WHO_FORGET_MS) {
			who = List.of();
		}
		if (mode != 0 || mc.player == null) {
			return;
		}
		Screen s = mc.gui.screen();
		mouse(mc, s, now);
		typed(s, now);
	}

	private static void mouse(final Minecraft mc, final Screen s, final long now) {
		int act = SmpActivity.of(s);
		if (act != SmpActivity.CONTAINER && act != SmpActivity.CRAFTING && act != SmpActivity.INVENTORY && act != SmpActivity.SCREEN) {
			lastX = Integer.MIN_VALUE;
			clicks = 0;
			wasLeft = mc.mouseHandler.isLeftPressed();
			wasRight = mc.mouseHandler.isRightPressed();
			return;
		}
		boolean left = mc.mouseHandler.isLeftPressed(), right = mc.mouseHandler.isRightPressed();
		if (counted) {
			counted = false;                                      // the screen heard the click itself (faster than a frame, too)
		} else if (left && !wasLeft || right && !wasRight) {
			clicks++;
		}
		wasLeft = left;
		wasRight = right;
		double mx = mc.mouseHandler.getScaledXPos(mc.getWindow()), my = mc.mouseHandler.getScaledYPos(mc.getWindow());
		int x, y;
		if (SmpEditAccess.corner(s, CORNER)) {
			x = (int) Math.round(mx) - CORNER[0];
			y = (int) Math.round(my) - CORNER[1];
		} else {                                                  // a dialog: the whole window onto the plain panel (176 x 120)
			x = (int) (mx / Math.max(1, s.width) * 176);
			y = (int) (my / Math.max(1, s.height) * 120);
		}
		boolean down = left || right;
		if (clicks == 0 && x == lastX && y == lastY && down == lastDown || now - cursorAt < (clicks > 0 ? CLICK_GAP_MS : CURSOR_GAP_MS)) {
			return;
		}
		final int cx = Math.max(-500, Math.min(500, x)), cy = Math.max(-500, Math.min(500, y)), n = Math.min(20, clicks);
		if (SmpQolNet.send(12, o -> {
			o.writeByte(1);
			o.writeShort(cx);
			o.writeShort(cy);
			o.writeShort((short) now);
			o.writeByte(n);
			o.writeByte(down ? 1 : 0);
		})) {
			lastX = x;
			lastY = y;
			lastDown = down;
			clicks = 0;
			cursorAt = now;
		}
	}

	/** SmpMouseTweaks: a container screen was clicked (a tap can be over within one frame). */
	public static void pressed() {
		clicks++;
		counted = true;
	}

	/** Counts changes of a text we could show; a command's keystrokes are nobody's business. */
	private static void typed(final Screen s, final long now) {
		String line = SmpChatAccess.text(s);
		boolean edit = SmpEditAccess.writing(s), text = edit || line != null && !line.isBlank() && !SmpTyping.commandLine();
		int h = !text ? 0 : edit ? SmpEditAccess.hash(s) : line.hashCode();
		if (s != textScreen) {
			textScreen = s;
			keys = 0;
			textHash = h;
			if (line != null && text) {
				keys = 1;
			}
		} else if (h != textHash) {
			textHash = h;
			keys = text ? keys + 1 : 0;
		}
		if (!text) {
			keys = 0;
			if (saidKeys && SmpQolNet.send(12, o -> {
				o.writeByte(2);
				o.writeByte(0);
			})) {
				saidKeys = false;
			}
			return;
		}
		if (keys > 0 && now - keysAt >= KEYS_GAP_MS && !SmpActivity.waiting()) {
			final int n = Math.min(40, keys);
			if (SmpQolNet.send(12, o -> {
				o.writeByte(2);
				o.writeByte(n);
			})) {
				keys = 0;
				keysAt = now;
				saidKeys = true;
			}
		}
	}

	// ------------------------------------------------------------------ in

	/** LIVE from the server (SmpQolNet.drain). */
	static void received(final DataInputStream in) throws IOException {
		int op = in.readUnsignedByte();
		if (op == 5) {
			int n = Math.min(8, in.readUnsignedByte());
			List<String> l = new ArrayList<>(n);
			for (int i = 0; i < n; i++) {
				l.add(in.readUTF());
			}
			who = mode == 2 ? List.of() : l;
			whoHeard = System.currentTimeMillis();
			return;
		}
		int id = in.readInt();
		if (mode == 2) {
			return;
		}
		if (op == 0) {
			int kind = in.readUnsignedByte(), rows = in.readUnsignedByte(), flags = in.readUnsignedByte();
			SmpLiveBody b = BODIES.get(id);
			if (kind == 0) {
				if (b != null) {
					b.kind = 0;
					b.readable = false;
				}
				return;
			}
			SmpLiveMenus.Menu m = SmpLiveMenus.of(kind, rows);
			if (m == null) {
				return;
			}
			b = body(id);
			boolean other = b.menu != m || b.kind == 0;
			b.kind = kind;
			b.rows = rows;
			b.menu = m;
			b.heard = System.currentTimeMillis();
			boolean readable = (flags & 1) != 0;
			if (other || !readable) {
				b.empty();                                        // (no longer a friend: gone in this very frame)
			}
			b.readable = readable;
			b.loud = (flags & 4) != 0;
			if (b.loud && (flags & 2) != 0 && kind != SmpLiveMenus.CHEST && kind != SmpLiveMenus.SHULKER) {
				sound(id, SoundEvents.BOOK_PAGE_TURN, 0.16f, 1.25f);        // (a chest has its own lid to hear)
			}
			return;
		}
		SmpLiveBody b = BODIES.get(id);
		switch (op) {
			case 1 -> {
				int n = in.readUnsignedByte();
				for (int i = 0; i < n; i++) {
					int slot = in.readUnsignedByte();
					ItemStack it = item(in);
					if (b != null && b.readable) {
						put(b, slot == 255 ? 90 : slot, it);
					}
				}
			}
			case 2 -> {
				int x = in.readShort(), y = in.readShort(), ms = in.readShort(), n = in.readUnsignedByte(), down = in.readUnsignedByte();
				if (b != null) {
					b.cursor(x, y, ms, n, down != 0);
				}
			}
			case 3 -> body(id).keys(in.readUnsignedByte());
			case 4 -> {
				boolean toPlayer = in.readUnsignedByte() != 0;
				double x = in.readDouble(), y = in.readDouble(), z = in.readDouble();
				SmpLivePanel.fly(id, toPlayer, x, y, z, item(in));
			}
			default -> {
			}
		}
	}

	/** SmpActivity: somebody's id changed (typing, writing, away...). */
	static void activity(final int entity, final int id) {
		if (mode != 2 && SmpQolNet.has(SmpQolNet.F_LIVE)
			&& (id == SmpActivity.TYPING || id == SmpActivity.WRITING || id == SmpActivity.AWAY)) {
			body(entity);
		}
	}

	private static SmpLiveBody body(final int id) {
		return BODIES.computeIfAbsent(id, SmpLiveBody::new);
	}

	/** An item from its look alone (smp-polish LiveLook): what it is, nothing it says. */
	private static ItemStack item(final DataInputStream in) throws IOException {
		String key = in.readUTF();
		if (key.isEmpty()) {
			return ItemStack.EMPTY;
		}
		int count = in.readUnsignedByte(), f = in.readUnsignedByte();
		String model = (f & 2) != 0 ? in.readUTF() : null;
		int wear = (f & 4) != 0 ? in.readUnsignedByte() : -1, colour = (f & 8) != 0 ? in.readInt() : -1;
		Identifier id = Identifier.tryParse("minecraft:" + key);
		ItemStack s = id == null ? ItemStack.EMPTY : new ItemStack(BuiltInRegistries.ITEM.getValue(id), Math.max(1, count));
		if (s.isEmpty()) {
			return ItemStack.EMPTY;
		}
		Identifier look = model == null ? null : Identifier.tryParse(model);
		if (look != null) {
			s.set(DataComponents.ITEM_MODEL, look);
		}
		if ((f & 1) != 0) {
			s.set(DataComponents.ENCHANTMENT_GLINT_OVERRIDE, true);
		}
		if (wear >= 0 && s.getMaxDamage() > 0) {
			s.setDamageValue(wear * s.getMaxDamage() / 255);
		}
		if (colour >= 0) {
			if (s.has(DataComponents.POTION_CONTENTS)) {
				s.set(DataComponents.POTION_CONTENTS, new net.minecraft.world.item.alchemy.PotionContents(java.util.Optional.empty(),
					java.util.Optional.of(colour), List.of(), java.util.Optional.empty()));
			} else {
				s.set(DataComponents.DYED_COLOR, new net.minecraft.world.item.component.DyedItemColor(colour));
			}
		}
		return s;
	}

	private static void put(final SmpLiveBody b, final int slot, final ItemStack it) {
		if (slot < 0 || slot >= b.items.length) {
			return;
		}
		b.stacks[slot] = it.isEmpty() ? null : it;
		if (it.isEmpty()) {
			b.items[slot] = null;
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		if (b.items[slot] == null) {
			b.items[slot] = new net.minecraft.client.renderer.item.ItemStackRenderState();
		}
		mc.getItemModelResolver().updateForTopItem(b.items[slot], it, ItemDisplayContext.GUI, mc.level, null, slot);
	}

	/** Per connection (SmpQolNet's hello). */
	static void reset() {
		BODIES.clear();
		SmpLivePanel.clear();
		who = List.of();
		toldMode = -1;
		saidKeys = false;
		lastX = Integer.MIN_VALUE;
	}

	static void setMode(final int m) {
		mode = m;
		if (m == 2) {
			BODIES.clear();
			SmpLivePanel.clear();
			who = List.of();
		}
	}

	// ------------------------------------------------------------------ bodies

	/** Something the game shows with this body already, that matters more. */
	private static boolean strong(final Avatar a, final AvatarRenderState s) {
		return s.deathTime > 0 || s.hasPose(Pose.SLEEPING) || s.hasPose(Pose.DYING) || s.swimAmount > 0 || s.isFallFlying || s.isAutoSpinAttack
			|| s.isUsingItem || s.isSpectator || s.isInvisible || SmpCarRiders.busy(a.getId());
	}

	private static void extract(final Avatar a, final AvatarRenderState s) {
		SmpLiveBody b = BODIES.isEmpty() ? null : BODIES.get(a.getId());
		if (b == null) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		b.step(s, strong(a, s));
		b.drawn = a != mc.player;
		if (b.kind != 0 && System.currentTimeMillis() - b.reachAt > 150) {
			b.reachAt = System.currentTimeMillis();
			b.reach = room(mc, a, s.bodyRot);
		}
		if (b.free.at > 0.4f && !b.strong) {                      // both hands are busy: what they held is put away meanwhile
			s.rightHandItemState.clear();
			s.leftHandItemState.clear();
			s.rightHandItemStack = s.leftHandItemStack = ItemStack.EMPTY;
			s.rightArmPose = s.leftArmPose = HumanoidModel.ArmPose.EMPTY;
		}
	}

	/** How far out the panel can float before it is in a wall or in the chest itself: 0 (close to the chest) .. 1. */
	private static float room(final Minecraft mc, final Avatar a, final float yaw) {
		double fx = -Math.sin(Math.toRadians(yaw)), fz = Math.cos(Math.toRadians(yaw));
		double far = 1.0;
		for (int i = 0; i < 4; i++) {
			double up = i == 0 ? 1.45 : i == 1 ? 0.72 : 1.1, side = i == 2 ? 0.42 : i == 3 ? -0.42 : 0;
			Vec3 from = new Vec3(a.getX() + fz * side, a.getY() + up, a.getZ() - fx * side);
			var hit = mc.level.clip(new ClipContext(from, from.add(fx, 0, fz), ClipContext.Block.OUTLINE, ClipContext.Fluid.NONE, a));
			if (hit.getType() != net.minecraft.world.phys.HitResult.Type.MISS) {
				far = Math.min(far, hit.getLocation().distanceTo(from));
			}
		}
		return (float) Math.max(0, Math.min(1, (far * 17 - 1.6 - 3.6) / 8));
	}

	static SmpLiveBody bodyOf(final int id) {
		return BODIES.isEmpty() ? null : BODIES.get(id);
	}

	/** The body itself says what this icon would: a panel in their hands, hands on the keys, asleep. */
	static boolean says(final Player p, final int id) {
		SmpLiveBody b = bodyOf(p.getId());
		if (b == null || mode == 2) {
			return false;
		}
		if (id == SmpActivity.AWAY) {
			return SmpQolNet.has(SmpQolNet.F_SLEEP);              // the zZ over the name reaches as far as the icon
		}
		Minecraft mc = Minecraft.getInstance();
		if (b.strong || mc.player == null || p.distanceToSqr(mc.gameRenderer.mainCamera().position()) > PANEL_RANGE * PANEL_RANGE) {
			return false;
		}
		return id == SmpActivity.TYPING || id == SmpActivity.WRITING || b.kind != 0;
	}

	// ------------------------------------------------------------------ sounds (others only: the server never tells us about ourselves)

	static void clicked(final SmpLiveBody b) {
		if (b.loud) {
			sound(b.id, SoundEvents.UI_BUTTON_CLICK.value(), 0.13f, 1.5f);
		}
	}

	private static void sound(final int id, final SoundEvent what, final float volume, final float pitch) {
		Minecraft mc = Minecraft.getInstance();
		Entity e = mc.level == null ? null : mc.level.getEntity(id);
		if (e == null || e == mc.player || mc.player == null || e.distanceToSqr(mc.player) > 12 * 12) {
			return;
		}
		sounds++;
		var random = net.minecraft.util.RandomSource.create();
		mc.getSoundManager().play(new SimpleSoundInstance(what, SoundSource.PLAYERS, volume, pitch + (random.nextFloat() - 0.5f) * 0.16f, random,
			e.getX(), e.getY() + 1.1, e.getZ()));
	}

	// ------------------------------------------------------------------ "name is typing", above our own open chat line

	static String line(final List<String> names, final int dots) {
		if (names.isEmpty()) {
			return "";
		}
		String joined = names.size() == 1 ? names.get(0)
			: String.join(", ", names.subList(0, names.size() - 1)) + " and " + names.get(names.size() - 1);
		String s = joined + (names.size() == 1 ? " is typing" : " are typing");
		return (s.length() > 50 ? "Several people are typing" : s) + ".".repeat(dots);
	}

	private static boolean chatOpen() {
		return !who.isEmpty() && Minecraft.getInstance().gui.screen() instanceof ChatScreen;
	}

	static boolean draw(final GuiGraphicsExtractor g) {
		whoShown = chatOpen() ? line(who, (int) (System.currentTimeMillis() / 400 % 4)) : "";
		if (!whoShown.isEmpty()) {
			g.text(Minecraft.getInstance().font, whoShown, 4, g.guiHeight() - 26, 0xFFE8E6E1, true);
		}
		return false;
	}

	/** Part of the HUD's fingerprint: it is drawn again when the names change and for each dot. */
	static long hash() {
		return chatOpen() ? who.hashCode() * 31L + System.currentTimeMillis() / 400 % 4 + 1 : 0;
	}

	// ------------------------------------------------------------------ tests

	static String state() {
		Minecraft mc = Minecraft.getInstance();
		StringBuilder s = new StringBuilder("{\"mode\":\"").append(MODES[mode]).append("\",\"sounds\":").append(sounds)
			.append(",\"flights\":").append(SmpLivePanel.flights()).append(",\"flown\":").append(SmpLivePanel.flown)
			.append(",\"who\":").append(SmpHud.json(whoShown)).append(",\"bodies\":{");
		boolean first = true;
		if (mc.level != null) {
			for (SmpLiveBody b : BODIES.values()) {
				Entity e = mc.level.getEntity(b.id);
				s.append(first ? "" : ",").append(SmpHud.json(e == null ? "#" + b.id : e.getName().getString())).append(":{\"kind\":").append(b.kind)
					.append(",\"rows\":").append(b.rows).append(",\"open\":").append(two(b.open.at)).append(",\"type\":").append(two(b.type.at))
					.append(",\"sleep\":").append(two(b.sleep.at)).append(",\"typing\":").append(b.typing()).append(",\"strong\":").append(b.strong)
					.append(",\"leap\":").append(two(b.leap)).append(",\"near\":").append(two(b.near.at)).append(",\"panel\":").append(b.shown).append(",\"poked\":").append(b.poked)
					.append(",\"readable\":").append(b.readable).append(",\"cursor\":[").append(Math.round(b.x.at)).append(',').append(Math.round(b.y.at)).append("],\"items\":{");
				first = false;
				boolean f = true;
				for (int i = 0; i < b.stacks.length; i++) {
					if (b.stacks[i] != null) {
						s.append(f ? "" : ",").append('"').append(i == 90 ? "cursor" : String.valueOf(i)).append("\":")
							.append(SmpHud.json(BuiltInRegistries.ITEM.getKey(b.stacks[i].getItem()).getPath() + " x" + b.stacks[i].getCount()));
						f = false;
					}
				}
				s.append("}}");
			}
		}
		return s.append("}}").toString();
	}

	private static float two(final float v) {
		return Math.round(v * 100) / 100f;
	}
}
