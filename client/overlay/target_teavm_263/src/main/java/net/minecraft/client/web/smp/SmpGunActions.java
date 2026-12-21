// SMP lockdown for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import java.util.HashMap;
import java.util.Map;

/**
 * What a gun in hand may do when (docs/GUNS-PLAN.md § Actions): TaCZ's rules for shooting, reloading, working the bolt,
 * aiming, sprinting, inspecting, drawing. One place decides, SmpGunMachine (TaCZ's scripts) shows it, the server checks
 * the shots and the reload with the same ReloadPlan. No action ever just swallows a key press: what can't happen yet
 * happens as soon as it can (a shot right after the draw, a reload after the bolt).
 *
 * One object per drawn gun. Plain Java: client/test/gunlab runs every gun through every pair of actions.
 */
final class SmpGunActions {
	/** The gun's timings (ms) and rules, from the server's gun-actions.yml. */
	static final class Timing {
		String bolt = "closed_bolt";
		long draw = 300, putAway = 300, aim = 200, sprint = 150, kick = 300, boltMs = 800, boltFeed = 800, charge;
		boolean exitAimOnReload;
		Map<String, Double> reload = new HashMap<>();

		boolean manual() {
			return bolt.equals("manual_action");
		}

		boolean open() {
			return bolt.equals("open_bolt");
		}
	}

	/** The world around the gun. */
	interface Env {
		/** Rounds in the gun; -1 = the server hasn't said yet. */
		int ammo();

		int reserve();

		int cap();

		void fed(int rounds);

		long intervalMs();

		boolean auto();

		/** Worn out (survival): clicks instead of firing. */
		boolean worn();

		int magLevel();

		boolean scoped();

		void shoot();

		void dryFire();

		void reload();

		void cancelReload();

		void trigger(String input);

		/** The last movement (a reload's, an inspect's) is over. */
		boolean handsFree();

		/** A sound of the gun's own (TaCZ display sounds): draw, reload_empty, reload_tactical, inspect, bolt ... */
		void sound(String name);
	}

	/** What the player is doing this frame. */
	static final class Keys {
		boolean fire, aim, sprinting, moving;
		int presses;                    // fire clicks since the last frame
	}

	/** A click that can't fire yet (drawing, the bolt) still counts for this long; coming out of a sprint it always does. */
	private static final long PRESS_KEEP = 300;

	final Timing t;
	private final Env env;
	private final long drawAt;
	private long lastFrame, nextShot = Long.MIN_VALUE / 2, lastShot = Long.MIN_VALUE / 2, boltAt = -1, reloadAt = -1, chargeMs;
	private long pressAt = Long.MIN_VALUE / 2;
	private boolean armed, wantReload, boltFed;
	private ReloadPlan plan;
	private int fed;
	private boolean emptyReload;
	boolean needsBolt;
	private boolean shownAuto;
	private long sprintMs;
	private float aim;
	private boolean aiming, sprinting, moving;
	private long tickAt;

	/** now: when the previous gun is away and this one comes up. */
	SmpGunActions(final Timing t, final Env env, final long now, final boolean needsBolt) {
		this.t = t;
		this.env = env;
		this.drawAt = now;
		this.lastFrame = now;
		this.needsBolt = needsBolt;
		this.shownAuto = env.auto();
	}

	boolean drawing(final long now) {
		return now - drawAt < t.draw;
	}

	boolean bolting() {
		return boltAt >= 0;
	}

	boolean reloading() {
		return plan != null;
	}

	/** Only the closing movement is left. */
	private boolean finishing(final long now) {
		return plan != null && now - reloadAt >= plan.finishing;
	}

	private boolean barrel() {
		return !t.open() && env.ammo() != 0 && !needsBolt;
	}

	float aim() {
		return aim;
	}

	boolean aiming() {
		return aiming;
	}

	long lastShot() {
		return lastShot;
	}

	boolean hasBarrelRound() {
		return barrel();
	}

	/** Rounds besides the one in the chamber. */
	int magazine() {
		return Math.max(0, Math.max(0, env.ammo()) - (barrel() ? 1 : 0));
	}

	int magazineCap() {
		return Math.max(1, env.cap()) - (t.open() ? 0 : 1);
	}

	long shootCoolDown(final long now) {
		return Math.max(0, (t.manual() ? lastShot + t.kick : nextShot) - now);
	}

	int reloadState(final long now) {
		if (plan == null) {
			return SmpGunMachine.NOT_RELOADING;
		}
		return finishing(now) ? emptyReload ? SmpGunMachine.EMPTY_FINISHING : SmpGunMachine.TACTICAL_FINISHING
			: emptyReload ? SmpGunMachine.EMPTY_FEEDING : SmpGunMachine.TACTICAL_FEEDING;
	}

	/** The trigger is being pulled, or a click still waits to fire. */
	private boolean wantsFire(final Keys k) {
		return armed || k.fire && env.auto();
	}

	/** LocalPlayer may start or keep sprinting (TaCZ LivingEntitySprint): not aiming, not loading, not firing. */
	boolean maySprint(final long now, final Keys k) {
		return !aiming && (plan == null || finishing(now)) && !wantReload && !k.fire && !armed;
	}

	void reload() {
		if (plan == null) {
			wantReload = true;
		}
	}

	void inspect(final long now) {
		if (plan == null && boltAt < 0 && !sprinting && !drawing(now)) {
			env.trigger("inspect");
			env.sound(env.ammo() == 0 ? "inspect_empty" : "inspect");
		}
	}

	/** The selector switches at once (env.auto()); the hand only moves to it when it's free: see shownAuto. */
	void fireSelect(final long now) {
		if (plan == null && boltAt < 0 && !drawing(now)) {
			env.trigger("fire_select");
		}
	}

	/** The fire mode the scripts see: they move the hand to the selector when it changes, also in the middle of a
	 *  reload (TaCZ refuses the key there instead). */
	boolean shownAuto() {
		return shownAuto;
	}

	void frame(final long now, final Keys k) {
		long dt = Math.max(0, now - lastFrame);
		lastFrame = now;
		if (k.sprinting && !sprinting) {
			env.trigger("inspect_break_out");  // running off ends a look at the gun (like aiming and firing do)
		}
		sprinting = k.sprinting;
		moving = k.moving;
		if (k.presses > 0) {
			armed = true;
			pressAt = now;
			chargeMs = 0;
		} else if (armed && !k.fire && now - pressAt > PRESS_KEEP && sprintMs == 0 && !(plan != null && plan.tube && finishing(now)) && chargeMs == 0) {
			armed = false;
		}
		sprintMs = Math.max(0, Math.min(t.sprint, sprintMs + (sprinting ? dt : -dt)));
		reloadStep(now);
		boltStep(now);
		if (shownAuto != env.auto() && plan == null && boltAt < 0 && env.handsFree()) {
			shownAuto = env.auto();
		}
		if (wantReload) {
			startReload(now);
		}
		if (wantsFire(k)) {
			fire(now, k, dt);
		} else {
			chargeMs = Math.max(0, chargeMs - dt);
		}
		aiming = k.aim && !(t.exitAimOnReload && plan != null);
		float step = dt / (float) Math.max(1, t.aim);
		aim = Math.max(0, Math.min(1, aim + (aiming ? step : -step)));
		if (now - tickAt >= 50) {              // TaCZ asks once per tick
			tickAt = now;
			env.trigger(sprinting && !aiming ? "run" : moving ? "walk" : "idle");
		}
	}

	// ------------------------------------------------------------------ reload

	private void startReload(final long now) {
		int ammo = env.ammo(), cap = env.cap();
		if (plan != null || ammo < 0 || ammo >= cap || env.reserve() <= 0) {
			wantReload = false;
			return;
		}
		// after the shot's kick, the bolt and the draw; until then the press waits
		if (drawing(now) || boltAt >= 0 || needsBolt && ammo > 0 || now - lastShot < 100) {
			return;
		}
		wantReload = false;
		plan = ReloadPlan.of(t.reload, ammo, cap, env.reserve(), env.magLevel(), env.scoped());
		if (plan == null) {
			return;
		}
		emptyReload = ammo == 0;
		reloadAt = now;
		fed = 0;
		armed = false;
		env.reload();
		env.trigger("reload");
		env.sound(emptyReload ? "reload_empty" : "reload_tactical");
	}

	private void reloadStep(final long now) {
		if (plan == null) {
			return;
		}
		while (fed < plan.at.length && now - reloadAt >= plan.at[fed]) {
			env.fed(plan.rounds[fed++]);
			needsBolt = false;
		}
		if (now - reloadAt >= plan.end) {
			plan = null;
		}
	}

	// ------------------------------------------------------------------ bolt / pump

	private void boltStep(final long now) {
		if (boltAt >= 0) {
			if (!boltFed && now - boltAt >= t.boltFeed) {
				boltFed = true;
				needsBolt = false;
			}
			if (now - boltAt >= t.boltMs) {
				boltAt = -1;
			}
		} else if (t.manual() && needsBolt && env.ammo() > 0 && plan == null && !drawing(now) && now - lastShot >= t.kick) {
			boltAt = now;
			boltFed = false;
			env.trigger("blot");
			env.sound("bolt");
		}
	}

	// ------------------------------------------------------------------ fire

	private void fire(final long now, final Keys k, final long dt) {
		int ammo = env.ammo();
		if (plan != null) {
			if (armed && plan.tube && !finishing(now) && ammo > 0) {      // shells are in: close up and shoot
				plan = plan.cut(now - reloadAt);
				env.cancelReload();
				env.trigger("cancel_reload");
			}
			return;
		}
		if (drawing(now) || boltAt >= 0 || sprinting || sprintMs > 0 || now < nextShot) {
			return;
		}
		if (ammo == 0 || env.worn()) {
			if (armed) {
				env.dryFire();
			}
			armed = false;
			return;
		}
		if (needsBolt) {
			return;
		}
		if (t.charge > 0) {                    // the revolver: the hammer goes back first
			chargeMs += dt;
			if (chargeMs < t.charge) {
				return;
			}
			chargeMs = 0;
		}
		armed = false;
		// keep the gun's own rhythm: a frame that comes a little late doesn't slow full auto down
		nextShot = (now - nextShot <= 50 ? nextShot : now) + env.intervalMs();
		env.shoot();                               // (before lastShot moves: the scripts compare with the shot before)
		env.trigger("shoot");
		lastShot = now;
		if (t.manual()) {
			needsBolt = true;
		}
	}

	boolean charging() {
		return t.charge > 0 && chargeMs > 0;
	}
}
