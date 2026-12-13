// SMP: press a key binding the way a real key would (smp overlay, not upstream). Lives in net.minecraft.client
// because KeyMapping.key is protected: going through the binding's own key keeps a player's rebinds working.

package net.minecraft.client;

public final class SmpKeys {
	private SmpKeys() {
	}

	/** One press: what vanilla does on a key-down event (consumeClick() sees it once). */
	public static void click(KeyMapping mapping) {
		if (mapping != null && !mapping.isUnbound()) {
			KeyMapping.click(mapping.key);
		}
	}

	/** The GLFW key code a mapping is bound to, or -1 (unbound / a mouse button). */
	public static int keyCode(KeyMapping mapping) {
		if (mapping == null || mapping.isUnbound()) {
			return -1;
		}
		int v = mapping.key.getValue();
		return v >= 32 ? v : -1;                   // GLFW keys start at 32 (space); mouse buttons are 0-7
	}
}
