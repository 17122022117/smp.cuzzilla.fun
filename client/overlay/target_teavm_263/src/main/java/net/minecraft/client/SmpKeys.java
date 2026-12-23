// SMP: press a key binding the way a real key would (smp overlay, not upstream). Lives in net.minecraft.client
// because KeyMapping.key is protected: going through the binding's own key keeps a player's rebinds working.

package net.minecraft.client;

public final class SmpKeys {
	private SmpKeys() {
	}

	/** Told of every press made here, as MouseHandler.webKeyClick is of a mouse button's (SmpCarPick). */
	public static java.util.function.Consumer<com.mojang.blaze3d.platform.InputConstants.Key> onClick;

	/** One press: what vanilla does on a key-down event (consumeClick() sees it once). */
	public static void click(KeyMapping mapping) {
		if (mapping != null && !mapping.isUnbound()) {
			KeyMapping.click(mapping.key);
			if (onClick != null) {
				onClick.accept(mapping.key);
			}
		}
	}
}
