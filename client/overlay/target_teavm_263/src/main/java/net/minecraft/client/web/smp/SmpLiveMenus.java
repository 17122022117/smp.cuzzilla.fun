// SMP: the menus that can float in front of a player: vanilla's own texture and slot places. Smp overlay, not upstream.

package net.minecraft.client.web.smp;

import net.minecraft.resources.Identifier;

/** Numbers as in smp-polish core/LiveMenus; places as in the game's own menu classes. */
final class SmpLiveMenus {
	static final int INVENTORY = 1, CHEST = 2, SHULKER = 17, GENERIC = 22;

	/** x0 y0 x1 y1 on the panel, u v and the size of the texture piece (stretched when they differ). */
	record Piece(float x, float y, float w, float h, float u, float v, float uw, float vh) {
	}

	/** {@code slots}: x, y per slot as the server numbers them (container first, then the player's 27 + 9). */
	record Menu(int kind, int w, int h, Identifier texture, int texW, Piece[] pieces, int[] slots) {
	}

	private static final Menu[] CACHE = new Menu[(GENERIC + 1) * 8];

	private SmpLiveMenus() {
	}

	static Menu of(final int kind, final int rows) {
		if (kind <= 0 || kind > GENERIC) {
			return null;
		}
		int at = kind * 8 + Math.max(0, Math.min(6, rows));
		if (CACHE[at] == null) {
			CACHE[at] = make(kind, Math.max(0, Math.min(6, rows)));
		}
		return CACHE[at];
	}

	private static Menu make(final int kind, final int rows) {
		return switch (kind) {
			case INVENTORY -> {
				int[] s = new int[46 * 2];
				put(s, 0, 154, 28);
				grid(s, 1, 98, 18, 2, 2);
				grid(s, 5, 8, 8, 1, 4);
				own(s, 9, 8, 84);
				put(s, 45, 77, 62);
				yield whole(kind, "inventory", 176, 166, s);
			}
			case CHEST -> {
				int r = Math.max(1, rows), top = r * 18 + 17;
				int[] s = new int[(r * 9 + 36) * 2];
				grid(s, 0, 8, 18, 9, r);
				own(s, r * 9, 8, top + 14);
				yield new Menu(kind, 176, top + 97, id("generic_54"), 256, new Piece[] {
					new Piece(0, 0, 176, top, 0, 0, 176, top), new Piece(0, top, 176, 96, 0, 126, 176, 96)}, s);
			}
			case 3 -> grid(kind, "dispenser", 62, 17, 3, 3);
			case 4 -> {
				int[] s = new int[46 * 2];
				put(s, 0, 124, 35);
				grid(s, 1, 30, 17, 3, 3);
				own(s, 10, 8, 84);
				yield whole(kind, "crafting_table", 176, 166, s);
			}
			case 5 -> list(kind, "furnace", 56, 17, 56, 53, 116, 35);
			case 6 -> list(kind, "blast_furnace", 56, 17, 56, 53, 116, 35);
			case 7 -> list(kind, "smoker", 56, 17, 56, 53, 116, 35);
			case 8 -> list(kind, "brewing_stand", 56, 51, 79, 58, 102, 51, 79, 17, 17, 17);
			case 9 -> list(kind, "anvil", 27, 47, 76, 47, 134, 47);
			case 10 -> list(kind, "enchanting_table", 15, 47, 35, 47);
			case 11 -> list(kind, "grindstone", 49, 19, 49, 40, 129, 34);
			case 12 -> list(kind, "smithing", 8, 48, 26, 48, 44, 48, 98, 48);
			case 13 -> list(kind, "stonecutter", 20, 33, 143, 33);
			case 14 -> list(kind, "loom", 13, 26, 33, 26, 23, 45, 143, 57);
			case 15 -> list(kind, "cartography_table", 15, 15, 15, 52, 145, 39);
			case 16 -> {
				int[] s = new int[41 * 2];
				grid(s, 0, 44, 20, 5, 1);
				own(s, 5, 8, 51);
				yield whole(kind, "hopper", 176, 133, s);
			}
			case SHULKER -> grid(kind, "shulker_box", 8, 18, 9, 3);
			case 18 -> {
				int[] s = new int[39 * 2];
				put(s, 0, 136, 37);
				put(s, 1, 162, 37);
				put(s, 2, 220, 37);
				own(s, 3, 108, 84);
				yield new Menu(kind, 276, 166, id("villager"), 512, new Piece[] {new Piece(0, 0, 276, 166, 0, 0, 276, 166)}, s);
			}
			case 19 -> {
				int[] s = new int[37 * 2];
				put(s, 0, 136, 110);
				own(s, 1, 36, 137);
				yield whole(kind, "beacon", 230, 219, s);
			}
			case 20 -> grid(kind, "crafter", 26, 17, 3, 3);
			case 21 -> {
				int[] s = new int[(2 + rows * 3 + 36) * 2];
				put(s, 0, 8, 18);
				put(s, 1, 8, 36);
				for (int i = 0; i < rows * 3; i++) {
					put(s, 2 + i, 80 + i % rows * 18, 18 + i / rows * 18);
				}
				own(s, 2 + rows * 3, 8, 84);
				yield whole(kind, "horse", 176, 166, s);
			}
			// no look of its own: an empty panel out of the chest's frame (top edge, plain grey stretched, bottom edge)
			default -> new Menu(GENERIC, 176, 120, id("generic_54"), 256, new Piece[] {
				new Piece(0, 0, 176, 8, 0, 0, 176, 8), new Piece(0, 8, 176, 105, 0, 8, 176, 4), new Piece(0, 113, 176, 7, 0, 215, 176, 7)}, new int[0]);
		};
	}

	private static Identifier id(final String name) {
		return Identifier.withDefaultNamespace("textures/gui/container/" + name + ".png");
	}

	private static Menu whole(final int kind, final String texture, final int w, final int h, final int[] slots) {
		return new Menu(kind, w, h, id(texture), 256, new Piece[] {new Piece(0, 0, w, h, 0, 0, w, h)}, slots);
	}

	private static Menu grid(final int kind, final String texture, final int x, final int y, final int cols, final int rows) {
		int[] s = new int[(cols * rows + 36) * 2];
		grid(s, 0, x, y, cols, rows);
		own(s, cols * rows, 8, 84);
		return whole(kind, texture, 176, 166, s);
	}

	private static Menu list(final int kind, final String texture, final int... at) {
		int[] s = java.util.Arrays.copyOf(at, at.length + 72);
		own(s, at.length / 2, 8, 84);
		return whole(kind, texture, 176, 166, s);
	}

	private static void put(final int[] s, final int i, final int x, final int y) {
		s[i * 2] = x;
		s[i * 2 + 1] = y;
	}

	private static void grid(final int[] s, final int from, final int x, final int y, final int cols, final int rows) {
		for (int i = 0; i < cols * rows; i++) {
			put(s, from + i, x + i % cols * 18, y + i / cols * 18);
		}
	}

	private static void own(final int[] s, final int from, final int x, final int y) {
		grid(s, from, x, y, 9, 3);
		grid(s, from + 27, x, y + 58, 9, 1);
	}
}
