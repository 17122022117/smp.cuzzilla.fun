package net.minecraft.client.web.smp;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.HashMap;
import java.util.Map;
import java.util.concurrent.ConcurrentLinkedQueue;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.network.protocol.common.ServerboundCustomPayloadPacket;
import net.minecraft.network.protocol.common.custom.DiscardedPayload;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Player;

/**
 * The smp:gun channel (docs/GUNS-PLAN.md § Protocol). Big-endian DataOutput, one message per payload, first byte = type.
 * The server half is smp-polish GunProtocol (same numbers; change both together).
 *
 * client → server: 0 HELLO(int version) · 1 SHOOT(int seq, utf gun, double ex ey ez, float yaw pitch, byte aiming,
 *                  int spreadSeed) · 2 RELOAD(utf gun) · 3 CANCEL_RELOAD(utf gun: a shot cuts a shell-by-shell reload)
 * server → client: 0 SPEC(int n, n bytes UTF-8 json: {"guns": {id: {rpm, auto, mag, actions: gun-actions.yml, ...}}}) · 1 CONFIRM(int seq, byte kind 0 miss
 *                  1 hit 2 head 3 kill, float damage) · 2 AMMO(utf gun, int mag, int reserve, int seq: the last shot
 *                  it counts, int fed: rounds reloaded since HELLO) · 3 REMOTE_SHOT(int
 *                  entity, utf gun, double x y z) · 4 RELOAD_DONE(utf gun, int mag, int reserve) · 5 HURT_FROM(double x z) · 6 FLASH(float strength) · 7 HELD(utf gun, int n, json: the held gun's numbers with attachments)
 */
final class SmpGunNet {
	static final int VERSION = 1;
	static final Identifier CHANNEL = Identifier.fromNamespaceAndPath("smp", "gun");
	private static final Identifier REGISTER = Identifier.fromNamespaceAndPath("minecraft", "register");
	private static final ConcurrentLinkedQueue<byte[]> IN = new ConcurrentLinkedQueue<>();
	private static ClientPacketListener said;     // the connection we said hello on
	private static int seq;
	private static final Map<String, JsonObject> SPEC = new HashMap<>();
	private static final Map<String, int[]> AMMO = new HashMap<>();   // gun -> {mag, reserve} as the server last said
	/** What we did since then: shots it hasn't counted yet, rounds our reload put in before its own did. */
	private static int seqSeen, seqFrom, fed, fedSeen;
	/** The running reload: `fed` when it began and the rounds its own steps put in since. */
	private static int planBase, planDone;
	private static String predicted = "";      // the gun those belong to
	private static long fedAt;

	private SmpGunNet() {
	}

	static void install() {
		DiscardedPayload.webIncoming = (id, data) -> {
			if (CHANNEL.equals(id)) {
				IN.add(data);
			}
		};
	}

	// ------------------------------------------------------------------ spec table

	private static JsonObject spec(final String gun) {
		return SPEC.get(gun);
	}

	static boolean ready(final String gun) {
		return SPEC.containsKey(gun);
	}

	static long fireIntervalMs(final String gun) {
		JsonObject s = spec(gun);
		int rpm = s != null && s.has("rpm") ? s.get("rpm").getAsInt() : 0;
		return rpm <= 0 ? Long.MAX_VALUE / 4 : 60000L / rpm;
	}

	static boolean isAuto(final String gun) {
		JsonObject s = spec(gun);
		return s != null && s.has("auto") && s.get("auto").getAsBoolean();
	}

	/** The held gun's numbers with its attachments (server HELD): they win over the plain spec for that gun. */
	private static String heldGun;
	private static JsonObject heldNums;

	static float num(final String gun, final String key, final float dflt) {
		if (gun.equals(heldGun) && heldNums != null && heldNums.has(key)) {
			return heldNums.get(key).getAsFloat();
		}
		JsonObject s = spec(gun);
		return s != null && s.has(key) ? s.get(key).getAsFloat() : dflt;
	}

	static String name(final String gun) {
		JsonObject s = spec(gun);
		return s != null && s.has("name") ? s.get("name").getAsString() : gun;
	}

	/** The gun's timings and action rules (SmpGunTiming), or null until the server told us. */
	static JsonObject actions(final String gun) {
		JsonObject s = spec(gun);
		return s != null && s.has("actions") && s.get("actions").isJsonObject() ? s.getAsJsonObject("actions") : null;
	}

	private static int ahead(final String gun) {
		if (!gun.equals(predicted)) {
			return 0;
		}
		if (fed != fedSeen && System.currentTimeMillis() - fedAt > 2500) {
			planBase -= fed - fedSeen;             // (a reload still running counts on from the server's number)
			fed = fedSeen;                         // the server didn't see it that way (the gun left the hand in time)
		}
		return fed - fedSeen;
	}

	/** Rounds in the held gun, our own shots and reload steps the server hasn't answered yet included; -1 = not told. */
	static int ammo(final String gun) {
		int[] a = AMMO.get(gun);
		return a == null ? -1 : Math.max(0, a[0] + ahead(gun) - (gun.equals(predicted) ? seq - Math.max(seqFrom, seqSeen) : 0));
	}

	static int reserve(final String gun) {
		int[] a = AMMO.get(gun);
		return a == null ? 0 : Math.max(0, a[1] - ahead(gun));
	}

	/** A reload step put rounds in (the server does the same a moment later). */
	static void fed(final String gun, final int rounds) {
		mine(gun);
		// up to where this reload stands, not "more": when our frame is late (a hitch) the server's AMMO has already
		// counted the same rounds, and adding them again showed a magazine of 2 as 4 (two shots the server refused)
		planDone += rounds;
		fed = Math.max(fed, planBase + planDone);
		fedAt = System.currentTimeMillis();
	}

	private static void mine(final String gun) {
		if (!gun.equals(predicted)) {
			predicted = gun;
			seqFrom = seq;
			fed = fedSeen;
		}
	}

	// ------------------------------------------------------------------ out

	private static void send(final byte[] data) {
		ClientPacketListener c = Minecraft.getInstance().getConnection();
		if (c != null) {
			c.send(new ServerboundCustomPayloadPacket(new DiscardedPayload(CHANNEL, data)));
		}
	}

	/** Once per connection: register the channel (Paper only sends plugin messages on registered channels), hello. */
	private static void hello() {
		ClientPacketListener c = Minecraft.getInstance().getConnection();
		if (c == null || c == said || Minecraft.getInstance().player == null) {
			return;
		}
		said = c;
		SPEC.clear();
		AMMO.clear();
		seq = seqSeen = seqFrom = fed = fedSeen = planBase = planDone = 0;
		heldGun = null;
		c.send(new ServerboundCustomPayloadPacket(new DiscardedPayload(REGISTER, CHANNEL.toString().getBytes(StandardCharsets.UTF_8))));
		try {
			ByteArrayOutputStream b = new ByteArrayOutputStream();
			DataOutputStream o = new DataOutputStream(b);
			o.writeByte(0);
			o.writeInt(VERSION);
			send(b.toByteArray());
		} catch (Exception e) {
			System.out.println("[smp] gun hello: " + e);
		}
	}

	/** Predicted shot: the server checks rate, ammo and aim, raytraces (lag-compensated) and answers CONFIRM. */
	static int shoot(final String gun, final boolean aiming, final int spreadSeed) {
		Player p = Minecraft.getInstance().player;
		if (p == null) {
			return -1;
		}
		mine(gun);
		try {
			ByteArrayOutputStream b = new ByteArrayOutputStream();
			DataOutputStream o = new DataOutputStream(b);
			o.writeByte(1);
			o.writeInt(++seq);
			o.writeUTF(gun);
			o.writeDouble(p.getX());
			o.writeDouble(p.getEyeY());
			o.writeDouble(p.getZ());
			o.writeFloat(p.getYRot());
			o.writeFloat(p.getXRot());
			o.writeByte(aiming ? 1 : 0);
			o.writeInt(spreadSeed);
			send(b.toByteArray());
		} catch (Exception e) {
			System.out.println("[smp] gun shoot: " + e);
		}
		return seq;
	}

	static void reload(final String gun) {
		mine(gun);
		planBase = fed;
		planDone = 0;
		told(2, gun);
	}

	/** R with no round left to load: the same request, answered with a line that names the ammo (at most every 5 s). */
	static void nothingToLoad(final String gun) {
		told(2, gun);
	}

	static void cancelReload(final String gun) {
		told(3, gun);
	}

	private static void told(final int type, final String gun) {
		try {
			ByteArrayOutputStream b = new ByteArrayOutputStream();
			DataOutputStream o = new DataOutputStream(b);
			o.writeByte(type);
			o.writeUTF(gun);
			send(b.toByteArray());
		} catch (Exception e) {
			System.out.println("[smp] gun reload: " + e);
		}
	}

	// ------------------------------------------------------------------ in (frame thread)

	static void drain() {
		hello();
		byte[] data;
		while ((data = IN.poll()) != null) {
			try {
				DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
				switch (in.readByte()) {
					case 0 -> {
						byte[] raw = new byte[in.readInt()];
						in.readFully(raw);
						JsonObject root = JsonParser.parseString(new String(raw, StandardCharsets.UTF_8)).getAsJsonObject();
						SPEC.clear();
						for (Map.Entry<String, JsonElement> e : root.getAsJsonObject("guns").entrySet()) {
							SPEC.put(e.getKey(), e.getValue().getAsJsonObject());
						}
					}
					case 1 -> SmpGunFx.confirm(in.readInt(), in.readByte(), in.readFloat());
					case 2, 4 -> {
						String gun = in.readUTF();
						AMMO.put(gun, new int[] {in.readInt(), in.readInt()});
						if (in.available() >= 8) {
							seqSeen = in.readInt();
							fedSeen = in.readInt();
							if (!gun.equals(predicted) || fed < fedSeen) {
								fed = fedSeen;
							}
						} else {
							seqSeen = seq;
							fed = fedSeen;
						}
					}
					case 5 -> SmpGunFx.hurtFrom(in.readDouble(), in.readDouble());
					case 6 -> SmpGunFx.flashed(in.readFloat());
					case 7 -> {
						heldGun = in.readUTF();
						byte[] j = new byte[in.readInt()];
						in.readFully(j);
						heldNums = JsonParser.parseString(new String(j, java.nio.charset.StandardCharsets.UTF_8)).getAsJsonObject();
					}
					case 3 -> SmpGunFx.remoteShot(in.readInt(), in.readUTF(), in.readDouble(), in.readDouble(), in.readDouble());
					case 8 -> SmpGunFx.impact(in.readDouble(), in.readDouble(), in.readDouble(), in.readByte());
					default -> {
					}
				}
			} catch (Exception e) {
				System.out.println("[smp] gun message: " + e);
			}
		}
	}
}
