// SMP: moving pictures (/image GIFs) played by the client on its own clock (owner 2026-12-26). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import java.io.DataInputStream;
import java.io.IOException;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.zip.DataFormatException;
import java.util.zip.Inflater;
import net.minecraft.client.Minecraft;
import net.minecraft.client.multiplayer.ClientPacketListener;
import net.minecraft.world.level.saveddata.maps.MapId;
import net.minecraft.world.level.saveddata.maps.MapItemSavedData;

/**
 * The client half of smp-polish PictureNet: all frames of a picture arrive once, compressed, in small parts; each part is
 * unpacked as it comes (no pause at the end, no compressed copy kept). Then every frame of the game asks one clock which
 * frame each picture shows and, when that changed, writes it into the vanilla map data of all its tiles: they change
 * together, and vanilla uploads only those that are on screen into the map textures it has anyway (no GPU memory more).
 * <p>
 * The clock is the server's, taken from the first BEGIN of the connection and then run on by the page's monotonic timer:
 * all pictures share it, so copies of one GIF run in step, and players see about the same frame.
 * <p>
 * Memory: palette bytes, 16 KB a tile and frame, unchanged tiles shared. We tell the server how much we have room for
 * ({@link #room}); it decides what we hold. Map packets for a picture we play are ignored (they'd show another frame).
 */
final class SmpPictures {
	private SmpPictures() {}

	private static final int TILE = 128 * 128, MB = 1 << 20;
	private static final int ACK_EVERY = 48 * 1024;

	private static final class Picture {
		int key;
		MapId[] ids;
		MapItemSavedData[] on;                    // the map data each tile was last written to
		int[] delays;
		long loop;
		byte[][][] frames;                        // [frame][tile]
		int memory, unpacked, bytes, got, acked;
		long heard;
		Inflater inflater;
		int f, t, at = -1, mode;                  // unpacking: frame, tile, bytes of it so far (-1 = its mode byte is next)
		int shown = -1;
		boolean ready, sure;
	}

	private static final Map<Integer, Picture> pictures = new LinkedHashMap<>();
	private static final Map<Integer, Picture> byMap = new HashMap<>();
	private static boolean said, clocked;
	private static double offset;                 // server ms - our timer
	private static long shows;                    // tests: frames shown

	static void install() {
		ClientPacketListener.webMapSkip = id -> {
			Picture p = byMap.get(id);
			return p != null && p.ready;
		};
	}

	/** Bytes of frames this device has room for: 2 full 2x2 GIFs on a phone, 6 on a PC. */
	static int room() {
		return (SmpHeavy.lowMemory() ? 8 : 24) * MB;
	}

	private static double timer() {
		return System.nanoTime() / 1e6;
	}

	static void reset() {
		for (Picture p : pictures.values()) {
			end(p);
		}
		pictures.clear();
		byMap.clear();
		said = clocked = false;
	}

	/** FEATURES arrived: say what we can hold, or let go of everything when the server switched it off. */
	static void features() {
		if (!SmpQolNet.has(SmpQolNet.F_PICTURES)) {
			reset();
		} else if (!said) {
			said = SmpQolNet.send(10, o -> {
				o.writeByte(0);
				o.writeInt(room());
			});
		}
	}

	private static void end(final Picture p) {
		if (p.inflater != null) {
			p.inflater.end();
			p.inflater = null;
		}
	}

	private static void drop(final int key) {
		Picture p = pictures.remove(key);
		if (p != null) {
			end(p);
			for (MapId id : p.ids) {
				byMap.remove(id.id(), p);
			}
		}
	}

	private static void cant(final int key) {
		drop(key);
		SmpQolNet.send(10, o -> {
			o.writeByte(2);
			o.writeInt(key);
		});
	}

	private static int used() {
		int n = 0;
		for (Picture p : pictures.values()) {
			n += p.memory;
		}
		return n;
	}

	/** PICTURE from the server (SmpQolNet.drain). */
	static void received(final DataInputStream in) throws IOException {
		int op = in.readByte(), key = in.readInt();
		switch (op) {
			case 0 -> begin(key, in);
			case 1 -> {
				Picture p = pictures.get(key);
				if (p == null || in.readInt() != p.got) {
					return;
				}
				byte[] part = in.readAllBytes();
				p.got += part.length;
				p.heard = System.currentTimeMillis();
				try {
					if (!p.ready) {                                  // (the stream's checksum may come in a part of its own)
						unpack(p, part);
					}
				} catch (DataFormatException | RuntimeException e) {
					System.out.println("[smp] picture " + key + ": " + e);
					cant(key);
					return;
				}
				if (p.got >= p.bytes || p.got - p.acked >= ACK_EVERY) {
					ack(p);
				}
			}
			case 2 -> drop(key);
			default -> {
			}
		}
	}

	private static void begin(final int key, final DataInputStream in) throws IOException {
		drop(key);
		long server = in.readLong();
		if (!clocked) {
			clocked = true;
			offset = server - timer();
		}
		Picture p = new Picture();
		p.key = key;
		int tiles = in.readByte();
		if (tiles < 1) {
			cant(key);
			return;
		}
		p.ids = new MapId[tiles];
		p.on = new MapItemSavedData[tiles];
		for (int i = 0; i < tiles; i++) {
			p.ids[i] = new MapId(in.readInt());
		}
		int n = in.readShort();
		if (n < 1 || n > 1024) {
			cant(key);
			return;
		}
		p.delays = new int[n];
		for (int i = 0; i < n; i++) {
			p.delays[i] = Math.max(1, in.readInt());
			p.loop += p.delays[i];
		}
		p.memory = in.readInt();
		p.bytes = in.readInt();
		if (p.memory < 0 || used() + (long) p.memory > room()) {        // the server counts too; this is the seat belt
			cant(key);
			return;
		}
		p.frames = new byte[n][tiles][];
		p.inflater = new Inflater();
		p.heard = System.currentTimeMillis();
		pictures.put(key, p);
		for (MapId id : p.ids) {
			byMap.put(id.id(), p);
		}
	}

	private static final byte[] ONE = new byte[1];

	private static void unpack(final Picture p, final byte[] part) throws DataFormatException {
		p.inflater.setInput(part, 0, part.length);
		while (p.f < p.frames.length) {
			if (p.at < 0) {
				if (p.inflater.inflate(ONE, 0, 1) == 0) {
					return;                                              // the next part goes on here
				}
				p.mode = ONE[0];
				if (p.mode == 0) {
					p.frames[p.f][p.t] = p.frames[p.f - 1][p.t];
					next(p);
					continue;
				}
				p.unpacked += TILE;
				if (p.unpacked > p.memory) {
					throw new DataFormatException("more than announced");
				}
				p.frames[p.f][p.t] = new byte[TILE];
				p.at = 0;
			}
			byte[] px = p.frames[p.f][p.t];
			int k = p.inflater.inflate(px, p.at, TILE - p.at);
			if (k == 0) {
				return;
			}
			p.at += k;
			if (p.at == TILE) {
				if (p.mode == 2) {
					byte[] before = p.frames[p.f - 1][p.t];
					for (int i = 0; i < TILE; i++) {
						px[i] ^= before[i];
					}
				}
				next(p);
			}
		}
		end(p);
		p.ready = true;
	}

	private static void next(final Picture p) {
		p.at = -1;
		if (++p.t == p.ids.length) {
			p.t = 0;
			p.f++;
		}
	}

	private static void ack(final Picture p) {
		final int key = p.key, got = p.got;
		if (SmpQolNet.send(10, o -> {
			o.writeByte(1);
			o.writeInt(key);
			o.writeInt(got);
		})) {
			p.acked = got;
		}
		p.heard = System.currentTimeMillis();
	}

	private static int frameAt(final Picture p, final double ms) {
		long t = Math.floorMod((long) ms, p.loop);
		for (int i = 0; i < p.delays.length; i++) {
			if (t < p.delays[i]) {
				return i;
			}
			t -= p.delays[i];
		}
		return p.delays.length - 1;
	}

	/** Every frame (SmpHud.frame), before the world is drawn. */
	static void frame(final Minecraft mc) {
		if (pictures.isEmpty()) {
			return;
		}
		double now = timer() + offset;
		for (Picture p : pictures.values()) {
			// nothing new for a while: our last word may have been lost (the server drops messages over the budget)
			if (p.got > 0 && p.got < p.bytes + (p.sure ? 0 : 1) && System.currentTimeMillis() - p.heard > 2000) {
				p.sure = p.got >= p.bytes;                                 // the last one is said twice, then it's done
				ack(p);
			}
			if (!p.ready) {
				continue;
			}
			int f = frameAt(p, now);
			boolean turn = f != p.shown;
			for (int t = 0; t < p.ids.length; t++) {
				MapItemSavedData data = mc.level.getMapData(p.ids[t]);
				if (data == null || !turn && data == p.on[t]) {
					continue;                                            // not hung in this world, or up to date
				}
				System.arraycopy(p.frames[f][t], 0, data.colors, 0, TILE);
				mc.getMapTextureManager().update(p.ids[t], data);
				p.on[t] = data;
			}
			if (turn) {
				p.shown = f;
				shows++;
			}
		}
	}

	/** Test probe. */
	static String state() {
		StringBuilder b = new StringBuilder("{\"room\":").append(room()).append(",\"shows\":").append(shows).append(",\"held\":[");
		boolean first = true;
		for (Picture p : pictures.values()) {
			b.append(first ? "" : ",").append("{\"key\":").append(p.key).append(",\"tiles\":").append(p.ids.length).append(",\"frames\":")
				.append(p.frames.length).append(",\"ready\":").append(p.ready).append(",\"shown\":").append(p.shown).append(",\"got\":")
				.append(p.got).append(",\"bytes\":").append(p.unpacked).append('}');
			first = false;
		}
		return b.append("]}").toString();
	}
}
