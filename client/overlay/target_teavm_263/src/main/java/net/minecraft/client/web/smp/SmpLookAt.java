// SMP: the look-at panel (Jade / WTHIT style; owner 2026-12-10). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import fun.cuzzilla.smp.cars.physics.CarNames;
import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.core.BlockPos;
import net.minecraft.world.entity.AgeableMob;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.block.Block;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.CocoaBlock;
import net.minecraft.world.level.block.CropBlock;
import net.minecraft.world.level.block.NetherWartBlock;
import net.minecraft.world.level.block.PitcherCropBlock;
import net.minecraft.world.level.block.SaplingBlock;
import net.minecraft.world.level.block.StemBlock;
import net.minecraft.world.level.block.SweetBerryBushBlock;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.IntegerProperty;
import net.minecraft.world.level.block.state.properties.Property;
import net.minecraft.world.phys.BlockHitResult;
import net.minecraft.world.phys.EntityHitResult;
import net.minecraft.world.phys.HitResult;

/**
 * What you look at, top-left: the block or mob, its icon, and what the client already knows about it: growth of
 * crops and saplings, composter / honey / cake / anchor levels, redstone power, a note block's note, whether your tool
 * gets its drops; a mob's health (not players': no PvP edge), baby or adult. Nothing hidden (no container contents).
 */
public final class SmpLookAt {
	private static final int GREY = -6250336, GREEN = -7351906, RED = -4173747, WHITE = -1;
	private static ItemStack icon = ItemStack.EMPTY;
	private static String title = "";
	private static final List<String> lines = new ArrayList<>();
	private static final List<Integer> colors = new ArrayList<>();
	private static long lastKey = Long.MIN_VALUE, hash;

	private SmpLookAt() {
	}

	static void frame(final Minecraft mc) {
		ask(mc);
		// the same thing looked at with the same item in hand: nothing to recompute (review CMAP-10); a server answer
		// (QoL batch 4: breeding, owner, chest contents) changes the key too
		long k = key(mc);
		if (k != Long.MIN_VALUE && serverKey != Long.MIN_VALUE) {
			k = k * 31 + SmpQolNet.lookVersion();
		}
		if (k == lastKey && k != Long.MIN_VALUE) {
			return;
		}
		lastKey = k;
		build(mc);
		long h = title.hashCode();
		for (int i = 0; i < lines.size(); i++) {
			h = h * 31 + lines.get(i).hashCode() * 7L + colors.get(i);
		}
		hash = h * 31 + System.identityHashCode(icon.getItem());
	}

	/** What the server is asked about (Long.MIN_VALUE = nothing): animals and pets, chests the server may peek into. */
	private static long serverKey = Long.MIN_VALUE;
	private static BlockState askedState;
	private static BlockPos askedPos;

	private static void ask(final Minecraft mc) {
		serverKey = Long.MIN_VALUE;
		HitResult hit = mc.hitResult;
		if (hit instanceof EntityHitResult eh && hit.getType() == HitResult.Type.ENTITY) {
			Entity e = eh.getEntity();
			if ((e instanceof net.minecraft.world.entity.animal.Animal || e instanceof net.minecraft.world.entity.OwnableEntity)
				&& !e.isInvisibleTo(mc.player)) {
				serverKey = SmpQolNet.lookKey(0, e.getId(), 0, 0, 0);
				SmpQolNet.wantLook(0, e.getId(), 0, 0, 0);
			}
		} else if (hit instanceof BlockHitResult b && hit.getType() == HitResult.Type.BLOCK && SmpQolNet.has(SmpQolNet.F_PEEK)) {
			Block blk = mc.level.getBlockState(b.getBlockPos()).getBlock();
			if (blk instanceof net.minecraft.world.level.block.ChestBlock || blk instanceof net.minecraft.world.level.block.BarrelBlock
				|| blk instanceof net.minecraft.world.level.block.ShulkerBoxBlock) {
				BlockPos p = b.getBlockPos();
				BlockState st = mc.level.getBlockState(p);
				if (st != askedState && p.equals(askedPos)) {
					SmpQolNet.forgetLook();                          // a chest became a barrel: never its old contents
				}
				askedState = st;
				askedPos = p.immutable();
				serverKey = SmpQolNet.lookKey(1, 0, p.getX(), p.getY(), p.getZ());
				SmpQolNet.wantLook(1, 0, p.getX(), p.getY(), p.getZ());
			}
		}
	}

	/** What decides the panel: the block (position + state + our display on it) or the mob (id + health), and the item in hand. */
	private static long key(final Minecraft mc) {
		HitResult hit = mc.hitResult;
		long held = System.identityHashCode(mc.player.getMainHandItem().getItem());
		if (hit instanceof BlockHitResult b && hit.getType() == HitResult.Type.BLOCK) {
			// + our custom block's display: it arrives a tick after the block, and the panel must not keep the base's name
			ItemStack look = smpLook(mc, b.getBlockPos());
			return b.getBlockPos().asLong() * 31 + System.identityHashCode(mc.level.getBlockState(b.getBlockPos())) * 17L + held
					+ (look == null ? 0 : look.getHoverName().getString().hashCode() * 13L)
					+ (SmpTvNet.isTv(b.getBlockPos(), mc.level.getBlockState(b.getBlockPos())) ? 1 : 0);      // (known a moment after its blocks)
		}
		if (hit instanceof EntityHitResult eh && hit.getType() == HitResult.Type.ENTITY) {
			Entity e = eh.getEntity();
			long h = e.getId() * 1_000_003L + (e.isInvisibleTo(mc.player) ? 1 : 0);
			if (e instanceof net.minecraft.world.entity.Interaction || hit instanceof SmpCarPick.CarHit) {    // a car (its box or its picture): named from outside only
				h = h * 31 + SmpCarNet.myCar + held * 7L;
			}
			if (e instanceof LivingEntity le) {
				h = h * 31 + Float.floatToIntBits(le.getHealth()) + Float.floatToIntBits(le.getMaxHealth()) * 7L;
			}
			if (e instanceof AgeableMob am) {
				h = h * 31 + (am.isBaby() ? 1 : 2);
			}
			return h * 31 + e.getDisplayName().getString().hashCode();
		}
		return 0;
	}

	/** The panel's content, for webcraft's HUD cache fingerprint. */
	static long hash() {
		Minecraft mc = Minecraft.getInstance();
		return covered(mc) || title.isEmpty() ? 0 : hash * 31 + top(mc, mc.getWindow().getGuiScaledWidth(), mc.getWindow().getGuiScaledHeight());
	}

	// ------------------------------------------------------------------ boss bars
	/** The names over the boss bars that show, in the order they are drawn. */
	private static final java.util.Map<java.util.UUID, net.minecraft.network.chat.Component> bars = new java.util.LinkedHashMap<>();
	private static boolean below;

	/** Every boss bar packet, after the game took it; null = left the server. */
	static void bossBar(final net.minecraft.network.protocol.game.ClientboundBossEventPacket packet) {
		if (packet == null) {
			bars.clear();
			return;
		}
		packet.dispatch(new net.minecraft.network.protocol.game.ClientboundBossEventPacket.Handler() {
			@Override
			public void add(final java.util.UUID id, final net.minecraft.network.chat.Component name, final float progress,
				final net.minecraft.world.BossEvent.BossBarColor color, final net.minecraft.world.BossEvent.BossBarOverlay overlay,
				final boolean dark, final boolean music, final boolean fog) {
				bars.put(id, name);
			}

			@Override
			public void remove(final java.util.UUID id) {
				bars.remove(id);
			}

			@Override
			public void updateName(final java.util.UUID id, final net.minecraft.network.chat.Component name) {
				bars.replace(id, name);
			}
		});
	}

	/**
	 * The panel's top edge. In the corner; below the boss bars when it would lie on one or on its name (a raid's countdown was cut, owner's
	 * pictures 12-29). Once below, it stays there until there is clearly room: a countdown's width changes every second.
	 */
	private static int top(final Minecraft mc, final int width, final int height) {
		if (bars.isEmpty()) {
			below = false;
			return 4;
		}
		int right = 4 + panelWidth(mc), left = width, down = SmpTouch.bossDown(width), y = 12 + down;     // (a phone's top row pushes the bars down)
		for (net.minecraft.network.chat.Component name : bars.values()) {
			left = Math.min(left, width / 2 - Math.max(91, (mc.font.width(name) + 1) / 2));
			y += 19;                                              // (vanilla: name, bar, next; none below a third of the screen)
			if (y - down >= height / 3) {
				break;
			}
		}
		below = right + (below ? 14 : 3) > left;
		return below ? y - 19 + 5 + 4 : 4;
	}

	private static int panelWidth(final Minecraft mc) {
		int w = mc.font.width(title);
		for (String l : lines) {
			w = Math.max(w, mc.font.width(l));
		}
		return (icon.isEmpty() ? 0 : 20) + w + 8;
	}

	/** A menu is open: the HUD still draws behind it, and the panel lay over a dialog's title and the phone's back
	 *  button (chest shops, 12-26). The chat is typed at the bottom, so it keeps the panel. */
	private static boolean covered(final Minecraft mc) {
		net.minecraft.client.gui.screens.Screen s = mc.gui.screen();
		return s != null && !(s instanceof net.minecraft.client.gui.screens.ChatScreen);
	}

	private static void build(final Minecraft mc) {
		lines.clear();
		colors.clear();
		title = "";
		icon = ItemStack.EMPTY;
		HitResult hit = mc.hitResult;
		if (hit instanceof BlockHitResult b && hit.getType() == HitResult.Type.BLOCK) {
			BlockPos pos = b.getBlockPos();
			BlockState s = mc.level.getBlockState(pos);
			if (s.isAir() || s.is(Blocks.BARRIER)) {     // a wall nobody sees has no name either (the duel pit's rim, 12-30)
				return;
			}
			title = s.getBlock().getName().getString();
			icon = s.getBlock().asItem() == Items.AIR ? ItemStack.EMPTY : new ItemStack(s.getBlock().asItem());
			ItemStack look = smpLook(mc, pos);
			if (look == null) {
				look = SmpTvNet.part(pos, s);                     // a TV, its cable, a plastic block: not what they are made of
			}
			if (look != null && look.get(net.minecraft.core.component.DataComponents.CUSTOM_NAME) != null) {
				title = look.getHoverName().getString();          // our custom blocks: "Gunsmith's Bench", not the base
				icon = look;
			}
			for (Property<?> p : s.getProperties()) {
				String n = p.getName();
				if (!(p instanceof IntegerProperty ip)) {
					continue;
				}
				int v = s.getValue(ip), max = ip.getPossibleValues().stream().mapToInt(Integer::intValue).max().orElse(1);
				Block blk = s.getBlock();
				switch (n) {
					// "age" is growth only on crops (on sugar cane, cactus, fire, kelp, vines it's a timer); a sapling's
					// "stage" 1 means its next growth tick makes a tree (bamboo's means it stopped growing: not shown)
					case "age" -> {
						if (crop(blk)) {
							add(v >= max ? "mature" : "growth " + (v * 100 / Math.max(1, max)) + " %", v >= max ? GREEN : WHITE);
						}
					}
					case "stage" -> {
						if (blk instanceof SaplingBlock) {
							add(v >= max ? "about to grow" : "growing", WHITE);
						}
					}
					case "level" -> {
						if (s.is(Blocks.COMPOSTER)) {                          // not the translated name: any language
							add("compost " + v + "/8" + (v >= 8 ? " · ready" : ""), v >= 8 ? GREEN : WHITE);
						}
					}
					case "honey_level" -> add("honey " + v + "/5" + (v >= 5 ? " · ready" : ""), v >= 5 ? GREEN : WHITE);
					case "bites" -> add((7 - v) + " slices left", WHITE);
					case "charges" -> add("charges " + v + "/4", WHITE);
					case "power" -> add("power " + v, v > 0 ? RED : GREY);
					case "note" -> add("note " + noteName(v) + " (" + v + ")", WHITE);   // review CMAP-20
					case "delay" -> add("delay " + v + " ticks", WHITE);
					case "moisture" -> add(v >= 7 ? "wet" : "dry", WHITE);
					default -> {
					}
				}
			}
			// Our own blocks (mailbox, Gunsmith's Bench, ...) sit on a base block (smooth stone, polished deepslate) whose
			// vanilla rule is "pickaxe or no drop", but the server hands their item back whatever broke them: "needs a
			// better tool" was wrong there (a mailbox owner takes it down by hand). No tool line for them.
			if (s.requiresCorrectToolForDrops() && look == null) {
				boolean ok = mc.player.hasCorrectToolForDrops(s);
				add(ok ? "✔ your tool gets the drop" : "✘ needs a better tool", ok ? GREEN : RED);
			}
		} else if (hit instanceof EntityHitResult eh && hit.getType() == HitResult.Type.ENTITY
			&& !eh.getEntity().isInvisibleTo(mc.player)) {             // an invisible player or mob stays unnamed
			Entity e = eh.getEntity();
			if (e instanceof net.minecraft.world.entity.Interaction || hit instanceof SmpCarPick.CarHit) {    // a car's click box or picture: the car, not "Interaction"
				String car = SmpCarNet.myCar != 0 ? null : SmpCarNet.modelAt(eh.getLocation().x, eh.getLocation().y, eh.getLocation().z);
				if (car != null) {
					title = CarNames.name(car);
					if (CarNames.kind(car) != null) {
						add(CarNames.kind(car), GREY);
					}
					// (what the server does with that click: fuel in the hand goes into the tank, CarRules.fuelUnits)
					ItemStack hand = mc.player.getMainHandItem();
					boolean fuel = (hand.is(net.minecraft.world.item.Items.COAL) || hand.is(net.minecraft.world.item.Items.CHARCOAL)
						|| hand.is(net.minecraft.world.item.Items.BLAZE_ROD) || hand.is(net.minecraft.world.item.Items.COAL_BLOCK))
						&& !hand.has(net.minecraft.core.component.DataComponents.CUSTOM_NAME);
					add(fuel ? "right-click to refuel" : "right-click to get in", WHITE);
					if (fuel) {
						add("empty hand to get in", GREY);
					}
				}
				return;
			}
			title = e.getDisplayName().getString();
			if (e instanceof LivingEntity le && !(e instanceof Player)) {
				add("❤ " + (int) Math.ceil(le.getHealth()) + "/" + (int) Math.ceil(le.getMaxHealth()), RED);
			}
			if (e instanceof AgeableMob am && am.isBaby()) {
				add("baby", WHITE);
			}
			// horses & co: the attributes are synced to every client already (review CMAP-20; same maths as smp-polish HorseMath)
			if (e instanceof net.minecraft.world.entity.animal.equine.AbstractHorse h) {
				double speed = h.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.MOVEMENT_SPEED) * 42.157787584;
				String line = one(speed) + " blocks/s";
				if (!(e instanceof net.minecraft.world.entity.animal.equine.Llama) && !(e instanceof net.minecraft.world.entity.animal.camel.Camel)) {
					double s = h.getAttributeValue(net.minecraft.world.entity.ai.attributes.Attributes.JUMP_STRENGTH);
					line += " · jumps " + one(Math.max(0, -0.1817584952 * s * s * s + 3.689713992 * s * s + 2.128599134 * s - 0.343930367));
				}
				add(line, WHITE);
			}
		}
		if (!title.isEmpty() && serverKey != Long.MIN_VALUE) {
			List<String> more = SmpQolNet.lookLines(serverKey);
			if (more != null) {
				for (String l : more) {
					add(l, l.equals("empty") || l.startsWith("and ") ? GREY : WHITE);
				}
			}
		}
	}

	private static final String[] NOTES = {"F#", "G", "G#", "A", "A#", "B", "C", "C#", "D", "D#", "E", "F"};

	/**
	 * Our custom blocks (smp-polish: the Gunsmith's Bench, the chunk loader) are a vanilla block wearing an item display
	 * of an smp: model; that display's item, or null for a plain block.
	 */
	static ItemStack smpLook(final Minecraft mc, final BlockPos pos) {
		for (net.minecraft.world.entity.Display.ItemDisplay d : mc.level.getEntitiesOfClass(
				net.minecraft.world.entity.Display.ItemDisplay.class, new net.minecraft.world.phys.AABB(pos).inflate(0.1))) {
			ItemStack it = d.getSlot(0).get();
			net.minecraft.resources.Identifier m = it == null ? null : it.get(net.minecraft.core.component.DataComponents.ITEM_MODEL);
			if (m != null && "smp".equals(m.getNamespace()) && d.blockPosition().equals(pos)) {
				return it;
			}
		}
		return null;
	}

	/** A note block's note as a name: 0 = F#3, 6 = C4, 24 = F#5. */
	static String noteName(final int v) {
		return NOTES[Math.floorMod(v, 12)] + (3 + (v + 6) / 12);
	}

	/** One decimal, dot separator (no String.format: any locale, and lighter in the web build). */
	static String one(final double v) {
		long t = Math.round(v * 10);
		return (t / 10) + "." + Math.abs(t % 10);
	}

	private static boolean crop(final Block b) {
		return b instanceof CropBlock || b instanceof StemBlock || b instanceof NetherWartBlock || b instanceof CocoaBlock
			|| b instanceof SweetBerryBushBlock || b instanceof PitcherCropBlock;
	}

	private static void add(final String s, final int c) {
		lines.add(s);
		colors.add(c);
	}

	/** Where it was drawn last, GUI px ("x,y,w,h"), empty while it isn't: for the HUD state the tests read. */
	private static String box = "";

	static boolean draw(final GuiGraphicsExtractor g) {
		Minecraft mc = Minecraft.getInstance();
		box = "";
		if (title.isEmpty() || covered(mc) || SmpTouch.barBottom >= 0 && SmpCarNet.myCar != 0) {   // (a phone's car panel is there)
			return false;
		}
		int x = 4, y = top(mc, g.guiWidth(), g.guiHeight()), iconW = icon.isEmpty() ? 0 : 20, w = panelWidth(mc) - iconW - 8;
		int h = 6 + 10 + lines.size() * 10;
		// a phone's top buttons (pause, chat, ...) are page elements over the game: a panel long enough to reach them
		// goes below them
		int bar = SmpTouch.topBar(g.guiWidth());
		if (bar >= 0 && x + iconW + w + 8 > bar / 10000 - 2) {
			y = Math.max(y, bar % 10000 + 4);
		}
		int bh = Math.max(h, iconW > 0 ? 24 : 0);
		SmpHudKit.panel(g, x, y, x + iconW + w + 8, y + bh);   // the HUD kit's frame
		box = x + "," + y + "," + (iconW + w + 8) + "," + bh;
		if (!icon.isEmpty()) {
			g.item(icon, x + 3, y + 3);
		}
		g.text(mc.font, title, x + 4 + iconW, y + 4, WHITE);
		for (int i = 0; i < lines.size(); i++) {
			g.text(mc.font, lines.get(i), x + 4 + iconW, y + 14 + i * 10, colors.get(i));
		}
		return true;
	}

	static String state() {
		StringBuilder b = new StringBuilder("{\"title\":").append(SmpHud.json(title)).append(",\"lines\":[");
		for (int i = 0; i < lines.size(); i++) {
			b.append(i > 0 ? "," : "").append(SmpHud.json(lines.get(i)));
		}
		return b.append("],\"box\":").append(SmpHud.json(box)).append("}").toString();
	}
}
