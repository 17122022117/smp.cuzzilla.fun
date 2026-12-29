package net.minecraft.client.web.smp;

import java.util.HashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.ChatScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.inventory.AbstractContainerScreen;
import net.minecraft.client.gui.screens.inventory.BookEditScreen;
import net.minecraft.client.gui.screens.inventory.BookViewScreen;
import net.minecraft.client.gui.screens.inventory.CraftingScreen;
import net.minecraft.client.gui.screens.inventory.CreativeModeInventoryScreen;
import net.minecraft.client.gui.screens.inventory.InventoryScreen;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.network.chat.FontDescription;
import net.minecraft.network.chat.Style;
import net.minecraft.resources.Identifier;
import net.minecraft.world.entity.player.Player;

/**
 * QoL batch 4 #1 (docs/QOL4-PLAN.md): what a player is busy with, as an icon beside their name tag.
 * <p>
 * Out: every frame, what our own screen means (typing, a container, crafting, a book, the map, the inventory) goes to
 * the server as one byte on a change (smp:qol ACTIVITY, at most 4/s; never what's in the chat or the chest). In: the
 * server relays the ids of players within 32 blocks (ACTS, entity id + id; away comes from the server's own AFK
 * tracking) and repeats the non-zero ones every second; an id that stops coming is forgotten after 3 s.
 * <p>
 * Drawn through {@link #mark}, an SmpNameMarks provider (the first, then the voice mic): right of the name tag, hidden
 * whenever the tag is (sneaking, F1, invisibility, distance). Font smp:activity.
 */
public final class SmpActivity {
	private SmpActivity() {}

	static final int NONE = 0, TYPING = 1, CONTAINER = 2, CRAFTING = 3, BOOK = 4, MAP = 5, INVENTORY = 6, AWAY = 7, SCREEN = 8, WRITING = 9;
	static final long SEND_GAP_MS = 250, FORGET_MS = 3000;
	private static final Style ICONS = Style.EMPTY.withFont(new FontDescription.Resource(Identifier.fromNamespaceAndPath("smp", "activity")));
	private static final Component[] MARKS = new Component[10];

	static {
		for (int i = 1; i <= AWAY; i++) {
			MARKS[i] = Component.literal(String.valueOf((char) (0xE130 + i - 1))).withStyle(ICONS);
		}
		MARKS[SCREEN] = MARKS[CONTAINER];
		MARKS[WRITING] = MARKS[BOOK];
	}

	private static int mine = NONE, sent = NONE;
	private static long sentAt;
	private static final Map<Integer, long[]> others = new HashMap<>();   // entity id → {id, last heard, since}
	static long version;

	/** Our own activity from the open screen. */
	static int of(final Screen s) {
		if (s instanceof ChatScreen) {
			return SmpTyping.commandLine() ? NONE : TYPING;                  // a command is nobody's business, not even that it is one
		}
		if (net.minecraft.client.gui.screens.inventory.SmpEditAccess.writing(s)) {
			return WRITING;
		}
		if (s instanceof net.minecraft.client.gui.screens.dialog.DialogScreen<?> || s instanceof net.minecraft.client.gui.screens.PauseScreen
			|| s instanceof SmpCardScreen) {
			return SCREEN;
		}
		if (s instanceof BookEditScreen || s instanceof BookViewScreen) {    // the lectern's screen is a BookViewScreen
			return BOOK;
		}
		if (s instanceof SmpMapScreen) {
			return MAP;
		}
		if (s instanceof InventoryScreen || s instanceof CreativeModeInventoryScreen) {
			return INVENTORY;
		}
		if (s instanceof CraftingScreen) {
			return CRAFTING;
		}
		if (s instanceof AbstractContainerScreen) {
			return CONTAINER;
		}
		return NONE;
	}

	/** Every frame (SmpLock.frame). */
	static void frame(final Minecraft mc) {
		if (mc.player == null || !SmpQolNet.has(SmpQolNet.F_ACT)) {
			sent = mine = NONE;
			return;
		}
		mine = of(mc.gui.screen());
		long now = System.currentTimeMillis();
		if (mine != sent && now - sentAt >= SEND_GAP_MS) {   // a burst of changes ends with the last one, ≤ 4/s
			sent = mine;
			sentAt = now;
			final int id = mine;
			SmpQolNet.send(7, o -> o.writeByte(id));
		}
	}

	/** ACTS from the server (SmpQolNet.drain). */
	static void received(final int entityId, final int id) {
		SmpLive.activity(entityId, id);
		if (id <= NONE || id > WRITING) {
			if (others.remove(entityId) != null) {
				version++;
			}
			return;
		}
		long now = System.currentTimeMillis();
		long[] old = others.get(entityId);
		others.put(entityId, new long[] {id, now, old != null && old[0] == id ? old[2] : now});
		if (old == null || old[0] != id) {
			version++;
		}
	}

	/** What this player is busy with now (0 = nothing we know of). */
	static int idOf(final int entityId) {
		long[] a = others.get(entityId);
		return a == null || System.currentTimeMillis() - a[1] > FORGET_MS ? NONE : (int) a[0];
	}

	/** Our own id is still on its way to the server (keystrokes before it would be refused). */
	static boolean waiting() {
		return mine != sent;
	}

	/** Per connection (SmpQolNet's reset): ids belong to one world's entity numbers. */
	static void reset() {
		others.clear();
		sent = mine = NONE;
		sentAt = 0;
	}

	/** The provider (SmpNameMarks.Provider's shape): the icon for this player now, or null. A map lookup. */
	public static Component mark(final Player player, final EntityRenderState state) {
		long[] a = others.get(player.getId());
		if (a == null) {
			return null;
		}
		if (System.currentTimeMillis() - a[1] > FORGET_MS) {
			others.remove(player.getId());
			return null;
		}
		// the line itself is up there, or the body shows it (or is about to): never the same thing twice
		return SmpLive.on() && System.currentTimeMillis() - a[2] < 400 || a[0] == TYPING && SmpTyping.shows(player) || SmpLive.says(player, (int) a[0]) ? null : MARKS[(int) a[0]];
	}

	/** Test probe: what we send, and the players we'd mark (by name). */
	static String state() {
		Minecraft mc = Minecraft.getInstance();
		StringBuilder b = new StringBuilder("{\"mine\":").append(sent).append(",\"marks\":{");
		boolean first = true;
		if (mc.level != null) {
			for (Player p : mc.level.players()) {
				Component m = p == mc.player ? null : mark(p, null);
				if (m != null) {
					b.append(first ? "" : ",").append(SmpHud.json(p.getName().getString())).append(":")
						.append((int) m.getString().charAt(0) - 0xE130 + 1);
					first = false;
				}
			}
		}
		return b.append("}}").toString();
	}
}
