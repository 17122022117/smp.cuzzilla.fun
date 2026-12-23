// SMP: the inventory button bar (QoL batch 4: sort, quick-stack, crafting grid, trash). Part of the smp overlay, not
// upstream. In this package because leftPos/topPos/imageWidth/inventoryLabelY are protected.

package net.minecraft.client.gui.screens.inventory;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.renderer.RenderPipelines;
import net.minecraft.client.web.smp.SmpQolNet;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.world.inventory.AbstractContainerMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;
import org.teavm.jso.JSBody;

/**
 * Small buttons drawn on container screens (docs/QOL4-PLAN.md § 6, 7, 3, 4). Hooked into AbstractContainerScreen
 * (client/apply_smp.py): drawn after the slots, and a click on one is taken before the slot logic (its release too, so
 * an item on the cursor is never thrown by a press beside the panel). They show only where the server said the feature
 * is on (smp:qol FEATURES) and only act through a server request: the server moves every item.
 * <ul>
 *   <li>inventory (survival): crafting row (rotate, spread, clear) and inventory row (quick-stack, sort) in the free corner
 *       right of the recipe book button; the trash slot hangs under the panel (status effects take the right side)</li>
 *   <li>creative inventory tab: quick-stack + sort in the free space right of the armour</li>
 *   <li>chests, barrels, shulker boxes, ender chests: sort the container (title row, when the server says it is a real
 *       container) and sort your inventory (the "Inventory" label row)</li>
 *   <li>crafting table: rotate, spread, clear in a column right of the result</li>
 * </ul>
 * Mouse, touch (SmpTouch sends real mouse events) and the controller cursor (SmpGamepad snaps to {@link #centers}) all
 * click them the same way.
 */
public final class SmpInvBar implements AbstractContainerScreen.WebBar {
	static final int SIZE = 11;
	/** Extra hit margin around a button where no slot is (fingers on phones). */
	static final int MARGIN = 3;
	private static final Identifier BUTTON = Identifier.withDefaultNamespace("widget/button");
	private static final Identifier BUTTON_HOVER = Identifier.withDefaultNamespace("widget/button_highlighted");
	private static final Identifier BUTTON_OFF = Identifier.withDefaultNamespace("widget/button_disabled");
	// own font (never minecraft:default: other features own that file)
	static final net.minecraft.network.chat.Style ICONS = net.minecraft.network.chat.Style.EMPTY.withFont(
		new net.minecraft.network.chat.FontDescription.Resource(net.minecraft.resources.Identifier.fromNamespaceAndPath("smp", "qol")));
	// glyphs of the icon pack (client/icons/make_qol_icons.py), U+E110.. in this order
	static final String SORT = "\ue110", QUICK = "\ue111", ROTATE = "\ue112", SPREAD = "\ue113", CLEAR = "\ue114", TRASH = "\ue115";

	/** One button: position relative to the panel (leftPos, topPos), what it does. */
	record Btn(String id, int x, int y, int w, int h, String glyph, Component tip, boolean active, Runnable press) {
	}

	private static List<Btn> drawn = List.of();
	private static AbstractContainerScreen<?> drawnOn;
	private static long drawnAt;
	private static String published = "";

	public static void install() {
		AbstractContainerScreen.webBar = new SmpInvBar();
	}

	// ------------------------------------------------------------------ layout

	static List<Btn> layout(final AbstractContainerScreen<?> s) {
		List<Btn> out = new ArrayList<>();
		Minecraft mc = Minecraft.getInstance();
		if (mc.player == null) {
			return out;
		}
		AbstractContainerMenu menu = s.menu;
		int window = menu.containerId;
		boolean carrying = !menu.getCarried().isEmpty();
		if (s instanceof InventoryScreen) {
			if (SmpQolNet.has(SmpQolNet.F_CRAFT)) {
				craftButtons(out, menu, window, carrying, 1, 4, 131, 50, true);
			}
			if (SmpQolNet.has(SmpQolNet.F_QUICK)) {
				out.add(new Btn("quick", 144, 66, SIZE, SIZE, QUICK, Component.literal("Stack into nearby chests"), true,
					() -> SmpQolNet.quickStack(0)));
			}
			if (SmpQolNet.has(SmpQolNet.F_SORT)) {
				out.add(sortMain(157, 66, window));
			}
			if (SmpQolNet.has(SmpQolNet.F_TRASH) && !mc.player.hasInfiniteMaterials() && !mc.player.isSpectator()) {
				out.add(trash(s, menu));
			}
		} else if (s instanceof CreativeModeInventoryScreen c) {
			if (c.isInventoryOpen()) {
				if (SmpQolNet.has(SmpQolNet.F_QUICK)) {
					out.add(new Btn("quick", 165, 37, SIZE, SIZE, QUICK, Component.literal("Stack into nearby chests"), true,
						() -> SmpQolNet.quickStack(0)));
				}
				if (SmpQolNet.has(SmpQolNet.F_SORT)) {
					out.add(sortMain(178, 37, 0));
				}
			}
		} else if (s instanceof ContainerScreen || s instanceof ShulkerBoxScreen) {
			if (SmpQolNet.has(SmpQolNet.F_SORT)) {
				int x = s.imageWidth - 8 - SIZE;
				if (SmpQolNet.sortable(window)) {
					out.add(new Btn("sort-top", x, 4, SIZE, SIZE, SORT, Component.literal("Sort"), true,
						() -> SmpQolNet.sort(window, SmpQolNet.AREA_TOP)));
				}
				out.add(sortMain(x, s.inventoryLabelY - 1, window));
			}
		} else if (s instanceof CraftingScreen) {
			if (SmpQolNet.has(SmpQolNet.F_CRAFT)) {
				craftButtons(out, menu, window, carrying, 1, 9, 157, 17, false);
			}
		}
		return out;
	}

	private static Btn sortMain(final int x, final int y, final int window) {
		return new Btn("sort-main", x, y, SIZE, SIZE, SORT, Component.literal("Sort your inventory"), true,
			() -> SmpQolNet.sort(window, SmpQolNet.AREA_MAIN));
	}

	/** Rotate, spread, clear for the grid in menu slots [from, from + n): a row (inventory) or a column (table). */
	private static void craftButtons(final List<Btn> out, final AbstractContainerMenu menu, final int window,
		final boolean carrying, final int from, final int n, final int x, final int y, final boolean row) {
		boolean any = false;
		for (int i = from; i < from + n && i < menu.slots.size(); i++) {
			any |= menu.getSlot(i).hasItem();
		}
		boolean on = any && !carrying;
		String[] ids = {"rotate", "spread", "clear"};
		String[] glyphs = {ROTATE, SPREAD, CLEAR};
		String[] tips = {"Turn the recipe", "Spread items evenly", "Clear the grid"};
		int[] ops = {SmpQolNet.ROTATE, SmpQolNet.SPREAD, SmpQolNet.CLEAR};
		for (int i = 0; i < 3; i++) {
			int op = ops[i];
			int bx = row ? x + i * (SIZE + 2) : x, by = row ? y : y + i * (SIZE + 2);
			Component tip = carrying ? Component.literal(tips[i] + " (put the held item down first)") : Component.literal(tips[i]);
			out.add(new Btn(ids[i], bx, by, SIZE, SIZE, glyphs[i], tip, on,
				() -> SmpQolNet.craft(op, window, menu.getStateId())));
		}
	}

	/** The trash slot: a small tab under the panel's right end (18 px slot), or left of the hotbar when that won't fit. */
	private static Btn trash(final AbstractContainerScreen<?> s, final AbstractContainerMenu menu) {
		int w = 24, h = 24;
		int x = s.imageWidth - w - 6, y = s.imageHeight - 2;
		if (s.topPos + y + h > s.height) {
			x = -w + 2;
			y = s.imageHeight - h - 4;
		}
		ItemStack shown = SmpQolNet.trashShown();
		ItemStack carried = menu.getCarried();
		Component tip = !carried.isEmpty() ? Component.literal("Trash: click to delete the held item")
			: shown != null ? Component.literal("Trash: click to get ").append(shown.getHoverName()).append(Component.literal(" back"))
			: Component.literal("Trash: click here with an item to delete it");
		boolean active = !carried.isEmpty() || shown != null;
		return new Btn("trash", x, y, w, h, TRASH, tip, active, () -> {
			ItemStack c = menu.getCarried();
			if (!c.isEmpty()) {
				if (SmpQolNet.trash(menu.containerId, menu.getStateId(), c)) {
					menu.setCarried(ItemStack.EMPTY);                   // the server deletes it; a refusal resyncs it back
				}
			} else if (SmpQolNet.trashShown() != null) {
				SmpQolNet.trash(menu.containerId, menu.getStateId(), null);
			}
		});
	}

	// ------------------------------------------------------------------ hooks

	@Override
	public void render(final AbstractContainerScreen<?> s, final GuiGraphicsExtractor g, final int mouseX, final int mouseY) {
		List<Btn> bs;
		try {
			bs = layout(s);
		} catch (Throwable t) {
			System.out.println("[smp] inventory bar: " + t);
			bs = List.of();
		}
		drawn = bs;
		drawnOn = s;
		drawnAt = System.currentTimeMillis();
		if (bs.isEmpty()) {
			publish(s, bs);
			return;
		}
		Btn hover = hit(s, bs, mouseX, mouseY, false);
		for (Btn b : bs) {
			int x = s.leftPos + b.x(), y = s.topPos + b.y();
			if (b.id().equals("trash")) {
				drawTrash(s, g, b, x, y, b == hover);
				continue;
			}
			Identifier sprite = !b.active() ? BUTTON_OFF : b == hover ? BUTTON_HOVER : BUTTON;
			g.blitSprite(RenderPipelines.GUI_TEXTURED, sprite, x, y, b.w(), b.h());
			g.text(s.getFont(), Component.literal(b.glyph()).withStyle(ICONS), x + (b.w() - 8) / 2 + 1, y + (b.h() - 8) / 2 + 1, b.active() ? 0xFFFFFFFF : 0xFFA0A0A0, true);
		}
		if (hover != null && s.menu.getCarried().isEmpty() || hover != null && hover.id().equals("trash")) {
			g.setTooltipForNextFrame(hover.tip(), mouseX, mouseY);
		}
		publish(s, bs);
	}

	private static void drawTrash(final AbstractContainerScreen<?> s, final GuiGraphicsExtractor g, final Btn b, final int x,
		final int y, final boolean hover) {
		int w = b.w(), h = b.h();
		g.fill(x, y, x + w, y + h, 0xFF000000);                      // vanilla panel: dark rim, light top-left, grey body
		g.fill(x + 1, y + 1, x + w - 1, y + h - 1, 0xFFC6C6C6);
		g.fill(x + 1, y + 1, x + w - 2, y + 2, 0xFFFFFFFF);
		g.fill(x + 1, y + 1, x + 2, y + h - 2, 0xFFFFFFFF);
		g.fill(x + 2, y + h - 2, x + w - 1, y + h - 1, 0xFF555555);
		g.fill(x + w - 2, y + 2, x + w - 1, y + h - 1, 0xFF555555);
		int sx = x + 3, sy = y + 3;                                  // the 18 px slot
		g.fill(sx, sy, sx + 18, sy + 18, 0xFF8B8B8B);
		g.fill(sx, sy, sx + 17, sy + 1, 0xFF373737);
		g.fill(sx, sy, sx + 1, sy + 17, 0xFF373737);
		g.fill(sx + 1, sy + 17, sx + 18, sy + 18, 0xFFFFFFFF);
		g.fill(sx + 17, sy + 1, sx + 18, sy + 18, 0xFFFFFFFF);
		ItemStack shown = SmpQolNet.trashShown();
		if (shown != null) {
			g.item(shown, sx + 1, sy + 1);
			g.itemDecorations(s.getFont(), shown, sx + 1, sy + 1);
		} else {
			g.text(s.getFont(), Component.literal(TRASH).withStyle(ICONS), sx + 5, sy + 5, 0xFF555555, false);
		}
		if (hover) {
			g.fill(sx + 1, sy + 1, sx + 17, sy + 17, 0x80FFFFFF);
		}
	}

	@Override
	public boolean click(final AbstractContainerScreen<?> s, final MouseButtonEvent e) {
		Btn b = hit(s, live(s), e.x(), e.y(), true);
		if (b == null) {
			return false;
		}
		if (e.button() == 1 && b.active()) {                         // left (SDL numbering); other buttons do nothing here
			b.press().run();
		}
		return true;
	}

	@Override
	public boolean over(final AbstractContainerScreen<?> s, final double x, final double y) {
		return hit(s, live(s), x, y, true) != null;
	}

	/** What was drawn on this screen in its last frame (nothing if it wasn't drawn, e.g. hidden by the recipe book). */
	private static List<Btn> live(final AbstractContainerScreen<?> s) {
		return s == drawnOn && System.currentTimeMillis() - drawnAt < 500 ? drawn : List.of();
	}

	private static Btn hit(final AbstractContainerScreen<?> s, final List<Btn> bs, final double mx, final double my, final boolean margin) {
		for (Btn b : bs) {
			if (inside(s, b, mx, my, 0)) {
				return b;
			}
		}
		if (!margin || slotAt(s, mx, my)) {
			return null;
		}
		for (Btn b : bs) {
			if (inside(s, b, mx, my, MARGIN)) {
				return b;
			}
		}
		return null;
	}

	private static boolean inside(final AbstractContainerScreen<?> s, final Btn b, final double mx, final double my, final int m) {
		double x = mx - s.leftPos - b.x(), y = my - s.topPos - b.y();
		return x >= -m && y >= -m && x < b.w() + m && y < b.h() + m;
	}

	private static boolean slotAt(final AbstractContainerScreen<?> s, final double mx, final double my) {
		for (Slot sl : s.menu.slots) {
			if (sl.isActive() && mx - s.leftPos >= sl.x - 1 && mx - s.leftPos < sl.x + 17 && my - s.topPos >= sl.y - 1
				&& my - s.topPos < sl.y + 17) {
				return true;
			}
		}
		return false;
	}

	/** {x0, y0, ...} centres (GUI px) of the buttons drawn on this screen, for the controller cursor. */
	public static int[] centers(final AbstractContainerScreen<?> s) {
		List<Btn> bs = live(s);
		int[] out = new int[bs.size() * 2];
		for (int i = 0; i < bs.size(); i++) {
			Btn b = bs.get(i);
			out[i * 2] = s.leftPos + b.x() + b.w() / 2;
			out[i * 2 + 1] = s.topPos + b.y() + b.h() / 2;
		}
		return out;
	}

	// ------------------------------------------------------------------ test/debug state

	private static void publish(final AbstractContainerScreen<?> s, final List<Btn> bs) {
		StringBuilder j = new StringBuilder("{\"screen\":\"").append(kind(s)).append("\",\"window\":").append(s.menu.containerId)
			.append(",\"state\":").append(s.menu.getStateId()).append(",\"net\":").append(SmpQolNet.probe()).append(",\"buttons\":[");
		for (int i = 0; i < bs.size(); i++) {
			Btn b = bs.get(i);
			if (i > 0) {
				j.append(',');
			}
			j.append("{\"id\":\"").append(b.id()).append("\",\"x\":").append(s.leftPos + b.x()).append(",\"y\":").append(s.topPos + b.y())
				.append(",\"w\":").append(b.w()).append(",\"h\":").append(b.h()).append(",\"active\":").append(b.active()).append('}');
		}
		String now = j.append("]}").toString();
		if (!now.equals(published)) {
			published = now;
			setState(now);
		}
	}

	private static String kind(final AbstractContainerScreen<?> s) {
		return s instanceof InventoryScreen ? "inventory" : s instanceof CreativeModeInventoryScreen ? "creative"
			: s instanceof ContainerScreen ? "container" : s instanceof ShulkerBoxScreen ? "shulker"
			: s instanceof CraftingScreen ? "crafting" : "other";
	}

	@JSBody(params = "s", script = "window.__smpQol = s;")
	private static native void setState(String s);
}
