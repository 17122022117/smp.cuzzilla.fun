package net.minecraft.client.gui.screens.inventory;

import java.util.HashSet;
import java.util.Set;
import net.minecraft.client.Minecraft;
import net.minecraft.client.input.MouseButtonEvent;
import net.minecraft.client.web.smp.SmpQolNet;
import net.minecraft.world.entity.player.Inventory;
import net.minecraft.world.inventory.ContainerInput;
import net.minecraft.world.inventory.InventoryMenu;
import net.minecraft.world.inventory.Slot;
import net.minecraft.world.item.ItemStack;

/**
 * QoL batch 4 #9 (docs/QOL4-PLAN.md), on every container screen except the creative one:
 * <ul>
 *   <li>scroll down over a stack: one item goes to the other side (chest ↔ your inventory; in your own inventory, main
 *       ↔ hotbar), onto a matching stack with room, else into the first free slot;</li>
 *   <li>scroll up over a stack: one item of that kind comes back from the other side;</li>
 *   <li>shift + drag with an empty cursor: every slot passed over is shift-clicked (vanilla quick-moves the first).</li>
 * </ul>
 * Made only of the clicks vanilla sends (pick up, right-click one down, put back; quick-move), so the server checks each
 * one as usual and a refused click just resyncs. Never on a slot an item can't be put back into (crafting/furnace/trade
 * results: picking those up would craft), never with something on the cursor, never over a bundle (it scrolls itself:
 * the screen asks the bundle first). Switched by the server (smp:qol FEATURES bit 32).
 */
public final class SmpMouseTweaks implements AbstractContainerScreen.WebMouse {
	private static final int LEFT = 1;   // SDL mouse numbering (26.x)
	private static final int NONE = 0, TOP = 1, PLAYER = 2, MAIN = 3, HOTBAR = 4;

	private double scroll;                       // a trackpad sends fractions: one item per whole notch
	private boolean dragging;
	private final Set<Slot> visited = new HashSet<>();
	static String last = "";                     // test probe: the last thing done

	public static void install() {
		AbstractContainerScreen.webMouse = new SmpMouseTweaks();
	}

	private static boolean on(AbstractContainerScreen<?> s) {
		Minecraft mc = Minecraft.getInstance();
		return SmpQolNet.has(SmpQolNet.F_MOUSE) && !(s instanceof CreativeModeInventoryScreen) && mc.player != null
			&& !mc.player.isSpectator() && !SmpQolNet.buttonMenu(s.menu.containerId);   // shop menus: taps only
	}

	@Override
	public boolean scrolled(AbstractContainerScreen<?> s, Slot slot, double scrollY) {
		if (!on(s) || !s.menu.getCarried().isEmpty() || section(s, slot) == NONE) {
			scroll = 0;
			return false;
		}
		ItemStack it = slot.getItem();
		if (it.isEmpty() || !slot.mayPlace(it)) {
			return false;
		}
		if (Math.signum(scroll) != Math.signum(scrollY)) {
			scroll = 0;
		}
		scroll += scrollY;
		while (Math.abs(scroll) >= 1) {
			boolean down = scroll < 0;
			scroll -= Math.signum(scroll);
			if (down ? !pushOne(s, slot) : !pullOne(s, slot)) {
				scroll = 0;
				break;
			}
		}
		return true;
	}

	/** One item from {@code from} to the other side. */
	private static boolean pushOne(AbstractContainerScreen<?> s, Slot from) {
		ItemStack it = from.getItem();
		if (it.isEmpty() || !from.mayPickup(Minecraft.getInstance().player)) {
			return false;
		}
		Slot to = target(s, from, it);
		if (to == null) {
			return false;
		}
		click(s, from, 0);   // the whole stack on the cursor
		click(s, to, 1);     // one down
		click(s, from, 0);   // the rest back
		last = "push " + from.index + ">" + to.index;
		return true;
	}

	/** One item of {@code into}'s kind from the other side onto it. */
	private static boolean pullOne(AbstractContainerScreen<?> s, Slot into) {
		ItemStack it = into.getItem();
		if (it.isEmpty() || it.getCount() >= into.getMaxStackSize(it)) {
			return false;
		}
		int want = other(section(s, into));
		Slot from = null;
		for (Slot c : s.menu.slots) {                        // the last matching stack, like taking from the end
			if (c != into && section(s, c) == want && c.hasItem() && ItemStack.isSameItemSameComponents(c.getItem(), it)
				&& c.mayPickup(Minecraft.getInstance().player) && c.mayPlace(c.getItem())) {
				from = c;
			}
		}
		if (from == null) {
			return false;
		}
		click(s, from, 0);
		click(s, into, 1);
		click(s, from, 0);
		last = "pull " + from.index + ">" + into.index;
		return true;
	}

	/** Where one item of {@code it} goes from {@code from}: a matching stack with room, else the first free slot. */
	private static Slot target(AbstractContainerScreen<?> s, Slot from, ItemStack it) {
		int want = other(section(s, from));
		Slot empty = null;
		for (Slot c : s.menu.slots) {
			if (c == from || section(s, c) != want || !c.mayPlace(it)) {
				continue;
			}
			ItemStack here = c.getItem();
			if (here.isEmpty()) {
				if (empty == null) {
					empty = c;
				}
			} else if (ItemStack.isSameItemSameComponents(here, it) && here.getCount() < c.getMaxStackSize(here)) {
				return c;
			}
		}
		return empty;
	}

	private static int section(AbstractContainerScreen<?> s, Slot slot) {
		if (slot.container instanceof Inventory) {
			int i = slot.getContainerSlot();
			if (i < 0 || i > 35) {
				return NONE;                                       // armour, off hand
			}
			return s.menu instanceof InventoryMenu ? (i < 9 ? HOTBAR : MAIN) : PLAYER;
		}
		return s.menu instanceof InventoryMenu ? NONE : TOP;    // the 2x2 grid and its result stay out of it
	}

	private static int other(int section) {
		return switch (section) {
			case TOP -> PLAYER;
			case PLAYER -> TOP;
			case MAIN -> HOTBAR;
			case HOTBAR -> MAIN;
			default -> -1;
		};
	}

	private static void click(AbstractContainerScreen<?> s, Slot slot, int button) {
		s.slotClicked(slot, slot.index, button, ContainerInput.PICKUP);
	}

	@Override
	public void pressed(AbstractContainerScreen<?> s, MouseButtonEvent event, Slot slot) {
		net.minecraft.client.web.smp.SmpLive.pressed();
		visited.clear();
		dragging = on(s) && event.button() == LEFT && event.hasShiftDown() && s.menu.getCarried().isEmpty();
		if (dragging && slot != null) {
			visited.add(slot);                                     // vanilla's own shift-click moves this one
		}
	}

	@Override
	public boolean dragged(AbstractContainerScreen<?> s, MouseButtonEvent event, Slot slot) {
		if (!dragging || !on(s) || !event.hasShiftDown() || !s.menu.getCarried().isEmpty()) {
			dragging = dragging && event.hasShiftDown() && s.menu.getCarried().isEmpty();
			return false;
		}
		if (slot != null && slot.hasItem() && visited.add(slot)) {
			s.slotClicked(slot, slot.index, 0, ContainerInput.QUICK_MOVE);
			last = "shift-drag " + slot.index;
		}
		return true;
	}

	@Override
	public void released() {
		dragging = false;
		visited.clear();
	}

	/** Test probe (window.__smpMouseTweaks): the last move. */
	public static String probe() {
		return last;
	}
}
