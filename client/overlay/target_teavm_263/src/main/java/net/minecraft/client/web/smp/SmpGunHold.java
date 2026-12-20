// SMP lockdown for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.google.gson.JsonObject;
import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.resources.sounds.SimpleSoundInstance;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundEvent;
import net.minecraft.world.item.ItemStack;
import org.joml.Matrix3f;
import org.joml.Matrix4f;

/**
 * One gun in hand, from the draw until it's put away (docs/GUNS-PLAN.md § Actions): SmpGunActions says what may happen,
 * SmpGunMachine plays TaCZ's script for it, and this ties both to the player, the server (SmpGunNet) and the sounds.
 */
final class SmpGunHold implements SmpGunActions.Env, SmpGunMachine.View {
	/** Per slot + gun: a round still has to be worked in (bolt / pump), also after putting the gun away. */
	private static final Map<String, Boolean> UNBOLTED = new HashMap<>();
	private static final Map<String, Integer> SIGHT = new HashMap<>();     // slot + gun + optic -> zoom step

	final SmpGuns.Gun gun;
	final int slot;
	final String key;
	final boolean known;                     // the server's numbers were there when it was drawn
	final SmpGunActions actions;
	final SmpGunMachine machine;
	final long drawAt;
	private final SmpGunActions.Timing timing;
	private final long aimBase;
	private boolean started;
	long gone;                               // put away: when it's out of sight, 0 = in use
	ItemStack stack;
	SmpGunParts.Look look;
	private String raw = "";
	private long now;
	private SimpleSoundInstance playing;     // the gun's own long sound: the next one cuts it (TaCZ stopPlayGunSound)
	private boolean playingInspect;

	/** Ejected cases in flight: which port, when, the random part of the throw, the port's pose once drawn. */
	static final class Shell {
		final long t;
		final int port;
		final float rx, ry, rz;
		Matrix4f pose;
		Matrix3f normal;

		Shell(final long t, final int port, final float[] r) {
			this.t = t;
			this.port = port;
			this.rx = (float) Math.random() * r[0];
			this.ry = (float) Math.random() * r[1];
			this.rz = (float) Math.random() * r[2];
		}
	}

	final java.util.ArrayDeque<Shell> shells = new java.util.ArrayDeque<>();

	/** at: when it comes up (the gun before it is put away first). */
	SmpGunHold(final SmpGuns.Gun gun, final int slot, final ItemStack stack, final long at) {
		this.gun = gun;
		this.slot = slot;
		this.key = slot + "/" + gun.id;
		this.drawAt = at;
		this.now = at;
		JsonObject a = SmpGunNet.ready(gun.id) ? SmpGunNet.actions(gun.id) : null;
		known = a != null;
		timing = a == null ? new SmpGunActions.Timing() : SmpGunTiming.parse(a);
		aimBase = timing.aim;
		wear(stack);
		actions = new SmpGunActions(timing, this, at, timing.manual() && UNBOLTED.getOrDefault(key, false));
		machine = new SmpGunMachine(gun.script(), gun.anims, gun.model.bones.keySet(), this);
	}

	/** The item changed (ammo, wear, attachments): the same gun stays in hand. */
	void wear(final ItemStack s) {
		stack = s;
		String r = SmpGunParts.raw(s);
		if (look == null || !r.equals(raw)) {
			raw = r;
			look = SmpGunParts.look(gun, r);
			timing.aim = SmpGunParts.aimMs(aimBase, look);
		}
	}

	/** Every frame, also in third person: the rules, then the animation. */
	void frame(final long ms, final SmpGunActions.Keys keys) {
		now = ms;
		if (ms < drawAt) {
			return;
		}
		long ns = ms * 1_000_000;
		if (!started) {
			started = true;
			machine.start(ns);
			sound("draw");
		}
		if (gone == 0) {
			actions.frame(ms, keys);
			UNBOLTED.put(key, actions.needsBolt);
		}
		machine.update(ns);
		while (!shells.isEmpty() && ms - shells.peekFirst().t > gun.shellLife * 1000) {
			shells.pollFirst();
		}
	}

	boolean started() {
		return started;
	}

	/** Away with it: no longer than it has been up for (TaCZ), so flicking past a gun is quick. Returns the time. */
	long putAway(final long ms) {
		long time = Math.min(timing.putAway, Math.max(0, ms - drawAt));
		gone = ms + time;
		machine.putAway(time / 1000f);
		sound("put_away");
		return time;
	}

	/** This gun's sounds stop (it's gone, or dropped). */
	void quiet() {
		if (playing != null) {
			Minecraft.getInstance().getSoundManager().stop(playing);
			playing = null;
		}
	}

	// ------------------------------------------------------------------ the optic's sights and zoom levels (Z)

	private String sightKey() {
		return key + "/" + (look.optic() == null ? "" : look.optic().id);
	}

	private int step() {
		return SIGHT.getOrDefault(sightKey(), 0);
	}

	boolean nextSight() {
		SmpGunParts.Attach o = look.optic();
		if (o == null || o.zooms.length < 2) {
			return false;
		}
		SIGHT.put(sightKey(), (step() + 1) % o.zooms.length);
		return true;
	}

	float zoom() {
		SmpGunParts.Attach o = look.optic();
		return o == null ? SmpGunNet.num(gun.id, "zoom", gun.ironZoom) : o.zooms[step() % o.zooms.length];
	}

	int view() {
		SmpGunParts.Attach o = look.optic();
		return o == null ? 0 : o.views[step() % o.views.length] - 1;
	}

	float aimedFov() {
		SmpGunParts.Attach o = look.optic();
		return o == null ? gun.aimedFov : o.viewsFov[step() % o.viewsFov.length];
	}

	// ------------------------------------------------------------------ SmpGunActions.Env

	@Override
	public int ammo() {
		return SmpGunNet.ammo(gun.id);
	}

	@Override
	public int reserve() {
		return SmpGunNet.reserve(gun.id);
	}

	@Override
	public int cap() {
		return Math.round(SmpGunNet.num(gun.id, "mag", 1));
	}

	@Override
	public void fed(final int rounds) {
		SmpGunNet.fed(gun.id, rounds);
	}

	@Override
	public long intervalMs() {
		return SmpGunNet.fireIntervalMs(gun.id);
	}

	@Override
	public boolean auto() {
		return SmpGuns.autoNow(gun.id);
	}

	@Override
	public boolean worn() {
		return stack.isDamageableItem() && stack.getDamageValue() >= stack.getMaxDamage() - 1;
	}

	@Override
	public int magLevel() {
		return look.magLevel();
	}

	@Override
	public boolean scoped() {
		return look.fitted().containsKey("scope");
	}

	@Override
	public void shoot() {
		if (playingInspect) {
			quiet();
		}
		boolean quiet = SmpGunParts.silenced(look) && gun.silenceSound != null;
		if (!quiet) {
			SmpGuns.flash();
		}
		String s = quiet ? gun.silenceSound : gun.shootSound;
		if (s != null) {
			play(s);
		}
		SmpGunView.shot(now);
		SmpGunNet.shoot(gun.id, actions.aim() > 0.5f, (int) (now ^ (now >>> 17)));
		SmpGunFx.recoil(gun.id, actions.aim());
	}

	@Override
	public void dryFire() {
		play("smpguns:dry_fire");
	}

	@Override
	public void reload() {
		SmpGunNet.reload(gun.id);
	}

	@Override
	public void cancelReload() {
		quiet();
		SmpGunNet.cancelReload(gun.id);
	}

	@Override
	public void trigger(final String input) {
		if (input.equals("inspect_break_out") && playingInspect) {
			quiet();
		}
		machine.trigger(input);
	}

	@Override
	public boolean handsFree() {
		return machine.handsFree();
	}

	/** SoundPlayManager: one long sound of the gun's own at a time. */
	@Override
	public void sound(final String name) {
		quiet();
		String id = gun.sounds.get(name);
		if (id != null) {
			playing = play(id);
			playingInspect = name.startsWith("inspect");
		}
	}

	static SimpleSoundInstance play(final String id) {
		try {
			SimpleSoundInstance s = SimpleSoundInstance.forUI(SoundEvent.createVariableRangeEvent(Identifier.parse(id)), 1f, 1f);
			Minecraft.getInstance().getSoundManager().play(s);
			return s;
		} catch (Throwable t) {
			System.out.println("[smp] gun sound " + id + ": " + t);
			return null;
		}
	}

	// ------------------------------------------------------------------ SmpGunMachine.View (what the scripts ask)

	@Override
	public boolean bulletInBarrel() {
		return actions.hasBarrelRound();
	}

	@Override
	public int ammoCount() {
		return actions.magazine();
	}

	@Override
	public int maxAmmo() {
		return actions.magazineCap();
	}

	@Override
	public boolean hasAmmoToConsume() {
		return reserve() > 0;
	}

	@Override
	public int fireMode() {
		return actions.shownAuto() ? SmpGunMachine.AUTO : SmpGunMachine.SEMI;
	}

	@Override
	public float aimProgress() {
		return actions.aim();
	}

	@Override
	public boolean aiming() {
		return actions.aiming();
	}

	@Override
	public long shootInterval() {
		return intervalMs();
	}

	@Override
	public long shootCoolDown() {
		return actions.shootCoolDown(now);
	}

	@Override
	public long lastShot() {
		return actions.lastShot();
	}

	@Override
	public int reloadState() {
		return actions.reloadState(now);
	}

	@Override
	public boolean input(final int which) {
		var p = Minecraft.getInstance().player;
		if (p == null) {
			return false;
		}
		var k = p.input.keyPresses;
		return switch (which) {
			case 0 -> k.forward();
			case 1 -> k.backward();
			case 2 -> k.left();
			case 3 -> k.right();
			default -> k.jump();
		};
	}

	@Override
	public boolean onGround() {
		var p = Minecraft.getInstance().player;
		return p != null && p.onGround();
	}

	@Override
	public boolean crouching() {
		var p = Minecraft.getInstance().player;
		return p != null && p.isCrouching();
	}

	@Override
	public boolean canSlide() {
		return gun.canSlide;
	}

	@Override
	public float walkDist() {
		Minecraft mc = Minecraft.getInstance();
		return mc.player == null ? 0
			: -mc.player.avatarState().getBackwardsInterpolatedWalkDistance(mc.getDeltaTracker().getGameTimeDeltaPartialTick(true));
	}

	/** (TaCZ: what the player fitted, not the parts a gun comes with) */
	@Override
	public String attachment(final String type) {
		SmpGunParts.Attach a = look.fitted().get(type.toLowerCase(java.util.Locale.ROOT));
		return a == null ? "tacz:empty" : "tacz:" + a.id;
	}

	@Override
	public SmpLua.Table params() {
		return gun.params;
	}

	@Override
	public void popShell(final int port) {
		if (gun.shellParts != null) {
			if (shells.size() > 32) {
				shells.pollFirst();
			}
			shells.addLast(new Shell(now, port, gun.shellR));
		}
	}

	/** A timed sound of the running animation (mag out, mag in, bolt ...). */
	@Override
	public void timedSound(final String id) {
		String alias = gun.soundAlias.get(id.startsWith("smpguns:") ? id.replace("smpguns:", "tacz:") : id);
		if (alias != null) {
			play(alias);
		} else if (id.indexOf(':') > 0) {
			play(id.replace("tacz:", "smpguns:"));
		}
	}

	/** The pose the script gives the model this frame, plus which rounds and parts show. */
	void pose(final SmpGunModel m) {
		for (SmpGunModel.Bone b : m.bones.values()) {
			SmpGunMachine.BonePose p = machine.bones.get(b.name);
			b.ox = p.x;
			b.oy = p.y;
			b.oz = p.z;
			b.sx = p.sx;
			b.sy = p.sy;
			b.sz = p.sz;
			b.turn.set(p.q);
		}
		SmpGunParts.showFor(m, look, actions.hasBarrelRound(), actions.magazine() > 0);
		SmpGunModel.Bone extra = m.bones.get("additional_magazine");
		if (extra != null) {
			extra.hidden = !machine.extraMag;
		}
	}

	static void forget() {
		UNBOLTED.clear();
		SIGHT.clear();
	}
}
