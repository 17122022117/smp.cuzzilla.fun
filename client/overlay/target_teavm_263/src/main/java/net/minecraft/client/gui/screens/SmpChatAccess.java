// SMP: read the chat screen's text (its input field is protected). Part of the smp overlay, not upstream.
package net.minecraft.client.gui.screens;

/** Touch players type into our own field; the game's input box (and its suggestion list) sits under the phone keyboard. */
public final class SmpChatAccess {
	private SmpChatAccess() {}

	/** The chat line as the game has it, or null when the screen isn't chat. */
	public static String text(final Screen s) {
		return s instanceof ChatScreen c && c.input != null ? c.input.getValue() : null;
	}
}
