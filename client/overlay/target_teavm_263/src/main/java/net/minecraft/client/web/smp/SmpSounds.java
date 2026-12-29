// SMP: which sounds matter when all slots are taken (a firefight has more shots than the browser plays at once).
// Part of the smp overlay, not upstream.
package net.minecraft.client.web.smp;

import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SoundInstance;

public final class SmpSounds {
	public static final Rank PLAIN = new Rank(1, 0, Long.MAX_VALUE, false);
	/** Tests: sounds cut short for a more important one. */
	public static int stolen;
	private static Rank next = PLAIN;

	private SmpSounds() {
	}

	/** loop: never cut short, the engine wouldn't start it again (elytra wind, minecarts, the hum under water).
	 *  Higher = keep. A gunshot sinks while it plays: its tail gives way to a new shot. Others don't: a footstep may not
	 *  end a raid horn because the horn is long. */
	public record Rank(int group, float loud, long since, boolean loop) {
		public float now() {
			float age = since == Long.MAX_VALUE ? 0 : (System.currentTimeMillis() - since) / 1000f;
			// 0.3 s in, a gunshot is only its echo: it counts like any other sound
			return (group > 1 && age > 0.3f ? 1 : group) * 10 + Math.min(9, loud * 5) - (group > 1 ? Math.min(8, age * 4) : 0);
		}
	}

	/** SoundEngine, right before it asks for a slot. Groups: 3 your own (not placed in the world), 2 someone's gun, 1 the rest. */
	static void rank(final SoundInstance s, final float volume, final float range) {
		float near = 1;
		Minecraft mc = Minecraft.getInstance();
		boolean placed = !s.isRelative() && s.getAttenuation() == SoundInstance.Attenuation.LINEAR;
		if (placed && mc.gameRenderer != null) {
			double d = Math.sqrt(mc.gameRenderer.mainCamera().position().distanceToSqr(s.getX(), s.getY(), s.getZ()));
			near = (float) Math.max(0, 1 - d / Math.max(1, range));
		}
		boolean gun = "smpguns".equals(s.getIdentifier().getNamespace());
		next = new Rank(gun ? placed ? 2 : 3 : 1, volume * near, System.currentTimeMillis(), s.isLooping());
	}

	/** The rank of the sound now asking (Library.acquireChannel), used once. */
	public static Rank take() {
		Rank r = next;
		next = PLAIN;
		return r;
	}
}
