// SMP: the smp:qol channel, client half (QoL batch 4). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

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
import net.minecraft.world.item.ItemStack;

/**
 * The smp:qol channel (docs/QOL4-PLAN.md § Client ↔ server). Big-endian DataOutput, one message per payload, first
 * byte = type. The server half is smp-polish QolNet (same numbers; change both together).
 *
 * client → server: 0 HELLO(int version) · 1 SORT(int window, byte area: 0 the open container, 1 own main inventory)
 *                  2 QUICK_STACK(int window) · 3 CRAFT(byte op: 0 rotate 1 spread 2 clear, int window, int state)
 *                  4 TRASH(int window, int state, int seq)
 * server → client: 0 FEATURES(int bits: 1 sort, 2 quick-stack, 4 crafting buttons, 8 trash) · 1 VIEW(int window,
 *                  byte flags: 1 = the open container can be sorted) · 2 TRASHED(int seq, byte result: 1 = the trash slot
 *                  holds what that request deleted, 0 = empty, 2 = nothing changed; seq -1 = emptied by a death)
 *
 * UX only: the server checks every request again (window id, state id, rules) and moves the items itself.
 */
public final class SmpQolNet {
	static final int VERSION = 1;
	static final Identifier CHANNEL = Identifier.fromNamespaceAndPath("smp", "qol");
	private static final Identifier REGISTER = Identifier.fromNamespaceAndPath("minecraft", "register");
	public static final int F_SORT = 1, F_QUICK = 2, F_CRAFT = 4, F_TRASH = 8;
	public static final int AREA_TOP = 0, AREA_MAIN = 1;
	public static final int ROTATE = 0, SPREAD = 1, CLEAR = 2;

	private static final ConcurrentLinkedQueue<byte[]> IN = new ConcurrentLinkedQueue<>();
	private static ClientPacketListener said;
	private static int features;
	private static int viewWindow = -1, viewFlags;
	/** The trash slot: what it shows (null = empty), and what each unanswered request carried. */
	private static ItemStack trashShown;
	private static final Map<Integer, ItemStack> pending = new HashMap<>();
	private static int seq;
	/** Client-side spam guard (the server has its own budget): one press per button per this many ms. */
	private static final long PRESS_GAP_MS = 120;
	private static final long[] lastPress = new long[8];

	private SmpQolNet() {
	}

	/** Takes smp:qol payloads; anything else goes on to the hook that was there (SmpGunNet). */
	static void install() {
		java.util.function.BiConsumer<Identifier, byte[]> before = DiscardedPayload.webIncoming;
		DiscardedPayload.webIncoming = (id, data) -> {
			if (CHANNEL.equals(id)) {
				IN.add(data);
			} else if (before != null) {
				before.accept(id, data);
			}
		};
	}

	public static boolean has(final int bit) {
		return (features & bit) != 0;
	}

	/** The server said the container in this window can be sorted. */
	public static boolean sortable(final int window) {
		return window == viewWindow && (viewFlags & 1) != 0;
	}

	public static ItemStack trashShown() {
		return trashShown;
	}

	// ------------------------------------------------------------------ out

	private interface Body {
		void write(DataOutputStream o) throws java.io.IOException;
	}

	private static boolean send(final int type, final Body body) {
		ClientPacketListener c = Minecraft.getInstance().getConnection();
		if (c == null || c != said) {
			return false;
		}
		long now = System.currentTimeMillis();
		if (type < lastPress.length && now - lastPress[type] < PRESS_GAP_MS) {
			return false;
		}
		lastPress[type] = now;
		try {
			ByteArrayOutputStream b = new ByteArrayOutputStream();
			DataOutputStream o = new DataOutputStream(b);
			o.writeByte(type);
			body.write(o);
			c.send(new ServerboundCustomPayloadPacket(new DiscardedPayload(CHANNEL, b.toByteArray())));
			return true;
		} catch (Exception e) {
			System.out.println("[smp] qol send: " + e);
			return false;
		}
	}

	public static void sort(final int window, final int area) {
		send(1, o -> {
			o.writeInt(window);
			o.writeByte(area);
		});
	}

	public static void quickStack(final int window) {
		send(2, o -> o.writeInt(window));
	}

	public static void craft(final int op, final int window, final int state) {
		send(3, o -> {
			o.writeByte(op);
			o.writeInt(window);
			o.writeInt(state);
		});
	}

	/** Deletes the cursor item (carried non-empty) or asks for the last one back. True when the request went out. */
	public static boolean trash(final int window, final int state, final ItemStack carried) {
		int s = ++seq;
		boolean sent = send(4, o -> {
			o.writeInt(window);
			o.writeInt(state);
			o.writeInt(s);
		});
		if (sent && carried != null && !carried.isEmpty()) {
			pending.put(s, carried.copy());
		}
		return sent;
	}

	// ------------------------------------------------------------------ connection

	/** Once per connection: register the channel (Paper only sends plugin messages on registered channels), hello. */
	private static void hello() {
		Minecraft mc = Minecraft.getInstance();
		ClientPacketListener c = mc.getConnection();
		if (c == null || c == said || mc.player == null) {
			return;
		}
		said = c;
		features = 0;
		viewWindow = -1;
		trashShown = null;
		pending.clear();
		c.send(new ServerboundCustomPayloadPacket(new DiscardedPayload(REGISTER, CHANNEL.toString().getBytes(StandardCharsets.UTF_8))));
		try {
			ByteArrayOutputStream b = new ByteArrayOutputStream();
			DataOutputStream o = new DataOutputStream(b);
			o.writeByte(0);
			o.writeInt(VERSION);
			c.send(new ServerboundCustomPayloadPacket(new DiscardedPayload(CHANNEL, b.toByteArray())));
		} catch (Exception e) {
			System.out.println("[smp] qol hello: " + e);
		}
	}

	/** Every frame (SmpLock.frame): hello on a new connection, then the server's messages. */
	static void drain() {
		hello();
		byte[] data;
		while ((data = IN.poll()) != null) {
			try {
				DataInputStream in = new DataInputStream(new ByteArrayInputStream(data));
				switch (in.readByte()) {
					case 0 -> features = in.readInt();
					case 1 -> {
						viewWindow = in.readInt();
						viewFlags = in.readByte();
					}
					case 2 -> {
						int s = in.readInt();
						int result = in.readByte();
						ItemStack it = pending.remove(s);
						if (result == 1 && it != null) {
							trashShown = it;
						} else if (result == 0) {
							trashShown = null;
						}
						// older requests can't be answered any more (the server answers in order)
						pending.keySet().removeIf(k -> k < s);
					}
					default -> {
					}
				}
			} catch (Exception e) {
				System.out.println("[smp] qol message: " + e);
			}
		}
	}

	/** Test probe state (SmpLock's JS bridge): features, the sortable window, the trash slot. */
	public static String probe() {
		return "{\"features\":" + features + ",\"view\":" + viewWindow + ",\"viewFlags\":" + viewFlags
			+ ",\"trash\":" + (trashShown == null ? "null" : "\"" + trashShown.getItem() + " x" + trashShown.getCount() + "\"") + "}";
	}
}
