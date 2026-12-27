// SMP: how one player's body moves while they type, use a menu or sleep on their feet. Smp overlay, not upstream.

package net.minecraft.client.web.smp;

import java.util.Random;
import net.minecraft.client.model.geom.ModelPart;
import net.minecraft.client.model.player.PlayerModel;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.item.ItemStackRenderState;
import net.minecraft.util.Mth;
import net.minecraft.world.entity.HumanoidArm;

/**
 * Everything here moves by time, never by frame or tick, and every state is a spring towards its goal: closing a menu in the
 * middle of a click or waking up half asleep just gives the spring another goal, so nothing can snap. {@link #step} runs once
 * a frame (AvatarRenderer's extract), {@link #pose} as often as the game poses a model of this player (skin, armour).
 */
final class SmpLiveBody {
	/** A critically damped spring: no overshoot, no matter how long or short the frame. */
	static final class Spring {
		float at, speed;

		void to(final float goal, final float smooth, final float dt) {
			float w = 2 / smooth, x = w * dt, e = 1 / (1 + x + 0.48f * x * x + 0.235f * x * x * x);
			float off = at - goal, t = (speed + w * off) * dt;
			speed = (speed - w * t) * e;
			at = goal + (off + t) * e;
		}

		void set(final float v) {
			at = v;
			speed = 0;
		}
	}

	/** Where the mouse was, by the sender's own clock: played back {@link #DELAY} behind, so ten updates a second glide. */
	private static final int SAMPLES = 16, DELAY = 170;

	final int id;
	// what the server said
	int kind, rows;
	boolean readable, asleep, loud;
	long heard;
	SmpLiveMenus.Menu menu;
	final ItemStackRenderState[] items = new ItemStackRenderState[91];     // 90 = on the cursor
	final net.minecraft.world.item.ItemStack[] stacks = new net.minecraft.world.item.ItemStack[91];
	int activity;                                                         // SmpActivity's id: chat open, writing
	private final long[] sampleAt = new long[SAMPLES];
	private final float[] sampleX = new float[SAMPLES], sampleY = new float[SAMPLES];
	private final int[] sampleClicks = new int[SAMPLES];
	private final boolean[] sampleDown = new boolean[SAMPLES];
	private int samples;                                                  // how many ever came (ring)
	private long clock = Long.MIN_VALUE;                                  // our clock minus theirs, the quickest update seen
	private int lastMs;
	private long theirMs;
	// springs
	final Spring open = new Spring(), type = new Spring(), sleep = new Spring(), free = new Spring();
	final Spring x = new Spring(), y = new Spring(), near = new Spring(), sway = new Spring(), press = new Spring();
	private final Spring wild = new Spring();
	private final Spring[] keyYaw = {new Spring(), new Spring()};
	private float bodyYaw = Float.NaN;
	private long last = System.nanoTime();                                // (a new one eases in from nothing, too)
	float reach = 1;                                                      // how far the panel may be (1 = nothing in the way)
	long reachAt;
	boolean strong, sitting, crouching, drawn;
	boolean shown;                                                        // the panel was drawn last time (tests)
	int poked;                                                            // clicks played (tests, sounds)
	float leap;                                                           // the biggest step any pose took in one frame (tests: nothing snaps)
	private float pokeAge = 9, wokeAge = 9, rate, sinceKey = 9, nextTap, breath;
	private int pending, hand;
	private final float[] tapAge = {9, 9}, tapSize = {0, 0}, keyGoal = {0, 0};
	private final Random random;

	SmpLiveBody(final int id) {
		this.id = id;
		this.random = new Random(id * 31L + 7);
		this.near.set(1);
		this.x.set(88);
		this.y.set(83);
	}

	// ------------------------------------------------------------------ news

	void cursor(final float cx, final float cy, final int ms, final int clicks, final boolean down) {
		long now = System.currentTimeMillis();
		if (samples == 0) {
			theirMs = 0;
			clock = now;
		} else {
			int step = (short) (ms - lastMs);                         // their clock, 16 bits of it
			if (step < 0 || step > 5000 || now - clock - theirMs > 8000) {
				theirMs = now - clock;                                // a pause, or nonsense: start over from here
			} else {
				theirMs += step;
			}
			clock = Math.min(clock + 1, now - theirMs);               // the quickest delivery is the truth; creeps back 1 ms an update
		}
		lastMs = ms;
		int i = samples++ % SAMPLES;
		sampleAt[i] = theirMs;
		sampleX[i] = cx;
		sampleY[i] = cy;
		sampleClicks[i] = clicks;
		sampleDown[i] = down;
	}

	void keys(final int n) {
		if (n == 0) {
			pending = 0;
			sinceKey = 9;
			return;
		}
		pending = Math.min(6, pending + n);
		rate = Math.min(14, rate * 0.5f + n / Math.max(0.2f, Math.min(1, sinceKey)) * 0.5f);
		sinceKey = 0;
	}

	void sleeping(final boolean now) {
		if (asleep && !now && sleep.at > 0.3f) {
			wokeAge = 0;
		}
		asleep = now;
	}

	/** Every item gone (another menu, or no longer for our eyes). */
	void empty() {
		java.util.Arrays.fill(items, null);
		java.util.Arrays.fill(stacks, null);
	}

	boolean typing() {
		return sinceKey < 3;
	}

	/** Nothing said and nothing left to ease out: forget this one. */
	boolean done() {
		return kind == 0 && !asleep && !typed()
			&& (open.at < 0.01f && type.at < 0.01f && sleep.at < 0.01f || System.nanoTime() - last > 1_000_000_000L);   // (or left: nobody draws them)
	}

	private boolean typed() {
		return activity == SmpActivity.TYPING || activity == SmpActivity.WRITING;
	}

	// ------------------------------------------------------------------ once a frame

	void step(final AvatarRenderState s, final boolean strongPose) {
		long now = System.nanoTime();
		float dt = (now - last) / 1e9f;
		if (dt <= 0) {
			return;                                                   // drawn twice in one frame
		}
		last = now;
		strong = strongPose;
		sitting = s.isPassenger;
		crouching = s.isCrouching;
		boolean menuUp = kind != 0 && !strong, typeUp = !menuUp && typed() && !strong, sleepUp = asleep && !strong;
		if (dt > 1) {                                                 // not on screen until now: as it is, no replay
			open.set(menuUp ? 1 : 0);
			type.set(typeUp ? 1 : 0);
			sleep.set(sleepUp ? 1 : 0);
			dt = 0.016f;
			bodyYaw = s.bodyRot;
			play(true, 0.016f);
		}
		dt = Math.min(dt, 0.1f);
		float o0 = open.at, t0 = type.at, s0 = sleep.at;
		open.to(menuUp ? 1 : 0, menuUp ? 0.16f : 0.13f, dt);
		type.to(typeUp ? 1 : 0, typeUp ? 0.17f : 0.24f, dt);
		sleep.to(sleepUp ? 1 : 0, sleepUp ? 1.1f : 0.2f, dt);         // sinks slowly, wakes fast
		free.to(menuUp || typeUp ? 1 : 0, 0.12f, dt);
		if (dt < 0.05f) {                                             // (a stalled test machine's frames say nothing)
			leap = Math.max(leap, Math.max(Math.abs(open.at - o0), Math.max(Math.abs(type.at - t0), Math.abs(sleep.at - s0))));
		}
		near.to(reach, 0.15f, dt);
		breath += dt;
		pokeAge += dt;
		wokeAge += dt;
		sinceKey += dt;
		float turned = Float.isNaN(bodyYaw) ? 0 : Mth.wrapDegrees(s.bodyRot - bodyYaw);
		bodyYaw = s.bodyRot;
		sway.to(Mth.clamp(-turned / dt * 0.0014f, -0.3f, 0.3f), 0.22f, dt);   // the panel trails a turning body a little
		if (kind != 0) {
			play(false, dt);
		} else {
			press.to(0, 0.05f, dt);
		}
		tap(dt);
	}

	/** The mouse as it was {@link #DELAY} ms ago, between the two updates around that moment. */
	private void play(final boolean jump, final float dt) {
		if (samples == 0) {
			return;
		}
		long at = System.currentTimeMillis() - clock - DELAY;
		int newest = samples - 1, oldest = Math.max(0, samples - SAMPLES), i = newest;
		while (i > oldest && sampleAt[i % SAMPLES] > at) {
			i--;
		}
		int a = i % SAMPLES, b = Math.min(newest, i + 1) % SAMPLES;
		long span = sampleAt[b] - sampleAt[a];
		// a long gap was standing still, not one slow glide: the way takes at most 160 ms, at its end
		float f = span <= 0 ? 1 : Mth.clamp(1 - (sampleAt[b] - at) / (float) Math.min(span, 160), 0, 1);
		float gx = Mth.lerp(f, sampleX[a], sampleX[b]), gy = Mth.lerp(f, sampleY[a], sampleY[b]);
		if (jump) {
			x.set(gx);
			y.set(gy);
		} else {
			x.to(gx, 0.05f, dt);
			y.to(gy, 0.05f, dt);
		}
		for (int k = oldest; k <= i; k++) {
			int c = sampleClicks[k % SAMPLES];
			if (c > 0) {
				sampleClicks[k % SAMPLES] = 0;
				if (!jump && at - sampleAt[k % SAMPLES] < 1500) {
					pokeAge = 0;
					poked += c;
					SmpLive.clicked(this);
				}
			}
		}
		press.to(sampleDown[a] ? 1 : 0, 0.05f, dt);
	}

	/** Keystrokes as taps: the hands take turns mostly, not always, and never like a clock. */
	private void tap(final float dt) {
		if (sinceKey > 0.6f) {
			rate = Math.max(0, rate - dt * 9);
		}
		wild.to(Mth.clamp(rate / 9, 0, 1), 0.3f, dt);
		nextTap -= dt;
		if (pending > 0 && nextTap <= 0) {
			pending--;
			hand = random.nextFloat() < 0.72f ? 1 - hand : hand;
			tapAge[hand] = 0;
			tapSize[hand] = 0.65f + random.nextFloat() * 0.6f;
			keyGoal[hand] = (random.nextFloat() - 0.5f) * (0.22f + 0.3f * wild.at);
			float gap = 1 / Math.max(3.5f, rate);
			nextTap = gap * (0.35f + 1.1f * random.nextFloat());
		}
		for (int i = 0; i < 2; i++) {
			tapAge[i] += dt;
			keyYaw[i].to(sinceKey < 1.2f ? keyGoal[i] : 0, 0.07f, dt);
		}
	}

	/** Down and back up with a little bounce: 0 at rest, 1 at the bottom of a stroke. */
	private static float strike(final float age, final float speed) {
		float t = age * speed;
		return t > 9 ? 0 : (float) (Math.exp(-t * 0.95) * Math.sin(t * 2.1) * 1.75);
	}

	/** How deep the finger is in the panel: the poke of a click over the light push of a held button. */
	float poke() {
		return strike(pokeAge, 11) + press.at * 0.4f;
	}

	float pokeFlash() {
		return Math.max(0, 1 - pokeAge / 0.25f);
	}

	float breathing() {
		return (float) Math.sin(breath * 1.55);                       // one breath in four seconds
	}

	// ------------------------------------------------------------------ on the model

	/** Panel in the model's own measures (pixels, y down, facing -z), before scale and tilt. */
	float panelY() {
		return 6.6f + (crouching ? 3.2f : 0) - (sitting ? 3 : 0) + (float) Math.sin(breath * 1.1) * 0.12f;
	}

	float panelZ() {
		return -(3.6f + 8 * near.at);
	}

	float tilt() {
		return 0.24f;                                                // its top leans away, like something you read
	}

	/** GUI pixels to model pixels for this menu. */
	float panelScale() {
		float w = menu == null ? 176 : menu.w(), h = menu == null ? 166 : menu.h();
		return Math.min(0.088f, Math.min(17 / w, 15.6f / h)) * (sitting ? 0.88f : 1) * (0.62f + 0.38f * near.at);
	}

	void pose(final PlayerModel m, final AvatarRenderState s) {
		boolean rightMain = s.mainArm == HumanoidArm.RIGHT;
		float zz = sleep.at;
		if (zz > 0.002f) {
			float b = breathing();
			m.head.xRot = Mth.lerp(zz, m.head.xRot, 0.66f + b * 0.055f);
			m.head.yRot = Mth.lerp(zz, m.head.yRot, 0.1f);
			m.head.zRot += zz * (0.13f + (float) Math.sin(breath * 0.61) * 0.025f);
			if (!sitting) {
				float side = 0.05f + b * 0.028f;
				arm(m.rightArm, zz, 0.06f, 0, side);
				arm(m.leftArm, zz, 0.06f, 0, -side);
			}
			m.rightArm.y += zz * (0.5f - b * 0.32f);
			m.leftArm.y += zz * (0.5f - b * 0.32f);
		}
		if (wokeAge < 0.9f && !strong) {                              // a short start: head up, shoulders with it, settle
			float j = (float) (Math.exp(-wokeAge * 5.5) * Math.sin(wokeAge * 11));
			m.head.xRot -= j * 0.42f;
			m.rightArm.y -= j * 1.1f;
			m.leftArm.y -= j * 1.1f;
			m.rightArm.zRot += j * 0.24f;
			m.leftArm.zRot -= j * 0.24f;
		}
		float t = type.at;
		if (t > 0.002f) {
			float drift = (float) Math.sin(breath * 1.3) * 0.02f;   // (chat open, nothing typed: the same hands, at rest)
			float busy = Mth.clamp(1.6f - sinceKey * 0.5f, 0, 1);
			float amp = 0.17f + 0.3f * wild.at;
			m.head.xRot = Mth.lerp(t, m.head.xRot, m.head.xRot * 0.35f + 0.3f + strike(tapAge[hand], 15) * 0.02f * busy);
			m.head.yRot = Mth.lerp(t, m.head.yRot, m.head.yRot * 0.45f);
			for (int i = 0; i < 2; i++) {
				ModelPart a = i == 0 ? m.rightArm : m.leftArm;
				int in = i == 0 ? -1 : 1;
				float hit = strike(tapAge[i], 15) * tapSize[i] * amp;
				float lift = 0.1f * wild.at * busy;
				arm(a, t, -1.0f - lift + hit + drift * in, in * (0.4f + keyYaw[i].at * in), 0);
				a.y += t * hit * 0.8f;
			}
		}
		float o = open.at;
		if (o > 0.002f && menu != null) {
			float k = panelScale(), cy = panelY(), cz = panelZ(), ca = Mth.cos(tilt()), sa = Mth.sin(tilt());
			// where they look: the finger, half turned from wherever the head was
			float px = -(x.at - menu.w() / 2f) * k, py = (y.at - menu.h() / 2f) * k;
			px = Mth.clamp(px, -10, 10);
			py = Mth.clamp(py, -9, 9);
			m.head.xRot = Mth.lerp(o, m.head.xRot, 0.34f + py * 0.022f);
			m.head.yRot = Mth.lerp(o, m.head.yRot, -px * 0.028f);
			ModelPart point = rightMain ? m.rightArm : m.leftArm, hold = rightMain ? m.leftArm : m.rightArm;
			float push = poke() * 1.5f;
			reach(point, o, px, cy + py * ca, cz + py * sa + 1.0f, push);
			float hx = (rightMain ? 1 : -1) * (menu.w() / 2f * k - 1.2f), hy = Math.min(2.2f, menu.h() / 2f * k * 0.3f);
			reach(hold, o, hx, cy + hy * ca + 0.6f, cz + hy * sa + 0.4f, 0);
		}
	}

	private static void arm(final ModelPart a, final float w, final float xr, final float yr, final float zr) {
		a.xRot = Mth.lerp(w, a.xRot, xr);
		a.yRot = Mth.lerp(w, a.yRot, yr);
		a.zRot = Mth.lerp(w, a.zRot, zr);
	}

	/** Points an arm at a place in the model's measures; the shoulder gives a little when it is out of reach, or pushes. */
	private static void reach(final ModelPart a, final float w, final float tx, final float ty, final float tz, final float push) {
		float dx = tx - a.x, dy = ty - a.y, dz = tz - a.z, len = (float) Math.sqrt(dx * dx + dy * dy + dz * dz);
		if (len < 1e-3f) {
			return;
		}
		float give = Mth.clamp(len - 10.4f, -1.2f, 1.7f) + push;
		arm(a, w, -(float) Math.acos(Mth.clamp(dy / len, -1, 1)), (float) Math.atan2(-dx, -dz), 0);
		a.x += w * dx / len * give;
		a.y += w * dy / len * give;
		a.z += w * dz / len * give;
	}
}
