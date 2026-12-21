// SMP: a bullet hole (SmpGunFx.impact). Part of the smp overlay, not upstream.
package net.minecraft.client.web.smp;

import net.minecraft.client.Minecraft;
import net.minecraft.client.particle.SingleQuadParticle;
import net.minecraft.client.renderer.texture.TextureAtlasSprite;
import net.minecraft.core.BlockPos;
import net.minecraft.core.Direction;
import net.minecraft.data.AtlasIds;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.block.state.BlockState;

/** A dark spot lying flat on the face that was hit. A particle, so it costs nothing new to draw; gone when its block is. */
final class SmpBulletHole extends SingleQuadParticle {
	private static final int LIFE = 160, FADE = 30;       // ticks
	private final BlockPos on;
	private final BlockState block;
	private final Direction face;

	private SmpBulletHole(final Minecraft mc, final BlockPos on, final BlockState block, final Direction face,
			final double x, final double y, final double z, final TextureAtlasSprite sprite) {
		super(mc.level, x, y, z, sprite);
		this.on = on;
		this.block = block;
		this.face = face;
		this.hasPhysics = false;
		this.gravity = 0;
		this.setParticleSpeed(0, 0, 0);
		this.quadSize = 0.042f;
		this.lifetime = LIFE;
		this.setColor(0.07f, 0.065f, 0.06f);
		this.setAlpha(0.95f);
	}

	static SmpBulletHole make(final Minecraft mc, final BlockPos on, final BlockState block, final Direction face,
			final double x, final double y, final double z) {
		TextureAtlasSprite s = mc.getAtlasManager().getAtlasOrThrow(AtlasIds.PARTICLES).getSprite(Identifier.withDefaultNamespace("generic_7"));
		double out = 0.004 + (System.nanoTime() >> 10 & 7) * 0.0007;      // overlapping holes don't flicker
		// the server's point is a little off the face: put it back on it
		double px = face.getStepX() == 0 ? x : on.getX() + (face.getStepX() > 0 ? 1 + out : -out);
		double py = face.getStepY() == 0 ? y : on.getY() + (face.getStepY() > 0 ? 1 + out : -out);
		double pz = face.getStepZ() == 0 ? z : on.getZ() + (face.getStepZ() > 0 ? 1 + out : -out);
		return new SmpBulletHole(mc, on, block, face, px, py, pz, s);
	}

	@Override
	public void tick() {
		this.xo = this.x;
		this.yo = this.y;
		this.zo = this.z;
		if (this.age++ >= this.lifetime || this.level.getBlockState(this.on) != this.block) {
			this.remove();
			return;
		}
		if (this.age > LIFE - FADE) {
			this.setAlpha(0.95f * (LIFE - this.age) / FADE);
		}
	}

	@Override
	public FacingCameraMode getFacingCameraMode() {
		// a particle's quad faces +Z before it's turned
		return (q, camera, partial) -> q.identity().rotateTo(0, 0, 1, this.face.getStepX(), this.face.getStepY(), this.face.getStepZ());
	}

	@Override
	protected int getLightCoords(final float partial) {
		return net.minecraft.util.LightCoordsUtil.getLightCoords(this.level, this.on.relative(this.face));
	}

	@Override
	protected Layer getLayer() {
		return Layer.TRANSLUCENT;
	}
}
