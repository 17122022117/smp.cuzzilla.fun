// SMP lockdown for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import java.io.File;
import net.minecraft.client.Minecraft;
import net.minecraft.client.gui.Gui;
import net.minecraft.client.gui.components.PopupScreen;
import net.minecraft.client.gui.screens.AccessibilityOnboardingScreen;
import net.minecraft.client.gui.screens.AlertScreen;
import net.minecraft.client.gui.screens.ConfirmScreen;
import net.minecraft.client.gui.screens.ConnectScreen;
import net.minecraft.client.gui.screens.CreditsAndAttributionScreen;
import net.minecraft.client.gui.screens.DirectJoinServerScreen;
import net.minecraft.client.gui.screens.DisconnectedScreen;
import net.minecraft.client.gui.screens.GenericMessageScreen;
import net.minecraft.client.gui.screens.GenericWaitingScreen;
import net.minecraft.client.gui.screens.LevelLoadingScreen;
import net.minecraft.client.gui.screens.ProgressScreen;
import net.minecraft.client.gui.screens.Screen;
import net.minecraft.client.gui.screens.TitleScreen;
import net.minecraft.client.gui.screens.multiplayer.JoinMultiplayerScreen;
import net.minecraft.client.gui.screens.multiplayer.WarningScreen;
import net.minecraft.client.gui.screens.options.OptionsScreen;
import net.minecraft.client.gui.screens.options.OptionsSubScreen;
import net.minecraft.client.gui.screens.packs.PackSelectionScreen;
import net.minecraft.client.gui.screens.telemetry.TelemetryInfoScreen;
import net.minecraft.client.gui.screens.worldselection.CreateWorldScreen;
import net.minecraft.client.gui.screens.worldselection.EditWorldScreen;
import net.minecraft.client.gui.screens.worldselection.SelectWorldScreen;
import net.minecraft.client.web.CreditsScreen;
import net.minecraft.client.web.LanJoinScreen;
import net.minecraft.client.web.OpenToLanScreen;
import net.minecraft.client.web.ProfileScreen;
import net.minecraft.client.web.RelaysScreen;
import net.minecraft.client.web.mods.ModrinthProjectScreen;
import net.minecraft.client.web.mods.ModsScreen;
import net.minecraft.client.web.shaderpack.ShaderOptionsScreen;
import net.minecraft.client.web.shaderpack.ShaderPackScreen;
import net.minecraft.network.chat.Component;
import org.teavm.jso.JSBody;

/**
 * All SMP-only policy lives here. Hooked in from upstream code by tiny anchored edits (client/apply_smp.py):
 * <ul>
 *   <li>{@code Gui.setScreen} → {@link #filter}: the only place every screen change passes through.</li>
 *   <li>{@code WebMain.boot} → {@link #install}: before any webcraft feature installs itself.</li>
 * </ul>
 */
public final class SmpLock {
	public static final boolean ENABLED = true;

	private static boolean installed;
	/** True once the player reached the world since the last connect attempt: a later disconnect is a kick/leave. */
	private static boolean wasInWorld;

	private SmpLock() {
	}

	private static boolean early;

	/** Very start of WebMain.boot, before Minecraft scans pack folders: purge injected content, sync curated packs. */
	public static void early() {
		if (early) {
			return;
		}
		early = true;
		purge();
		SmpPacks.sync();
	}

	/** Every frame, after runFrame: never throws (a bad entity name or pack must not break the frame loop). */
	/** Upstream's chat receive hook (mods are locked out, so it's free): shared waypoints (review CMAP-20). Never
	 *  swallows a line. Set every frame in case webcraft's mod loader resets its hooks after we installed. */
	private static final java.util.function.Predicate<net.minecraft.network.chat.Component> CHAT_SEEN = c -> {
		try {
			SmpWaypoints.onChat(c);
		} catch (Throwable t) {
			System.out.println("[smp] chat hook: " + t);
		}
		return false;
	};

	public static void frame() {
		net.minecraft.client.multiplayer.ClientPacketListener.webChatReceiveHook = CHAT_SEEN;
		// mods are locked out: upstream's mod input hooks (7852f0e) must never take a click (they ate every GUI click
		// in the pin-move trial: inventories, the bench, menus)
		net.minecraft.client.MouseHandler.webMouseButtonHook = null;
		net.minecraft.client.MouseHandler.webModOverlayMouseButtonHook = null;
		try {
			SmpVoice.frame();
		} catch (Throwable t) {
			System.out.println("[smp] voice frame: " + t);
		}
		try {
			SmpPacks.poll();
		} catch (Throwable t) {
			System.out.println("[smp] packs: " + t);
		}
		try {
			sprintFrame();
		} catch (Throwable t) {
			System.out.println("[smp] sprint key: " + t);
		}
		try {
			SmpGamepad.frame();
		} catch (Throwable t) {
			System.out.println("[smp] gamepad: " + t);
		}
		try {
			SmpTouch.frame();
		} catch (Throwable t) {
			System.out.println("[smp] touch: " + t);
		}
		try {
			SmpHop.frame();
		} catch (Throwable t) {
			System.out.println("[smp] hop: " + t);
		}
		try {
			SmpClouds.handLightFrame();
		} catch (Throwable t) {
			System.out.println("[smp] hand light: " + t);
		}
		try {
			SmpHud.frame();
		} catch (Throwable t) {
			System.out.println("[smp] hud frame: " + t);
		}
		try {
			SmpSchematics.frame();
		} catch (Throwable t) {
			System.out.println("[smp] schematics: " + t);
		}
		try {
			SmpGuns.frame();
		} catch (Throwable t) {
			System.out.println("[smp] guns: " + t);
		}
		try {
			SmpCars.frame();
		} catch (Throwable t) {
			System.out.println("[smp] cars: " + t);
		}
		try {
			SmpCarCheck.frame();   // tests: the physics core's determinism in this browser (local pages only)
		} catch (Throwable t) {
			System.out.println("[smp] car check: " + t);
		}
	}

	public static void install() {
		if (installed) {
			return;
		}
		installed = true;
		early();
		Gui.webScreenFilter = SmpLock::filter;
		net.minecraft.client.gui.screens.LoadingOverlay.webLogo = SmpScreen::loadingWordmark;   // reload screen in our brand
		com.mojang.renderpearl.backend.opengl.SmpFrameHook.install(SmpGallery::wantsFrame, SmpGallery::frame);   // F2 (gallery)
		SmpClouds.install();   // no raw vanilla clouds under a shader pack (WebGL)
		SmpTooltips.install();   // shulker box previews (mod-style pack)
		SmpHud.install();   // minimap, waypoints, look-at panel, food bar (client mods round)
		SmpTv.install();     // TV spike (docs/TV-PLAN.md step 1)
		SmpCars.install();   // cars: Immersive Vehicles models, lamps, riders (docs/CARS-PLAN.md § Client); after SmpTv
		SmpGuns.install();   // guns: TaCZ models + animations, fire/aim input, smp:gun channel (docs/GUNS-PLAN.md)
		SmpCarNet.install();   // cars you drive: the smp:car channel, prediction, cameras (§ Driving client); after SmpGuns (the payload hook chains)
		net.minecraft.client.multiplayer.ClientPacketListener.webEffectFilter =   // 1.8 combat: no modern swing sounds
				a -> SmpCombat.drop((String) a[0], (Double) a[1], (Double) a[2], (Double) a[3]);
		net.minecraft.client.Minecraft.webBlockHit = SmpCombat::blockHit;   // 1.8 block-hit (COMBAT-11)
		SmpSkins.startPolling();
		// Options: "Skins..." replaces "Online..." (server-list toggles are pointless here)
		net.minecraft.client.sounds.SoundEngine.webBeforePlay = SmpSounds::rank;
		net.minecraft.client.player.LocalPlayer.webNoSprint = SmpGuns::noSprint;
		OptionsScreen.webOnlineButtonOverride = SmpVoice::optionsButton;   // "SMP Settings..." hub
	}

	/** Pack screens and shaders only; no file inputs, no mods, no worlds, no Modrinth. Replaces WebPacks.install(). */
	public static void installPacks() {
		PackSelectionScreen.openPackFolderOverride = () -> {
		};
		PackSelectionScreen.openPackFolderTitleOverride = Component.literal("Packs are provided by the server");
		net.minecraft.client.web.shaderpack.ShaderPacks.install();
	}

	/** The one server this client may join: our own origin's /connect (set and frozen by smp-guard.js). */
	@JSBody(script = "var s = window.__minecraftWebServer; if (typeof s === 'string' && s) { return s; }"
		+ " return (location.protocol === 'https:' ? 'wss://' : 'ws://') + location.host + '/connect';")
	public static native String serverAddress();

	// ------------------------------------------------------------------ screen gate

	public static Screen filter(final Screen screen) {
		Minecraft mc = Minecraft.getInstance();
		boolean inWorld = mc != null && mc.level != null;
		if (mc != null && mc.options != null) {
			enforceOptions(mc);
		}
		if (screen != null && inWorld) {
			// a pointer lock granted late (after this screen opened) would swallow GUI clicks; drop it now
			releasePointerLock();
		}
		if (screen == null) {
			if (inWorld) {
				wasInWorld = true;
				SmpScreen.resetBackoff();
			}
			return null;
		}
		if (screen instanceof SmpScreen) {
			return screen;
		}
		if (screen instanceof ConnectScreen) {
			wasInWorld = false;
			return screen;
		}
		if (screen instanceof DisconnectedScreen) {
			Component why = screen.getNarrationMessage();
			return wasInWorld ? SmpScreen.stopped(why) : SmpScreen.failed(why);
		}
		if (isEscape(screen)) {
			if (inWorld) {
				return null;
			}
			// TitleScreen at boot, or JoinMultiplayerScreen after Pause → Disconnect
			return wasInWorld ? SmpScreen.stopped(Component.literal("You left the server.")) : SmpScreen.connecting();
		}
		if (!inWorld && !allowedOutOfWorld(screen)) {
			return wasInWorld ? SmpScreen.stopped(Component.empty()) : SmpScreen.connecting();
		}
		if (screen instanceof net.minecraft.client.gui.screens.options.controls.ControlsScreen c
			&& !(screen instanceof net.minecraft.client.gui.screens.options.controls.SmpControls)) {
			// Options → Controls gets a "Controller..." entry (the controller page)
			return new net.minecraft.client.gui.screens.options.controls.SmpControls(
				net.minecraft.client.gui.screens.options.SmpOptionsAccess.parent(c), mc.options);
		}
		return screen;
	}

	/** Screens that lead away from the SMP. Blocked everywhere. instanceof, not class names (TeaVM strips them). */
	static boolean isEscape(final Screen s) {
		return s instanceof TitleScreen
			|| s instanceof JoinMultiplayerScreen
			|| s instanceof DirectJoinServerScreen
			|| s instanceof WarningScreen
			|| s instanceof SelectWorldScreen
			|| s instanceof CreateWorldScreen
			|| s instanceof EditWorldScreen
			|| s instanceof net.minecraft.realms.RealmsScreen
			|| s instanceof com.mojang.realmsclient.RealmsMainScreen
			|| s instanceof OpenToLanScreen
			|| s instanceof LanJoinScreen
			|| s instanceof RelaysScreen
			|| s instanceof ProfileScreen
			|| s instanceof CreditsScreen
			|| s instanceof net.minecraft.client.gui.screens.options.OnlineOptionsScreen
			|| s instanceof ModsScreen
			|| s instanceof ModrinthProjectScreen
			|| (s instanceof PackSelectionScreen p && !isResourcePackScreen(p));
	}

	/** Allowlist while not in a world: connecting/loading, settings, packs, confirmations. */
	static boolean allowedOutOfWorld(final Screen s) {
		return s instanceof OptionsScreen
			|| s instanceof SmpSkinScreen
			// our settings screens, reachable from Options on the connecting / kicked screen (review COVL-3): changing a
			// skin, voice keys, the controller or the HUD doesn't need a world (People and Schematics do: not here)
			|| s instanceof SmpVoiceScreen.Hub
			|| s instanceof SmpVoiceScreen
			|| s instanceof SmpControlsScreen
			|| s instanceof SmpHudScreen
			|| s instanceof OptionsSubScreen
			|| s instanceof PackSelectionScreen
			|| s instanceof ShaderPackScreen
			|| s instanceof ShaderOptionsScreen
			|| s instanceof ConfirmScreen
			|| s instanceof AlertScreen
			|| s instanceof PopupScreen
			|| s instanceof GenericMessageScreen
			|| s instanceof GenericWaitingScreen
			|| s instanceof ProgressScreen
			|| s instanceof LevelLoadingScreen
			|| s instanceof AccessibilityOnboardingScreen
			|| s instanceof CreditsAndAttributionScreen
			|| s instanceof TelemetryInfoScreen;
	}

	static boolean isResourcePackScreen(final PackSelectionScreen p) {
		String dir = String.valueOf(p.packDir()).replace('\\', '/');
		return dir.endsWith("/resourcepacks") || dir.equals("resourcepacks") || dir.endsWith("/resourcepacks/");
	}

	// ------------------------------------------------------------------ client options (QOL2 package E)

	/**
	 * Run on every screen change (cheap):
	 * <ul>
	 *   <li>V-Sync always on and the frame limit never below 60, so every player gets the same smooth frame pacing
	 *       (WebMain's pacer also ignores the option, see apply_smp.py); a player who switches it off in Video Settings
	 *       gets it back on the next screen change.</li>
	 *   <li>The sprint key: {@link #sprintKey}.</li>
	 * </ul>
	 */
	static void enforceOptions(final Minecraft mc) {
		boolean dirty = false;
		if (!mc.options.enableVsync().get()) {
			mc.options.enableVsync().set(true);
			dirty = true;
		}
		if (mc.options.framerateLimit().get() < 60) {
			mc.options.framerateLimit().set(net.minecraft.client.Options.UNLIMITED_FRAMERATE_CUTOFF);
			dirty = true;
		}
		dirty |= sprintKey(mc);
		if (dirty) {
			mc.options.save();
		}
	}

	/** Sprint outside fullscreen. Not R: that's reload (it was our first pick, {@link #OLD_SPRINT_KEY}). */
	static final String SPRINT_KEY = "key.keyboard.x";
	static final String FULL_SPRINT_KEY = "key.keyboard.left.control";
	static final String OLD_SPRINT_KEY = "key.keyboard.r";

	/**
	 * The sprint key while the player hasn't picked one: Ctrl in fullscreen where the browser gives the game every key
	 * (Chrome, Edge, Brave), X everywhere else, where Ctrl+W would close the tab. Any other key they set is theirs.
	 */
	static boolean sprintKey(final Minecraft mc) {
		String now = mc.options.keySprint.saveString(), mode = sprintMode();
		if (mode.isEmpty()) {              // first time with this rule
			boolean old = sprintMoved();   // we moved them to R once; a Ctrl they set back since then is their choice
			mode = old ? now.equals(OLD_SPRINT_KEY) ? now : "own" : mc.options.keySprint.isDefault() ? now : "own";
			setSprintMode(mode);
		} else if (!mode.equals("own") && !now.equals(mode)) {      // not the key we set last: the player's own pick
			mode = "own";
			setSprintMode(mode);
		}
		if (mode.equals("own")) {
			return false;
		}
		String want = keyboardOurs() ? FULL_SPRINT_KEY : SPRINT_KEY;
		if (now.equals(want)) {
			return false;
		}
		mc.options.keySprint.setDown(false);
		mc.options.keySprint.setKey(com.mojang.blaze3d.platform.InputConstants.getKey(want));
		net.minecraft.client.KeyMapping.resetMapping();
		setSprintMode(want);
		return true;
	}

	private static boolean wasOurs;

	/** Every frame: fullscreen came or went. */
	private static void sprintFrame() {
		boolean ours = keyboardOurs();
		Minecraft mc = Minecraft.getInstance();
		if (ours != wasOurs && mc != null && mc.options != null) {
			wasOurs = ours;
			if (sprintKey(mc)) {
				mc.options.save();         // the key and our note of it go together
			}
		}
	}

	@JSBody(script = "return !!(document.fullscreenElement && navigator.keyboard && navigator.keyboard.lock);")
	private static native boolean keyboardOurs();

	/** '' = not decided yet, 'own' = the player's, else the key we set last. */
	@JSBody(script = "try { return window.localStorage.getItem('smp.sprint-key') || ''; } catch (e) { return 'own'; }")
	private static native String sprintMode();

	@JSBody(params = "m", script = "try { window.localStorage.setItem('smp.sprint-key', m); } catch (e) {}")
	private static native void setSprintMode(String m);

	@JSBody(script = "try { return window.localStorage.getItem('smp.sprint-moved') === '1'; } catch (e) { return true; }")
	private static native boolean sprintMoved();

	@JSBody(script = "try { if (document.pointerLockElement && document.exitPointerLock) { document.exitPointerLock(); } } catch (e) {}")
	private static native void releasePointerLock();

	// ------------------------------------------------------------------ storage purge

	/** Remove anything a player may have injected into browser storage for features we disabled. */
	static void purge() {
		deleteTree(new File("/config/mods"));
		clearLocalStorage();
	}

	static void deleteTree(final File f) {
		if (!f.exists()) {
			return;
		}
		File[] kids = f.listFiles();
		if (kids != null) {
			for (File k : kids) {
				deleteTree(k);
			}
		}
		if (!f.delete()) {
			System.out.println("[smp] could not delete " + f);
		}
	}

	@JSBody(script = "try {"
		+ " var ls = window.localStorage, drop = [];"
		+ " for (var i = 0; i < ls.length; i++) { var k = ls.key(i);"
		+ "   if (k === 'minecraft.modprofile.selected' || k === 'minecraft.webmods.hasJavaMods'"
		+ "     || k === 'minecraft.modbuilder.url' || k === 'minecraft_web:modrinth.installed'"
		+ "     || k.indexOf('eagler.mod.') === 0 || k.indexOf('webcraft.updater.') === 0) { drop.push(k); } }"
		+ " for (var j = 0; j < drop.length; j++) { ls.removeItem(drop[j]); }"
		+ "} catch (e) {}")
	private static native void clearLocalStorage();
}
