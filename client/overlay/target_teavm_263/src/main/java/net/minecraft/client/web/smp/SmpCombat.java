package net.minecraft.client.web.smp;

import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.SmpKeys;
import net.minecraft.client.player.AbstractClientPlayer;
import net.minecraft.core.component.DataComponents;
import net.minecraft.world.entity.ai.attributes.Attributes;
import net.minecraft.world.entity.decoration.ArmorStand;
import net.minecraft.world.entity.player.Player;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.enchantment.Enchantments;
import net.minecraft.world.item.enchantment.ItemEnchantments;
import net.minecraft.world.phys.EntityHitResult;

/**
 * The client half of 1.8 combat (smp overlay; server: smp-polish Combat, docs/COMBAT-PLAN.md).
 *
 * <ul>
 *   <li>Modern swing sounds (strong, weak, crit, knockback, no-damage) are dropped: 1.8 only had the hurt sound. The
 *       sweep sound + particle stay only for a player swinging a Sweeping Edge sword (plain swords never sweep).</li>
 *   <li>Holding touch Attack or the pad's right trigger on a mob or player hits again every 10 ticks: the server's hit
 *       window, so it's never better than clicking, only as good.</li>
 * </ul>
 * Both only while the server runs 1.8 combat: it raises the player's base attack speed (synced), vanilla is 4.
 */
public final class SmpCombat {
	static final long REPEAT_MS = 500;   // the server's 10-tick hit window: as fast as a perfect clicker (owner 2026-12-14, COMBAT-12)
	private static final double LEGACY_SPEED = 20.0;

	private SmpCombat() {
	}

	/**
	 * Minecraft.handleKeybinds hook (review COMBAT-11): an attack click while blocking with a sword is a 1.8 block-hit:
	 * vanilla would drop the click; this lets go of the block, hits, and the held use key blocks again in the same tick.
	 */
	public static boolean blockHit() {
		Minecraft mc = Minecraft.getInstance();
		if (!legacy(mc) || !mc.player.isUsingItem()) {
			return false;
		}
		ItemStack use = mc.player.getUseItem();
		if (!use.is(net.minecraft.tags.ItemTags.SWORDS) || !use.has(DataComponents.BLOCKS_ATTACKS)) {
			return false;
		}
		blockHits++;
		published(blockHits);
		return true;
	}

	private static int blockHits;

	@org.teavm.jso.JSBody(params = "n", script = "window.__smpBlockHits = n;")
	private static native void published(int n);

	static boolean legacy(Minecraft mc) {
		return mc.player != null && mc.player.getAttributeBaseValue(Attributes.ATTACK_SPEED) >= LEGACY_SPEED;
	}

	/** ClientPacketListener hook (sounds + particles): true = don't play / show it. */
	public static boolean drop(String id, double x, double y, double z) {
		Minecraft mc = Minecraft.getInstance();
		if (!legacy(mc)) {
			return false;
		}
		if (id.equals("entity.player.attack.sweep") || id.equals("minecraft:sweep_attack")) {
			return !sweeperNear(mc, x, y, z);
		}
		return id.startsWith("entity.player.attack.");
	}

	private static boolean sweeperNear(Minecraft mc, double x, double y, double z) {
		if (mc.level == null) {
			return true;
		}
		for (AbstractClientPlayer p : mc.level.players()) {
			if (p.distanceToSqr(x, y, z) <= 3.5 * 3.5 && sweeping(p)) {
				return true;
			}
		}
		return false;
	}

	private static boolean sweeping(Player p) {
		ItemStack hand = p.getMainHandItem();
		ItemEnchantments en = hand.get(DataComponents.ENCHANTMENTS);
		if (en == null) {
			return false;
		}
		for (var h : en.keySet()) {
			if (h.is(Enchantments.SWEEPING_EDGE)) {
				return true;
			}
		}
		return false;
	}

	/** Hold-to-repeat for one input (touch, pad): each keeps its own timer. */
	static final class Repeat {
		private boolean was;
		private long last, seen;

		/** Call every frame with the button state, after the first press was clicked. */
		void update(Minecraft mc, KeyMapping attack, boolean down) {
			long now = System.nanoTime() / 1_000_000L;
			if (now - seen > 250) {   // not called for a while (a screen, out of the world): a press now is a fresh one
				was = false;
			}
			seen = now;
			if (!down) {
				was = false;
				return;
			}
			if (!was) {
				was = true;
				last = now;
				return;
			}
			if (now - last >= REPEAT_MS && mc.gui.screen() == null && legacy(mc) && mc.hitResult instanceof EntityHitResult hit
					&& hit.getEntity() instanceof net.minecraft.world.entity.LivingEntity && !(hit.getEntity() instanceof ArmorStand)) {
				SmpKeys.click(attack);
				last = now;
			}
		}
	}
}
