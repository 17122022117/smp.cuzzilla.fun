// SMP: switching game pages on a phone (smp <-> kitpvp <-> brawl <-> season 0, smp-guard.js section 9). Part of the smp overlay,
// not upstream. The page asks (window.__smpHopTo); this disconnects like the pause menu's Disconnect, so the world is
// freed and the server logs the player out at once, then lets the page navigate (window.__smpHopGo).

package net.minecraft.client.web.smp;

import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.network.chat.Component;
import org.teavm.jso.JSBody;

public final class SmpHop {
	private SmpHop() {
	}

	private static int stage;             // 0 idle · 1.. frames since the disconnect · -1 handed back to the page

	public static void frame() {
		if (stage < 0 || !requested()) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		if (stage == 0) {
			stage = 1;
			System.out.println("[smp] hop: disconnecting before the page switch");
			try {
				if (mc != null && mc.level != null) {
					mc.level.disconnect(Component.literal("Switching servers"));
					mc.disconnect(new GenericMessageScreen(Component.literal("Switching servers…")), false);
				}
			} catch (RuntimeException e) {
				System.out.println("[smp] hop: " + e);
			}
			return;
		}
		if (++stage >= 3) {                   // the message screen got drawn: the page can go
			stage = -1;
			go();
		}
	}

	@JSBody(script = "return !!window.__smpHopTo;")
	private static native boolean requested();

	@JSBody(script = "if (window.__smpHopGo) { window.__smpHopGo(); }")
	private static native void go();
}
