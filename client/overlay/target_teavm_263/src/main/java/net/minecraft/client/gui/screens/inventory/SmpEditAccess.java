// SMP: is somebody writing in a sign or a book, and where the mouse is on a menu (protected fields). Smp overlay, not upstream.

package net.minecraft.client.gui.screens.inventory;

import net.minecraft.client.gui.components.EditBox;
import net.minecraft.client.gui.components.MultiLineEditBox;
import net.minecraft.client.gui.components.events.GuiEventListener;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.network.chat.Component;
import net.minecraft.world.level.block.entity.SignTextSlot;

public final class SmpEditAccess {
	private SmpEditAccess() {
	}

	/** A sign or a book is open for writing. */
	public static boolean writing(final Screen s) {
		return s instanceof AbstractSignEditScreen || s instanceof BookEditScreen || s instanceof BookSignScreen;
	}

	/** A number that changes with every keystroke in a sign or a book (the text itself goes nowhere). */
	public static int hash(final Screen s) {
		int h = 1;
		if (s instanceof AbstractSignEditScreen e) {
			for (SignTextSlot side : SignTextSlot.values()) {
				for (Component c : e.sign.getText(side).getMessages(false)) {
					h = h * 31 + c.getString().hashCode();
				}
			}
			return h;
		}
		for (GuiEventListener w : s.children()) {
			if (w instanceof MultiLineEditBox m) {
				h = h * 31 + m.getValue().hashCode();
			} else if (w instanceof EditBox b) {
				h = h * 31 + b.getValue().hashCode();
			}
		}
		return h;
	}

	/** {left, top} of a container screen in GUI pixels, or null. */
	public static boolean corner(final Screen s, final int[] out) {
		if (!(s instanceof AbstractContainerScreen<?> c)) {
			return false;
		}
		out[0] = c.leftPos;
		out[1] = c.topPos;
		return true;
	}
}
