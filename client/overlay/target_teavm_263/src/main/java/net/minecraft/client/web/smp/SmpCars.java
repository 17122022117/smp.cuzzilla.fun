// SMP cars (docs/CARS-PLAN.md § Client). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.vertex.PoseStack;
import com.mojang.blaze3d.vertex.VertexConsumer;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.Collection;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientLevel;
import net.minecraft.client.renderer.LevelRenderer;
import net.minecraft.client.renderer.SubmitNodeCollector;
import net.minecraft.client.renderer.rendertype.RenderType;
import net.minecraft.client.renderer.rendertype.SmpRenderTypes;
import net.minecraft.client.renderer.state.level.CameraRenderState;
import net.minecraft.client.renderer.texture.OverlayTexture;
import net.minecraft.core.BlockPos;
import net.minecraft.resources.Identifier;
import net.minecraft.world.level.LightLayer;
import net.minecraft.world.phys.AABB;
import org.joml.Matrix4f;
import org.joml.Quaternionf;
import org.joml.Vector3f;

/**
 * Cars in the world. Whoever knows where a car is (the smp:car channel, the driving client, the lab) keeps it here:
 *
 * <pre>
 * SmpCars.Car c = SmpCars.put(id, "diplomat", "Black");   // again = change car or paint
 * c.pose(x, y, z, rotation);                              // every frame: the MODEL origin, see § Client
 * SmpCarVars v = c.vars();                                // null until the car's files are here
 * if (v != null) { v.speed = ...; v.wheelSpin[0] = ...; v.headlight = true; }
 * c.sit(seat, entityId);                                  // who sits where; -1 = nobody
 * c.health(0.4);                                          // smokes under a half
 * SmpCars.remove(id);
 * </pre>
 *
 * The rest happens here: files, animations, light, lamps, shadow, smoke, riders.
 */
public final class SmpCars {
	private static final Map<Integer, Car> CARS = new LinkedHashMap<>();
	private static final double FAR = 192;            // blocks: past any view distance the server sends cars at
	private static ClientLevel world;
	private static final long T0 = System.nanoTime();
	static double frozenAt = Double.NaN;              // the lab stops time to compare pictures

	private SmpCars() {
	}

	public static void install() {
		var before = LevelRenderer.webWorldSubmit;    // SmpTv
		LevelRenderer.webWorldSubmit = (collector, cam) -> {
			if (before != null) {
				before.accept(collector, cam);
			}
			submit(collector, cam);
		};
		SmpCarRiders.install();
	}

	// ------------------------------------------------------------------------------------------------- the cars there are
	public static Car put(final int id, final String carId, final String paint) {
		Car c = CARS.get(id);
		if (c == null || !c.carId.equals(carId)) {
			if (c != null) {
				remove(id);
			}
			c = new Car(id, carId);
			CARS.put(id, c);
		}
		c.paint = paint;
		return c;
	}

	public static Car get(final int id) {
		return CARS.get(id);
	}

	public static Collection<Car> all() {
		return CARS.values();
	}

	public static void remove(final int id) {
		Car c = CARS.remove(id);
		if (c != null) {
			c.glow.clear(world);
			SmpCarRiders.leave(c);
		}
	}

	public static void clear() {
		for (Integer id : CARS.keySet().toArray(new Integer[0])) {
			remove(id);
		}
		SmpCarSkid.clear();
	}

	/** Time for animations, in ticks (20 a second) with the part in between: the page's own clock, so a door never
	 *  stutters with the server's. */
	static double ticks() {
		return Double.isNaN(frozenAt) ? (System.nanoTime() - T0) / 50e6 : frozenAt;
	}

	/**
	 * The frame's own clock (the driving side's seam, § Client): read once per frame at first use, so the camera, which
	 * is placed before the cars are drawn, and the draw pose the car from the same moment. SmpLock calls frame() after
	 * each runFrame, which starts the next frame.
	 */
	private static long frameNo;
	private static double frameTicks = Double.NaN;

	static double frameClock() {
		if (Double.isNaN(frameTicks)) {
			frameTicks = ticks();
		}
		return frameTicks;
	}

	/** Every frame (SmpLock). */
	static void frame() {
		frameNo++;
		frameTicks = Double.NaN;
		Minecraft mc = Minecraft.getInstance();
		if (mc.level != world) {                      // left, or another dimension: whoever owns the cars puts them again
			clear();
			world = mc.level;
		}
		if (world == null || mc.player == null) {
			return;
		}
		SmpCarPack.frame();
		SmpCarLabHook.frame();
	}

	// ----------------------------------------------------------------------------------------------------------- a car
	/** The seat number of the trunk (car.json's trunk_seat), apart from the seats. */
	public static final int TRUNK = SmpCarDef.TRUNK;

	public static final class Car {
		public final int id;
		public final String carId;
		String paint;
		public double x, y, z;                        // where the model's origin is: the rear axle's centre at hub height
		public final Quaternionf rot = new Quaternionf();   // model axes (+x left, +y up, +z forward) to the world's
		double health = 1;
		SmpCarDef def;
		SmpCarScene scene;
		private SmpCarVars vars;
		int[] riders;                                 // entity id per seat, 0 = nobody
		int trunkRider;                               // who lies in the trunk, 0 = nobody
		boolean trunkOpen;                            // the lid is open (someone has the trunk menu open)
		final SmpCarGlow glow = new SmpCarGlow();
		int variant;
		/** 1 solid ... 0 not there: a car that goes through ours, close by (SmpCarNet.ghost). */
		float ghost = 1;
		boolean posed;                                // its scene is from this or an earlier frame, not empty
		long readyFrame = -1;                         // the frame its variables were stepped and its scene posed for
		private long smokeTick;
		boolean failed;
		boolean labFresh, settled, noWheel;          // the lab (SmpCarLabHook)
		boolean noShadow;                                 // the lab: the same picture without the shadow
		boolean noMasks;                                  // the lab: every triangle, as before the drawn-triangle masks
		String twin;                                      // the lab: an object drawn twice over itself (a planted z-fight)
		int twinLayer;                                    // ... the copy this many layers up (0: the fight, 1: held apart)
		java.util.Set<String> hide;                       // the lab: objects left out by name (which one a flicker is in)
		// this frame
		final Matrix4f base = new Matrix4f();         // model space to camera-relative world space
		private final float[] light = new float[4];   // block and sky light (0..240) at the tail, then at the nose
		private final List<Run> runs = new ArrayList<>();

		Car(final int id, final String carId) {
			this.id = id;
			this.carId = carId;
		}

		public void pose(final double x, final double y, final double z, final Quaternionf rot) {
			this.x = x;
			this.y = y;
			this.z = z;
			this.rot.set(rot);
		}

		/** Null until the car's files are here (then it isn't drawn either). */
		public SmpCarVars vars() {
			if (def == null) {
				SmpCarDef d = SmpCarPack.def(carId);
				if (d == null || d == SmpCarPack.BROKEN) {
					return null;
				}
				vars = new SmpCarVars(d);
				scene = new SmpCarScene(d);
				riders = riders == null ? new int[d.seats.length] : Arrays.copyOf(riders, d.seats.length);
				def = d;
				if (trunkOpen && d.trunkLid != null) {
					vars.switches.put(d.trunkLid, 1.0);
				}
				if (!Double.isNaN(odometerStart)) {
					vars.odometer(odometerStart / 1000);
				}
			}
			return vars;
		}

		private double odometerStart = Double.NaN;

		/**
		 * The car's odometer as the server stored it (S_ADD, blocks): from here this client counts on by itself while the
		 * car is in view (the packs' own modifier from speed). Can come before the car's files.
		 */
		public void odometerStart(final double blocks) {
			odometerStart = blocks;
			if (vars != null) {
				vars.odometer(blocks / 1000);
			}
		}

		/** Starts over: new variables, clocks and modifiers (the car's files stay). */
		void restart() {
			def = null;
			vars = null;
			posed = false;
			settled = false;
			riders = null;
			trunkRider = 0;
			trunkOpen = false;
			SmpCarRiders.leave(this);
		}

		/** A rider's eyes above the seat's point (the seat's scale is the rider's). */
		public float eyes(final int seat) {
			if (seat == TRUNK) {                      // lying: a standing player's eyes along the slot's up
				return vars() == null || def.trunk == null ? SmpCarRiders.STANDING_EYES : SmpCarRiders.STANDING_EYES * def.trunk.scale[1];
			}
			return vars() == null ? SmpCarRiders.EYES : SmpCarRiders.EYES * def.seats[seat].scale[1];
		}

		/** The car's own animated description (seats, wheels, sizes); null until its files are here. */
		public SmpCarDef def() {
			return vars() == null ? null : def;
		}

		public void health(final double share) {
			health = share;
		}

		/**
		 * Who lies in the trunk (an entity id, or -1), on the cars that have one (car.json's trunk_seat). With the lid
		 * closed nobody else sees them, name tag and all.
		 */
		public void sitTrunk(final int entity) {
			trunkRider = Math.max(0, entity);
			SmpCarRiders.changed(this);
		}

		/** The trunk lid is open (the server's state bit): drawn open, and whoever lies inside is seen and lit. */
		public void trunkOpen(final boolean open) {
			trunkOpen = open;
			if (vars != null && def.trunkLid != null) {
				vars.switches.put(def.trunkLid, open ? 1.0 : 0.0);
			}
		}

		public boolean hasTrunkSeat() {
			return vars() != null && def.trunk != null;
		}

		/** Who sits in seat {@code seat} (car.json's order, the driver's first): an entity id, or -1. */
		public void sit(final int seat, final int entity) {
			if (riders == null) {
				riders = new int[seat + 1];
			} else if (riders.length <= seat) {
				riders = Arrays.copyOf(riders, seat + 1);
			}
			riders[seat] = Math.max(0, entity);
			SmpCarRiders.changed(this);
		}

		/**
		 * Steps the variables (surroundings, the pack's per-tick modifiers at the frame's clock) and poses the scene for
		 * this frame, once: the draw then skips those steps, so a camera put on {@link #seat} / {@link #eyes} after
		 * ready() sees the very pose that is drawn. Harmless to call again in the same frame. False: not loaded yet.
		 */
		public boolean ready() {
			SmpCarVars v = vars();
			if (v == null || world == null) {
				return false;
			}
			if (readyFrame != frameNo) {
				surroundings(this, v);
				v.advance(frameClock());
				scene.pose(v);
				posed = true;
				readyFrame = frameNo;
			}
			return true;
		}

		/** The seat's point in the world as last drawn, and in {@code turn} (if given) which way it faces. A rider's hips
		 *  are there; their eyes {@link #eyes} above it. */
		public boolean seat(final int seat, final double[] out, final Quaternionf turn) {
			if (vars() == null || seat >= def.seats.length || seat == TRUNK && def.trunk == null || seat < TRUNK) {
				return false;
			}
			if (!posed) {
				scene.pose(vars);
				posed = true;
			}
			Matrix4f m = new Matrix4f();
			scene.seat(seat, vars, m);
			Vector3f p = rot.transform(m.getTranslation(new Vector3f()));
			out[0] = x + p.x;
			out[1] = y + p.y;
			out[2] = z + p.z;
			if (turn != null) {
				turn.set(rot).mul(m.getNormalizedRotation(new Quaternionf()));
			}
			return true;
		}

		int light() {
			return pack((light[0] + light[2]) / 2, (light[1] + light[3]) / 2);
		}

		private void smoke(final ClientLevel level) {
			long t = (long) Math.floor(ticks());
			if (t == smokeTick || health >= 0.5) {
				return;
			}
			smokeTick = t;
			// from the engine: thin and grey at half health, thick and black when wrecked
			double bad = Math.min(1, (0.5 - health) / 0.5);
			if (level.getRandom().nextDouble() > 0.15 + 0.85 * bad) {
				return;
			}
			Vector3f at = new Vector3f(0, def.max[1] * 0.35f, def.max[2] * 0.8f);
			for (SmpCarDef.Slot s : def.slots) {
				if (s.part != null && s.part.engine != null) {
					at.set(s.pos[0], s.pos[1] + 0.5f, s.pos[2]);
				}
			}
			at.add((level.getRandom().nextFloat() - 0.5f) * 0.7f, 0, (level.getRandom().nextFloat() - 0.5f) * 0.7f);
			rot.transform(at);
			level.addParticle(health <= 0 ? net.minecraft.core.particles.ParticleTypes.CAMPFIRE_COSY_SMOKE
				: bad > 0.5 ? net.minecraft.core.particles.ParticleTypes.LARGE_SMOKE : net.minecraft.core.particles.ParticleTypes.SMOKE,
				x + at.x, y + at.y, z + at.z, 0, 0.04 + 0.04 * bad, 0);
		}
	}

	// -------------------------------------------------------------------------------------------------------- drawing
	/** One piece of a car for one render type. */
	private record Run(RenderType type, SmpCarScene.Item item, SmpCarDef.Mesh mesh, int layer, int color, boolean lit) {
	}

	static int drawn, quadsDrawn;                      // last frame, for the lab
	static double drawMs;
	private static boolean skidFailed;
	private static boolean wakeFailed, overFailed;

	private static void submit(final SubmitNodeCollector collector, final CameraRenderState cam) {
		drawn = 0;
		shadows = SmpCarShadow.drawn;
		shadowsSkipped = SmpCarShadow.skipped;
		SmpCarShadow.drawn = SmpCarShadow.skipped = 0;
		lastQuads = quadsDrawn;
		quadsDrawn = 0;
		if (world == null || cam == null || cam.pos == null) {
			return;
		}
		double t0 = now();
		double ticks = frameClock();
		for (Car c : CARS.values()) {
			try {
				car(c, collector, cam, ticks);
			} catch (Throwable t) {                    // one bad car must not take the frame down
				if (!c.failed) {
					c.failed = true;
					System.out.println("[smp] car " + c.carId + ": " + t);
				}
			}
		}
		try {
			SmpCarSkid.submit(collector, cam, world, SmpCarNet.now());
		} catch (Throwable t) {
			if (!skidFailed) {
				skidFailed = true;
				System.out.println("[smp] tyre marks: " + t);
			}
		}
		try {
			SmpCarWake.submit(collector, cam, SmpCarNet.now());
		} catch (Throwable t) {
			if (!wakeFailed) {
				wakeFailed = true;
				System.out.println("[smp] slipstream: " + t);
			}
		}
		try {
			SmpDriftOthers.submit(collector, cam, SmpCarNet.client() == null ? 0 : SmpCarNet.client().driving());
		} catch (Throwable t) {
			if (!overFailed) {
				overFailed = true;
				System.out.println("[smp] points over cars: " + t);
			}
		}
		drawMs = now() - t0;
	}

	static int lastQuads, shadows, shadowsSkipped;

	private static void car(final Car c, final SubmitNodeCollector collector, final CameraRenderState cam, final double ticks) {
		SmpCarVars v = c.vars();
		if (v == null) {
			return;
		}
		SmpCarDef d = c.def;
		double dx = c.x - cam.pos.x, dy = c.y - cam.pos.y, dz = c.z - cam.pos.z;
		double dist = Math.sqrt(dx * dx + dy * dy + dz * dz);
		if (dist > FAR) {
			c.glow.clear(world);
			return;
		}
		if (c.readyFrame != frameNo) {                   // (the driving side's camera may have done it already: ready())
			surroundings(c, v);
			v.advance(ticks);
			c.scene.pose(v);
			c.posed = true;
			c.readyFrame = frameNo;
		}
		c.smoke(world);
		c.base.translation((float) dx, (float) dy, (float) dz).rotate(c.rot);
		c.glow.blocks(c, world, dist);
		if (!visible(c, cam)) {
			return;
		}
		light(c);
		drawn++;
		if (c.ghost < 0.02f) {
			return;
		}
		c.variant = Math.max(0, Arrays.asList(d.paintNames).indexOf(c.paint));
		String[] paint = d.paints[c.variant];
		boolean burnt = v.wrecked && paint.length > 1;
		String skinPath = paint[burnt ? 1 : 0];
		Identifier skin = SmpCarPack.texture(skinPath);
		if (skin == null && burnt) {
			skin = SmpCarPack.texture(skinPath = paint[0]);
		}
		if (skin == null) {
			skin = SmpCarPack.texture(skinPath = d.paints[0][0]);     // its paint is on its way: the car's first one
		}
		c.runs.clear();
		for (SmpCarScene.Item it : c.scene.items) {
			boolean painted = it.part == null || it.part.texture.equals("paint");
			Identifier tex = painted ? skin : SmpCarPack.texture(it.part.texture);
			if (tex == null || it.obj.blend && it.alpha < 0.01f || c.noWheel && c.scene.steering(it)
					|| c.hide != null && c.hide.contains(it.obj.name)) {
				continue;
			}
			boolean over = it.obj.kind != SmpCarDef.SOLID || c.ghost < 0.99f;
			int alpha = (int) ((it.obj.blend ? it.alpha : 1) * 255 * c.ghost);
			SmpCarDef.Mesh mesh = c.noMasks ? it.obj.mesh : SmpCarDef.mesh(it.obj, painted ? skinPath : it.part.texture);   // what this texture shows
			int layers = mesh.layers.length;
			for (int k = 0; k < layers; k++) {
				if (mesh.layers[k] == 0) {
					continue;
				}
				SmpCarDef.Light l = it.obj.light;
				// a lit lamp that isn't emissive shows its own texture at full brightness (§ Pack, as the preview draws it);
				// an emissive one gets its colour laid over it below
				boolean bright = l != null && !l.emissive && it.light > 0.01f;
				c.runs.add(new Run(SmpRenderTypes.car(over ? SmpRenderTypes.CAR_TRANSLUCENT : SmpRenderTypes.CAR_CUTOUT, k + (over ? 1 : 0), tex),
					it, mesh, k, alpha << 24 | 0xFFFFFF, bright));
				if (l != null && l.emissive && it.light > 0.01f) {      // the lamp itself shines in its colour
					c.runs.add(new Run(SmpRenderTypes.car(SmpRenderTypes.CAR_LIT, k + 1, SmpCarPack.white()), it, mesh, k,
						argb(Math.min(1, it.light), it.rgb), true));
				}
				if (l != null && l.covered) {                           // ... behind a pane
					c.runs.add(new Run(SmpRenderTypes.car(SmpRenderTypes.CAR_TRANSLUCENT, k + 2, SmpCarPack.white()), it, mesh, k, 0x30E6F0F5, false));
				}
				if (c.twin != null && c.twin.equals(it.obj.name) && !over) {  // the lab: a planted fight (or its layer apart)
					c.runs.add(new Run(SmpRenderTypes.car(SmpRenderTypes.CAR_CUTOUT, k + c.twinLayer, tex), it, mesh.twisted(), k, 0xFFFF60FF, false));
				}
			}
		}
		// one submit per render type, in the order the types first came up
		List<RenderType> types = new ArrayList<>();
		for (Run r : c.runs) {
			if (!types.contains(r.type)) {
				types.add(r.type);
			}
		}
		PoseStack ps = new PoseStack();
		for (RenderType type : types) {
			collector.submitCustomGeometry(ps, type, (pose, vc) -> {
				for (Run r : c.runs) {
					if (r.type == type) {
						emit(c, r, vc);
					}
				}
			});
		}
		if (dist < GAUGES && c.ghost >= 0.99f) {
			gauges(c, collector, ps);
		}
		c.glow.submit(c, collector, cam, world, dist);
		if (!c.noShadow) {
			SmpCarShadow.submit(c, collector, cam, world, dist);
		}
	}

	// ---- the dashboard
	private static final double GAUGES = 16;           // blocks: a dial is a few centimetres wide
	private static final Identifier DIGITS = Identifier.withDefaultNamespace("textures/font/ascii.png");

	private static void gauges(final Car c, final SubmitNodeCollector collector, final PoseStack ps) {
		c.scene.gauges(c.vars);
		Map<RenderType, List<SmpCarScene.Piece>> by = new LinkedHashMap<>();
		for (SmpCarScene.Piece p : c.scene.pieces) {
			Identifier tex = p.text != null ? DIGITS : SmpCarPack.texture(p.gauge.texture);
			if (tex != null) {
				by.computeIfAbsent(SmpRenderTypes.car(p.dial.overlay ? SmpRenderTypes.CAR_TRANSLUCENT : SmpRenderTypes.CAR_CUTOUT, p.layer, tex),
					k -> new ArrayList<>()).add(p);
			}
		}
		by.forEach((type, pieces) -> collector.submitCustomGeometry(ps, type, (pose, vc) -> {
			for (SmpCarScene.Piece p : pieces) {
				piece(c, p, vc);
			}
		}));
	}

	private static void piece(final Car c, final SmpCarScene.Piece p, final VertexConsumer vc) {
		Matrix4f w = M.set(c.base).mul(p.m);
		Vector3f n = w.transformDirection(new Vector3f(0, 0, 1)).normalize();
		int light = p.lit ? 0xF000F0 : c.light();
		SmpCarAnim.Dial d = p.dial;
		if (p.text == null) {
			float x = d.tw / 2, y = d.th / 2;
			flat(vc, w, n, -x, y, x, -y, 0xFFFFFFFF, light, p.uv, 1 / 1024f);
			return;
		}
		// the game's own digits (ascii.png: 16 x 16 cells of 8 pixels): five wide and one apart, the dot one wide
		float at = 0, wide = -1;
		for (int i = 0; i < p.text.length(); i++) {
			wide += p.text.charAt(i) == '.' ? 2 : 6;
		}
		at = d.align == 0 ? -wide * d.tscale / 2 : d.align == 2 ? -wide * d.tscale : 0;
		float[] uv = new float[8];
		for (int i = 0; i < p.text.length(); i++) {
			char ch = p.text.charAt(i);
			int px = ch == '.' ? 1 : 5, u = ch % 16 * 8, v = ch / 16 * 8;
			uv[0] = uv[2] = u;
			uv[4] = uv[6] = u + px;
			uv[1] = uv[7] = v;
			uv[3] = uv[5] = v + 8;
			flat(vc, w, n, at, 0, at + px * d.tscale, -8 * d.tscale, 0xFF000000 | d.rgb, light, uv, 1 / 128f);
			at += (px + 1) * d.tscale;
		}
	}

	private static void flat(final VertexConsumer vc, final Matrix4f w, final Vector3f n, final float x0, final float y0, final float x1,
			final float y1, final int color, final int light, final float[] uv, final float k) {
		for (int i = 0; i < 4; i++) {
			w.transformPosition(P.set(i < 2 ? x0 : x1, i == 0 || i == 3 ? y0 : y1, 0));
			vc.addVertex(P.x, P.y, P.z, color, uv[i * 2] * k, uv[i * 2 + 1] * k, OverlayTexture.NO_OVERLAY, light, n.x, n.y, n.z);
		}
	}

	static int argb(final float alpha, final float[] rgb) {
		return Math.round(alpha * 255) << 24 | Math.round(rgb[0] * 255) << 16 | Math.round(rgb[1] * 255) << 8 | Math.round(rgb[2] * 255);
	}

	private static boolean visible(final Car c, final CameraRenderState cam) {
		double r = 0;
		for (int k = 0; k < 3; k++) {
			double m = Math.max(Math.abs(c.def.min[k]), Math.abs(c.def.max[k])) + 1;     // doors, open hoods, flares
			r += m * m;
		}
		r = Math.sqrt(r);
		return cam.cullFrustum.isVisible(new AABB(c.x - r, c.y - r, c.z - r, c.x + r, c.y + r, c.z + r));
	}

	// ---- light: smooth in space (a car is six blocks long and drives through tunnel mouths)
	private static final Vector3f P = new Vector3f();

	private static void light(final Car c) {
		SmpCarDef d = c.def;
		for (int end = 0; end < 2; end++) {
			c.rot.transform(P.set(0, d.min[1] + (d.max[1] - d.min[1]) * 0.6f, end == 0 ? d.min[2] * 0.6f : d.max[2] * 0.8f));
			lightAt(c.x + P.x, c.y + P.y, c.z + P.z, c.light, end * 2);
		}
	}

	/** Block and sky light around a point, blended between the blocks that let light in; 0..240. */
	static void lightAt(final double x, final double y, final double z, final float[] out, final int at) {
		int x0 = (int) Math.floor(x - 0.5), y0 = (int) Math.floor(y - 0.5), z0 = (int) Math.floor(z - 0.5);
		double fx = x - 0.5 - x0, fy = y - 0.5 - y0, fz = z - 0.5 - z0, sum = 0, block = 0, sky = 0;
		BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
		for (int i = 0; i < 8; i++) {
			double w = ((i & 1) == 0 ? 1 - fx : fx) * ((i & 2) == 0 ? 1 - fy : fy) * ((i & 4) == 0 ? 1 - fz : fz);
			p.set(x0 + (i & 1), y0 + (i >> 1 & 1), z0 + (i >> 2));
			if (w < 1e-4 || world.getBlockState(p).canOcclude()) {
				continue;
			}
			sum += w;
			block += w * world.getBrightness(LightLayer.BLOCK, p);
			sky += w * world.getBrightness(LightLayer.SKY, p);
		}
		out[at] = sum == 0 ? 0 : (float) (block / sum * 16);
		out[at + 1] = sum == 0 ? 0 : (float) (sky / sum * 16);
	}

	static int pack(final float block, final float sky) {
		return Math.round(block) | Math.round(sky) << 16;
	}

	// ---- geometry
	private static float[] pos = new float[4096 * 3], nor = new float[4096 * 3];
	private static int[] lit = new int[4096];
	private static final Matrix4f M = new Matrix4f();
	private static final Matrix4f N = new Matrix4f();

	/** One object's layer: its corners moved once, then every quad that faces the eye. */
	private static void emit(final Car c, final Run r, final VertexConsumer vc) {
		SmpCarDef.Mesh mesh = r.mesh;
		int from = 0;
		for (int k = 0; k < r.layer; k++) {
			from += mesh.layers[k];
		}
		int to = from + mesh.layers[r.layer], verts = mesh.pos.length / 3;
		if (lit.length < verts) {
			pos = new float[verts * 3];
			nor = new float[verts * 3];
			lit = new int[verts];
		}
		Matrix4f m = r.item.m, w = M.set(c.base).mul(m);
		boolean mirror = m.determinant3x3() < 0;
		w.normal(N);
		float[] p = mesh.pos, n = mesh.n, uv = mesh.uv, l = c.light;
		float z0 = c.def.min[2] * 0.6f, zk = 1 / Math.max(0.1f, c.def.max[2] * 0.8f - z0);
		for (int i = 0, a = 0; i < verts; i++, a += 3) {
			float x = p[a], y = p[a + 1], z = p[a + 2];
			pos[a] = w.m00() * x + w.m10() * y + w.m20() * z + w.m30();
			pos[a + 1] = w.m01() * x + w.m11() * y + w.m21() * z + w.m31();
			pos[a + 2] = w.m02() * x + w.m12() * y + w.m22() * z + w.m32();
			float nx = n[a], ny = n[a + 1], nz = n[a + 2];
			float ax = N.m00() * nx + N.m10() * ny + N.m20() * nz, ay = N.m01() * nx + N.m11() * ny + N.m21() * nz,
				az = N.m02() * nx + N.m12() * ny + N.m22() * nz;
			float k = 1 / (float) Math.sqrt(Math.max(1e-12f, ax * ax + ay * ay + az * az));
			nor[a] = ax * k;
			nor[a + 1] = ay * k;
			nor[a + 2] = az * k;
			float t = Math.max(0, Math.min(1, (m.m02() * x + m.m12() * y + m.m22() * z + m.m32() - z0) * zk));
			lit[i] = pack(l[0] + (l[2] - l[0]) * t, l[1] + (l[3] - l[1]) * t);
		}
		char[] q = mesh.quad;
		for (int i = from; i < to; i++) {
			int a = q[i * 4], b = q[i * 4 + 1], e = q[i * 4 + 2], f = q[i * 4 + 3];
			if (away(a, b, e, mirror) && (f == e || away(e, f, a, mirror))) {
				continue;
			}
			quadsDrawn++;
			if (mirror) {
				int s = b;
				b = f;
				f = s;
			}
			corner(vc, a, uv, r);
			corner(vc, b, uv, r);
			corner(vc, e, uv, r);
			corner(vc, f, uv, r);
		}
	}

	/** Seen from behind (the eye is at 0 0 0): the GPU would throw it away. */
	private static boolean away(final int a, final int b, final int c, final boolean mirror) {
		int i = a * 3, j = b * 3, k = c * 3;
		float ux = pos[j] - pos[i], uy = pos[j + 1] - pos[i + 1], uz = pos[j + 2] - pos[i + 2];
		float vx = pos[k] - pos[i], vy = pos[k + 1] - pos[i + 1], vz = pos[k + 2] - pos[i + 2];
		float d = (uy * vz - uz * vy) * pos[i] + (uz * vx - ux * vz) * pos[i + 1] + (ux * vy - uy * vx) * pos[i + 2];
		return mirror ? d <= 0 : d >= 0;
	}

	private static void corner(final VertexConsumer vc, final int i, final float[] uv, final Run r) {
		int a = i * 3;
		vc.addVertex(pos[a], pos[a + 1], pos[a + 2], r.color, uv[i * 2], uv[i * 2 + 1], OverlayTexture.NO_OVERLAY,
			r.lit ? 0xF000F0 : lit[i], nor[a], nor[a + 1], nor[a + 2]);
	}

	// ---- what the world tells the car's animations
	private static void surroundings(final Car c, final SmpCarVars v) {
		BlockPos at = BlockPos.containing(c.x, c.y, c.z);
		float t = world.getBiome(at).value().getBaseTemperature();
		v.ambientTemp = 25 * t + 5;                   // snowy plains 5, plains 25, desert 55 (§ Pack "Run-time variables")
		v.time = Math.floorMod(world.getOverworldClockTime(), 24000L);
		c.rot.transform(P.set(0, 0, 1));
		v.pitch = -Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, P.y))));
		c.rot.transform(P.set(1, 0, 0));              // the car's left: up when it leans to the right
		v.roll = Math.toDegrees(Math.asin(Math.max(-1, Math.min(1, P.y))));
		float rain = world.getRainLevel(1), thunder = world.getThunderLevel(1);
		var kind = rain > 0.2 ? world.precipitationAt(at.above()) : net.minecraft.world.level.biome.Biome.Precipitation.NONE;
		v.rain = kind == net.minecraft.world.level.biome.Biome.Precipitation.RAIN ? thunder > 0.9 ? 2 : 1 : 0;
		v.snowfall = kind == net.minecraft.world.level.biome.Biome.Precipitation.SNOW ? 1 : 0;
		v.inMaterial = material(at);
		BlockPos.MutableBlockPos p = new BlockPos.MutableBlockPos();
		v.terrainMaterial = "";
		for (int i = 0; i < 12; i++) {
			p.set(at.getX(), at.getY() - i, at.getZ());
			var s = world.getBlockState(p);
			if (!s.isAir() && !(s.getBlock() instanceof net.minecraft.world.level.block.LightBlock)) {
				v.terrainMaterial = material(p);
				var shape = s.getCollisionShape(world, p);
				double top = shape.isEmpty() ? p.getY() + 0.9 : p.getY() + shape.max(net.minecraft.core.Direction.Axis.Y);
				v.terrainDistance = Math.max(0, c.y + c.def.min[1] - top);
				break;
			}
		}
		for (int i = 0; i < v.wheelMaterial.length; i++) {
			SmpCarDef.Slot w = c.def.wheels[i];
			c.rot.transform(P.set(w.pos[0], (float) (w.pos[1] + v.wheelTravel[i] - w.part.height * w.scaleY / 2 - 0.1), w.pos[2]));
			v.wheelMaterial[i] = v.wheelGrounded[i] ? material(p.set(c.x + P.x, c.y + P.y, c.z + P.z)) : null;
		}
		for (int i = 0; i < v.seatTaken.length; i++) {
			v.seatTaken[i] = c.riders[i] != 0;
		}
	}

	/** IV's (old Minecraft's) name for what a block is made of. */
	private static String material(final BlockPos p) {
		var s = world.getBlockState(p);
		if (s.isAir()) {
			return "air";
		}
		if (!s.getFluidState().isEmpty() && s.getCollisionShape(world, p).isEmpty()) {
			return s.getFluidState().is(net.minecraft.tags.FluidTags.LAVA) ? "lava" : "water";
		}
		String n = net.minecraft.core.registries.BuiltInRegistries.BLOCK.getKey(s.getBlock()).getPath();
		if (n.equals("grass_block") || n.equals("mycelium") || n.equals("podzol")) {
			return "grass";
		}
		if (n.equals("clay") || n.endsWith("mud")) {
			return "clay";
		}
		if (n.contains("dirt") || n.equals("farmland") || n.contains("rooted")) {
			return "dirt";
		}
		if (n.contains("sand") && !n.contains("sandstone") || n.equals("gravel")) {
			return "sand";
		}
		if (n.startsWith("snow") || n.startsWith("powder_snow")) {
			return "snow";
		}
		if (n.contains("ice")) {
			return "ice";
		}
		var sound = s.getSoundType();
		if (sound == net.minecraft.world.level.block.SoundType.METAL || sound == net.minecraft.world.level.block.SoundType.COPPER) {
			return "metal";
		}
		return s.is(net.minecraft.tags.BlockTags.MINEABLE_WITH_PICKAXE) ? "stone"
			: s.is(net.minecraft.tags.BlockTags.MINEABLE_WITH_AXE) ? "wood" : n;
	}

	@org.teavm.jso.JSBody(script = "return performance.now();")
	static native double now();
}
