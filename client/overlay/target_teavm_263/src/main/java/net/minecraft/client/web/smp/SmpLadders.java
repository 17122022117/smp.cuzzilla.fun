package net.minecraft.client.web.smp;

import net.minecraft.client.player.LocalPlayer;
import net.minecraft.world.entity.LivingEntity;
import net.minecraft.world.level.block.Blocks;

/**
 * QoL batch 4 #21 (docs/QOL4-PLAN.md): climbing a ladder is faster while not sneaking. The speeds are in the
 * LivingEntity patch (client/apply_smp.py); this decides when they apply: only our own player, only on a ladder (vines,
 * scaffolding and the rest stay vanilla), not sneaking (sneaking holds you as in vanilla), not flying, and only while
 * the server has the feature on (smp:qol FEATURES bit 16: off in the museum or by config).
 */
public final class SmpLadders {
	private SmpLadders() {}

	public static void install() {
		LivingEntity.webFastLadder = SmpLadders::fast;
	}

	static boolean fast(LivingEntity e) {
		return e instanceof LocalPlayer p && SmpQolNet.has(SmpQolNet.F_LADDER) && !p.isShiftKeyDown()
			&& !p.getAbilities().flying && p.getInBlockState().is(Blocks.LADDER);
	}
}
