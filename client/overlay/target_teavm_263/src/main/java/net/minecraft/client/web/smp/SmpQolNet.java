// SMP: the smp:qol channel, client half (QoL batch 4). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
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
 *                  4 TRASH(int window, int state, int seq) · 8 TYPING (SmpTyping) · 9 FRIENDS (SmpFriends) · 10 PICTURES (SmpPictures) · 11 REEL (SmpReel) · 12 LIVE (SmpLive) · 16-19 TVs (SmpTvNet) · 22 CARDS (SmpCards) · 23 LINKS (SmpLinks)
 * server → client: 0 FEATURES(int bits: 1 sort, 2 quick-stack, 4 crafting buttons, 8 trash) · 1 VIEW(int window,
 *                  byte flags: 1 = the open container can be sorted) · 2 TRASHED(int seq, byte result: 1 = the trash slot
 *                  holds what that request deleted, 0 = empty, 2 = nothing changed; seq -1 = emptied by a death) · 6 SHOPS (SmpShopMarkers) · 7 TYPED (SmpTyping)
 *                  · 8 FRIENDS (SmpFriends) · 9 PICTURE (SmpPictures) · 11 REEL (SmpReel) · 12 LIVE (SmpLive) · 16-19 TVs (SmpTvNet) · 20 HUD(byte: 1 = no minimap while driving on a track)
 *                  · 21 DRIFT (SmpDriftHud) · 22 CARDS (SmpCards) · 23 LINKS (SmpLinks)
 *
 * UX only: the server checks every request again (window id, state id, rules) and moves the items itself.
 */
public final class SmpQolNet {
	static final int VERSION = 1;
	static final Identifier CHANNEL = Identifier.fromNamespaceAndPath("smp", "qol");
	private static final Identifier REGISTER = Identifier.fromNamespaceAndPath("minecraft", "register");
	public static final int F_SORT = 1, F_QUICK = 2, F_CRAFT = 4, F_TRASH = 8, F_LADDER = 16, F_MOUSE = 32, F_PEEK = 64, F_FEED = 128, F_PING = 256, F_ACT = 512, F_TYPING = 1024, F_FRIENDS = 2048, F_PICTURES = 4096, F_REEL = 8192, F_LIVE = 16384, F_SLEEP = 32768, F_TV = 65536, F_HUD = 1 << 18, F_CARDS = 1 << 19, F_LINKS = 1 << 20, F_NO_MAP = 1 << 24, F_NEAR_NAMES = 1 << 25;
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

	/** The server said this window is a button menu (a chest shop's menus): no inventory buttons, no mouse tweaks. */
	public static boolean buttonMenu(final int window) {
		return window == viewWindow && (viewFlags & 2) != 0;
	}

	public static ItemStack trashShown() {
		return trashShown;
	}

	// ------------------------------------------------------------------ out

	interface Body {
		void write(DataOutputStream o) throws java.io.IOException;
	}

	static boolean send(final int type, final Body body) {
		ClientPacketListener c = Minecraft.getInstance().getConnection();
		if (c == null || c != said) {
			return false;
		}
		long now = System.currentTimeMillis();
		if (type < lastPress.length && now - lastPress[type] < PRESS_GAP_MS) {
			return false;
		}
		if (type < lastPress.length) {                          // (from 8 on, their own pace: typing, friends, pictures)
			lastPress[type] = now;
		}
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

	// ------------------------------------------------------------------ look-at lines (LookNet on the server)

	private static long lookSentKey = Long.MIN_VALUE, lookSentAt, gotKey = Long.MIN_VALUE;
	private static List<String> got = List.of();
	private static int lookVersion;

	/** A look-at target's key: an entity id or a block position. */
	public static long lookKey(final int kind, final int id, final int x, final int y, final int z) {
		return kind == 0 ? (1L << 62) | (id & 0xFFFFFFFFL) : (2L << 62) ^ net.minecraft.core.BlockPos.asLong(x, y, z);
	}

	/**
	 * Every frame while the look-at panel is on and the target is something the server may know more about: asks when
	 * the target changed (at most every 200 ms) and once a second while it stays (countdowns, a chest's contents).
	 */
	public static void wantLook(final int kind, final int id, final int x, final int y, final int z) {
		long key = lookKey(kind, id, x, y, z), now = System.currentTimeMillis();
		if (key != lookSentKey ? now - lookSentAt < 200 : now - lookSentAt < 1000) {
			return;
		}
		if (send(5, o -> {
			o.writeByte(kind);
			o.writeInt(id);
			o.writeInt(x);
			o.writeInt(y);
			o.writeInt(z);
		})) {
			lookSentKey = key;
			lookSentAt = now;
		}
	}

	/** Ping the block at x y z (SmpPings): the server checks distance and its rate limit, then relays it. */
	public static void ping(final int x, final int y, final int z) {
		send(6, o -> {
			o.writeInt(x);
			o.writeInt(y);
			o.writeInt(z);
		});
	}

	/** The server's lines for that target, or null when it hasn't answered for it (yet). */
	public static List<String> lookLines(final long key) {
		return key == gotKey ? got : null;
	}

	/** Drops the last answer (the block under it changed: its old lines must not show for the new one). */
	public static void forgetLook() {
		gotKey = lookSentKey = Long.MIN_VALUE;
		got = List.of();
		lookVersion++;
	}

	/** Changes with every answer: part of the panel's cache key. */
	public static int lookVersion() {
		return lookVersion;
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
		gotKey = lookSentKey = Long.MIN_VALUE;
		got = List.of();
		pending.clear();
		SmpHud.driving = false;
		SmpActivity.reset();
		SmpShopMarkers.reset();
		SmpFriends.reset();
		SmpTyping.reset();
		SmpPictures.reset();
		SmpTvNet.reset();
		SmpReel.reset();
		SmpDriftHud.reset();
		SmpCards.reset();
		SmpLinks.reset();
		SmpLive.reset();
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
					case 0 -> {
						features = in.readInt();
						SmpPictures.features();
						SmpReel.tellServer();
						SmpCards.features();
						SmpLinks.features();
					}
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
					case 3 -> {
						int kind = in.readByte(), id = in.readInt(), x = in.readInt(), y = in.readInt(), z = in.readInt();
						int n = Math.min(in.readByte() & 0xFF, 10);
						List<String> lines = new ArrayList<>();
						for (int i = 0; i < n; i++) {
							String l = in.readUTF();
							lines.add(l.length() > 64 ? l.substring(0, 64) : l);
						}
						gotKey = lookKey(kind, id, x, y, z);
						got = lines;
						lookVersion++;
					}
					case 4 -> SmpPings.received(in.readInt(), in.readInt(), in.readInt(), in.readUTF());
					case 5 -> SmpActivity.received(in.readInt(), in.readByte());
					case 6 -> SmpShopMarkers.received(in);                  // chest shops on the maps
					case 7 -> SmpTyping.received(in.readInt(), in.readUTF());
					case 8 -> SmpFriends.received(in);
					case 9 -> SmpPictures.received(in);
					case 16 -> SmpTvNet.receivedList(in);
					case 17 -> SmpTvNet.receivedState(in);
					case 18 -> SmpTvNet.receivedPage(in);
					case 19 -> SmpTvNet.receivedSay(in);
					case 11 -> SmpReel.received(in);
					case 12 -> SmpLive.received(in);
					case 20 -> SmpHud.driving = in.readByte() == 1;
					case 21 -> SmpDriftHud.received(in);
					case 22 -> SmpCards.received(in);
					case 23 -> SmpLinks.received(in);
					case 24 -> SmpDriftOthers.received(in);
					default -> {
					}
				}
			} catch (Exception e) {
				System.out.println("[smp] qol message: " + e);
			}
		}
	}

	/** A page served from this machine (the tests): SmpInvBar publishes more there. */
	public static boolean localPage() {
		return SmpCarDebug.HERE;
	}

	/** Test probe state (SmpLock's JS bridge): features, the sortable window, the trash slot. */
	public static String probe() {
		return "{\"features\":" + features + ",\"view\":" + viewWindow + ",\"viewFlags\":" + viewFlags
			+ ",\"trash\":" + (trashShown == null ? "null" : "\"" + trashShown.getItem() + " x" + trashShown.getCount() + "\"") + "}";
	}
}
