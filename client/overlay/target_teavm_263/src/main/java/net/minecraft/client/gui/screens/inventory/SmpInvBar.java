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
import net.minecraft.world.entity.player.Inventory;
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
 *   <li>inventory (survival): crafting row (rotate, spread, clear) under the result slot; the trash slot beside the recipe
 *       book button, then quick-stack and sort</li>
 *   <li>creative inventory tab: quick-stack + sort in the free space right of the armour</li>
 *   <li>chests, barrels, shulker boxes, ender chests: sort the container (title row, when the server says it is a real
 *       container) and sort your inventory (the "Inventory" label row)</li>
 *   <li>crafting table: rotate, spread, clear in a column right of the result, centred on it</li>
 * </ul>
 * One look and one grid for all of them (owner 2026-12-26: they were ugly, misaligned and touched each other): every button is
 * {@link #SIZE} wide, {@link #GAP} apart, and every group ends at the right edge of the inventory's slot frames
 * ({@link #layout}); the sprites are ours (client/icons/make_inv_buttons.py). test_inv_buttons.py checks on every screen
 * that nothing touches a slot, the recipe book button or another button.
 * <p>
 * Mouse, touch (SmpTouch sends real mouse events) and the controller cursor (SmpGamepad snaps to {@link #centers}) all
 * click them the same way.
 */
public final class SmpInvBar implements AbstractContainerScreen.WebBar {
	static final int SIZE = 10, GAP = 2, PITCH = SIZE + GAP;
	/** Extra hit margin around a button where no slot is (fingers on phones). */
	static final int MARGIN = 3;

	/** One button: position relative to the panel (leftPos, topPos), what it does. */
	record Btn(String id, int x, int y, int w, int h, Component tip, boolean active, Runnable press) {
	}

	private static List<Btn> drawn = List.of();
	private static AbstractContainerScreen<?> drawnOn;
	private static long drawnAt;
	private static String published = "";

	public static void install() {
		AbstractContainerScreen.webBar = new SmpInvBar();
	}

	// ------------------------------------------------------------------ layout

	/** The frames (18x18, one pixel around the item) of the player's 27 main slots on this screen: top and right. */
	private record Grid(int top, int right) {
		static Grid of(final AbstractContainerMenu menu) {
			int top = Integer.MAX_VALUE, right = 0;
			for (Slot sl : menu.slots) {
				if (sl.container instanceof Inventory && sl.getContainerSlot() >= 9 && sl.getContainerSlot() < 36) {
					top = Math.min(top, sl.y - 1);
					right = Math.max(right, sl.x + 17);
				}
			}
			return right == 0 ? null : new Grid(top, right);
		}

		/** Left edge of the button that is the {@code n}th from the right (0 = flush with the slots). */
		int x(final int n) {
			return this.right - SIZE - n * PITCH;
		}
	}

	static List<Btn> layout(final AbstractContainerScreen<?> s) {
		List<Btn> out = new ArrayList<>();
		Minecraft mc = Minecraft.getInstance();
		AbstractContainerMenu menu = s.menu;
		Grid grid = mc.player == null ? null : Grid.of(menu);
		if (grid == null) {
			return out;
		}
		int window = menu.containerId;
		boolean carrying = !menu.getCarried().isEmpty();
		if (s instanceof InventoryScreen) {
			if (SmpQolNet.has(SmpQolNet.F_CRAFT)) {
				craftButtons(out, menu, window, carrying, 1, 4, grid.x(2), 48, true);   // result slot ends at 45, book button starts at 61
			}
			if (SmpQolNet.has(SmpQolNet.F_TRASH) && !mc.player.hasInfiniteMaterials() && !mc.player.isSpectator()) {
				out.add(trash(menu, 126, 61));                                         // the book button is 104..124 x 61..79
			}
			if (SmpQolNet.has(SmpQolNet.F_QUICK)) {
				out.add(quick(grid.x(1), 65));
			}
			if (SmpQolNet.has(SmpQolNet.F_SORT)) {
				out.add(sortMain(grid.x(0), 65, window));
			}
		} else if (s instanceof CreativeModeInventoryScreen c) {
			if (c.isInventoryOpen()) {
				int y = grid.top() - 3 - SIZE;
				if (SmpQolNet.has(SmpQolNet.F_QUICK)) {
					out.add(quick(grid.x(1), y));
				}
				if (SmpQolNet.has(SmpQolNet.F_SORT)) {
					out.add(sortMain(grid.x(0), y, 0));
				}
			}
		} else if (s instanceof ContainerScreen || s instanceof ShulkerBoxScreen) {
			if (SmpQolNet.has(SmpQolNet.F_SORT) && !SmpQolNet.buttonMenu(window)) {   // a shop menu: every slot is a button
				int first = Integer.MAX_VALUE, last = 0;                                // the container's own rows
				for (Slot sl : menu.slots) {
					if (!(sl.container instanceof Inventory)) {
						first = Math.min(first, sl.y - 1);
						last = Math.max(last, sl.y + 17);
					}
				}
				if (SmpQolNet.sortable(window)) {
					out.add(new Btn("sort-top", grid.x(0), first - GAP - SIZE, SIZE, SIZE, Component.literal("Sort"), true,
						() -> SmpQolNet.sort(window, SmpQolNet.AREA_TOP)));
				}
				out.add(sortMain(grid.x(0), (last + grid.top() - SIZE) / 2, window));
			}
		} else if (s instanceof CraftingScreen) {
			if (SmpQolNet.has(SmpQolNet.F_CRAFT)) {
				int middle = menu.getSlot(0).y + 8;                                     // of the result slot
				craftButtons(out, menu, window, carrying, 1, 9, grid.x(0), middle - SIZE / 2 - PITCH, false);
			}
		}
		return out;
	}

	private static Btn quick(final int x, final int y) {
		return new Btn("quick", x, y, SIZE, SIZE, Component.literal("Stack into nearby chests"), true, () -> SmpQolNet.quickStack(0));
	}

	private static Btn sortMain(final int x, final int y, final int window) {
		return new Btn("sort-main", x, y, SIZE, SIZE, Component.literal("Sort your inventory"), true,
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
		String[] tips = {"Turn the recipe", "Spread items evenly", "Clear the grid"};
		int[] ops = {SmpQolNet.ROTATE, SmpQolNet.SPREAD, SmpQolNet.CLEAR};
		for (int i = 0; i < 3; i++) {
			int op = ops[i];
			int bx = row ? x + i * PITCH : x, by = row ? y : y + i * PITCH;
			Component tip = carrying ? Component.literal(tips[i] + " (put the held item down first)") : Component.literal(tips[i]);
			out.add(new Btn(ids[i], bx, by, SIZE, SIZE, tip, on,
				() -> SmpQolNet.craft(op, window, menu.getStateId())));
		}
	}

	/** The trash slot: an 18 px slot inside the panel, right of the recipe-book button (nothing of the HUD under it). */
	private static Btn trash(final AbstractContainerMenu menu, final int x, final int y) {
		ItemStack shown = SmpQolNet.trashShown();
		ItemStack carried = menu.getCarried();
		Component tip = !carried.isEmpty() ? Component.literal("Trash: click to delete the held item")
			: shown != null ? Component.literal("Trash: click to get ").append(shown.getHoverName()).append(Component.literal(" back"))
			: Component.literal("Trash: click here with an item to delete it");
		boolean active = !carried.isEmpty() || shown != null;
		return new Btn("trash", x, y, 18, 18, tip, active, () -> {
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
			String name = b.id().startsWith("sort") ? "sort" : b.id();
			g.blitSprite(RenderPipelines.GUI_TEXTURED, sprite(name, !b.active() ? "off" : b == hover ? "hover" : "on"), x, y, b.w(), b.h());
		}
		if (hover != null && s.menu.getCarried().isEmpty() || hover != null && hover.id().equals("trash")) {
			g.setTooltipForNextFrame(hover.tip(), mouseX, mouseY);
		}
		publish(s, bs);
	}

	private static void drawTrash(final AbstractContainerScreen<?> s, final GuiGraphicsExtractor g, final Btn b, final int x,
		final int y, final boolean hover) {
		ItemStack shown = SmpQolNet.trashShown();
		if (shown == null) {
			g.blitSprite(RenderPipelines.GUI_TEXTURED, sprite("trash", hover ? "hover" : "on"), x, y, b.w(), b.h());
			return;
		}
		g.blitSprite(RenderPipelines.GUI_TEXTURED, SLOT, x, y, b.w(), b.h());
		g.item(shown, x + 1, y + 1);
		g.itemDecorations(s.getFont(), shown, x + 1, y + 1);
		if (hover) {
			g.fill(x + 1, y + 1, x + 17, y + 17, 0x80FFFFFF);
		}
	}

	private static final Identifier SLOT = Identifier.withDefaultNamespace("container/slot");

	private static Identifier sprite(final String name, final String state) {
		return Identifier.fromNamespaceAndPath("smp", "inv/" + name + "_" + state);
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
		j.append(']');
		if (SmpQolNet.localPage()) {
			obstacles(s, j);
		}
		String now = j.append('}').toString();
		if (!now.equals(published)) {
			published = now;
			setState(now);
		}
	}

	/** Tests: the panel, every slot frame and the recipe book button, all as [x, y, w, h] in GUI pixels. */
	private static void obstacles(final AbstractContainerScreen<?> s, final StringBuilder j) {
		j.append(",\"panel\":[").append(s.leftPos).append(',').append(s.topPos).append(',').append(s.imageWidth).append(',')
			.append(s.imageHeight).append("],\"slots\":[");
		String sep = "";
		for (Slot sl : s.menu.slots) {
			if (sl.isActive() && sl.y > -100) {
				int big = s instanceof CraftingScreen && sl.index == 0 ? 4 : 0;         // the table's result slot is drawn 26x26
				j.append(sep).append('[').append(s.leftPos + sl.x - 1 - big).append(',').append(s.topPos + sl.y - 1 - big).append(',')
					.append(18 + 2 * big).append(',').append(18 + 2 * big).append(']');
				sep = ",";
			}
		}
		j.append(']');
		if (s instanceof AbstractRecipeBookScreen<?> r) {
			net.minecraft.client.gui.navigation.ScreenPosition p = r.getRecipeBookButtonPosition();
			j.append(",\"book\":[").append(p.x()).append(',').append(p.y()).append(",20,18]");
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
