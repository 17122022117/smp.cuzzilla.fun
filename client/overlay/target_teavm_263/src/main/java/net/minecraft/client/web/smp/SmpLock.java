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
		SmpPresets.install();   // browser-tuned presets (+ forced values), before Minecraft applies the saved one
		purge();
		SmpPacks.sync();
	}

	/** Every frame, after runFrame: never throws (a bad entity name or pack must not break the frame loop). */
	/** Upstream's chat receive hook (mods are locked out, so it's free): shared waypoints (review CMAP-20). Never
	 *  swallows a line. Set every frame in case webcraft's mod loader resets its hooks after we installed. */
	private static final java.util.function.Predicate<net.minecraft.network.chat.Component> CHAT_SEEN = c -> {
		try {
			SmpWaypoints.onChat(c);
			SmpTvNet.chat = c.getString();
			SmpTvNet.chatAt = System.currentTimeMillis();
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
			SmpPresent.frame();
		} catch (Throwable t) {
			System.out.println("[smp] present: " + t);
		}
		try {
			SmpHop.frame();
		} catch (Throwable t) {
			System.out.println("[smp] hop: " + t);
		}
		try {
			SmpMenu.frame(net.minecraft.client.Minecraft.getInstance());
		} catch (Throwable t) {
			System.out.println("[smp] menu background: " + t);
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
		try {
			SmpQolNet.drain();
		} catch (Throwable t) {
			System.out.println("[smp] qol: " + t);
		}
		try {
			SmpFullscreen.frame();   // the Ctrl-sprint tip
			SmpToasts.frame();       // our pop-ups, one at a time
		} catch (Throwable t) {
			System.out.println("[smp] ctrl tip: " + t);
		}
		try {
			net.minecraft.client.SmpViewLabel.frame();   // Render Distance: "(actual: N)" (smp-polish ViewDistance)
		} catch (Throwable t) {
			System.out.println("[smp] view label: " + t);
		}
	}

	public static void install() {
		if (installed) {
			return;
		}
		installed = true;
		early();
		Gui.webScreenFilter = SmpLock::filter;
		Gui.webScreenUnder = SmpMenu::under;
		net.minecraft.client.gui.screens.LoadingOverlay.webLogo = SmpScreen::loadingWordmark;   // reload screen in our brand
		com.mojang.renderpearl.backend.opengl.SmpFrameHook.install(SmpGallery::wantsFrame, SmpGallery::frame);   // F2 (gallery)
		SmpClouds.install();   // no raw vanilla clouds under a shader pack (WebGL)
		SmpTooltips.install();   // shulker box previews (mod-style pack)
		SmpHud.install();   // minimap, waypoints, look-at panel, food bar (client mods round)
		SmpPickupFeed.install();   // "+12 Cobblestone" at the right edge (QoL batch 4 #11)
		SmpTv.install();     // TVs (docs/TV-PLAN.md)
		SmpCars.install();   // cars: Immersive Vehicles models, lamps, riders (docs/CARS-PLAN.md § Client); after SmpTv
		SmpGuns.install();   // guns: TaCZ models + animations, fire/aim input, smp:gun channel (docs/GUNS-PLAN.md)
		SmpCarNet.install();   // cars you drive: the smp:car channel, prediction, cameras (§ Driving client); after SmpGuns (the payload hook chains)
		SmpQolNet.install();   // smp:qol (QoL batch 4): after the guns, it passes smp:gun payloads on
		net.minecraft.client.gui.screens.inventory.SmpInvBar.install();   // inventory buttons (sort, stack, grid, trash)
		net.minecraft.client.gui.screens.inventory.SmpMouseTweaks.install();   // scroll a stack across, shift-drag (QoL batch 4 #9)
		SmpLadders.install();                                                  // faster ladder climbing (QoL batch 4 #21)
		SmpFullscreen.install();                       // Video Settings: "Fullscreen: OFF (F11)"
		net.minecraft.client.SmpViewLabel.install();   // Render Distance shows what the server gives (actual: N)
		net.minecraft.client.multiplayer.ClientPacketListener.webEffectFilter =   // 1.8 combat: no modern swing sounds
				a -> SmpCombat.drop((String) a[0], (Double) a[1], (Double) a[2], (Double) a[3]);
		net.minecraft.client.Minecraft.webBlockHit = SmpCombat::blockHit;   // 1.8 block-hit (COMBAT-11)
		SmpSkins.startPolling();
		// Options: "Skins..." replaces "Online..." (server-list toggles are pointless here)
		net.minecraft.client.sounds.SoundEngine.webBeforePlay = SmpSounds::rank;
		net.minecraft.client.renderer.SubmitNodeCollection.webWall = SmpWalls::draw;
		net.minecraft.client.player.LocalPlayer.webNoSprint = SmpGuns::noSprint;
		OptionsScreen.webOnlineButtonOverride = SmpVoice::optionsButton;   // "SMP Settings..." hub
	}

	/** Pack screens and shaders only; no file inputs, no mods, no worlds, no Modrinth. Replaces WebPacks.install(). */
	public static void installPacks() {
		net.minecraft.client.Minecraft.webDropPacks = SmpPacks::leaveOut;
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
		if (screen instanceof net.minecraft.client.gui.screens.dialog.ServerLinksDialogScreen links) {
			return SmpLinks.instead(links);                     // Esc → Server Links…: picture cards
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
			|| s instanceof SmpBrowseSkins
			|| s instanceof SmpBrowseSkins.Large
			// our settings screens, reachable from Options on the connecting / kicked screen (review COVL-3): changing a
			// skin, voice keys, the controller or the HUD doesn't need a world (People and Schematics do: not here)
			|| s instanceof SmpVoiceScreen.Hub
			|| s instanceof SmpVoiceScreen
			|| s instanceof SmpControlsScreen
			|| s instanceof SmpHudScreen
			|| s instanceof SmpTvSettings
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
		boolean dirty = forced(mc.options);
		dirty |= sprintKey(mc);
		dirty |= unbindVanilla(mc);
		dirty |= SmpOptions.enforce(mc);   // hidden settings keep their pinned values (owner 2026-12-23), quietly
		if (dirty) {
			mc.options.save();
		}
	}

	/**
	 * Vanilla 26.3 keys that clash with ours, unbound once (owner 12-23, DECISIONS § Keys): Friends on O (our ping) and
	 * Quick Actions on G (gun fire mode), both screens nobody needs here; creative's Save Hotbar on C (zoom, which
	 * SmpHud.bootOptions binds to C: owner 12-23 kept zoom and gave up saving hotbars on the test plot). Only while the key is still on vanilla's
	 * default, and only once (localStorage flag): a key the player sets later stays theirs.
	 * client/test/test_configs.py reads this table (no default key collides).
	 */
	static final String[][] UNBIND_VANILLA = {{"key.friends", "key.keyboard.o"}, {"key.quickActions", "key.keyboard.g"},
		{"key.saveToolbarActivator", "key.keyboard.c"}, {"key.loadToolbarActivator", "key.keyboard.x"}};
	/** How many of these were there when a player's client last did it: only what came since is unbound, a player's own choice stays. */
	private static final int UNBOUND_FIRST = 3;

	static boolean unbindVanilla(final Minecraft mc) {
		int done = Math.min(vanillaUnbound(UNBOUND_FIRST), UNBIND_VANILLA.length);
		if (done == UNBIND_VANILLA.length) {
			return false;
		}
		boolean changed = false;
		for (net.minecraft.client.KeyMapping k : new net.minecraft.client.KeyMapping[] {mc.options.keyFriends, mc.options.keyQuickActions,
			mc.options.keySaveHotbarActivator, mc.options.keyLoadHotbarActivator}) {
			for (String[] u : java.util.Arrays.copyOfRange(UNBIND_VANILLA, done, UNBIND_VANILLA.length)) {
				if (k.getName().equals(u[0]) && k.saveString().equals(u[1])) {
					k.setDown(false);
					k.setKey(com.mojang.blaze3d.platform.InputConstants.UNKNOWN);
					changed = true;
				}
			}
		}
		if (changed) {
			net.minecraft.client.KeyMapping.resetMapping();
		}
		setVanillaUnbound(UNBIND_VANILLA.length);
		return changed;
	}

	/** "1" is from before the count was kept. */
	@JSBody(params = "first", script = "try { var v = window.localStorage.getItem('smp.vanilla-keys-unbound'); return v === null ? 0 : v === '1' ? first : +v || 0; } catch (e) { return 1000; }")
	private static native int vanillaUnbound(int first);

	@JSBody(params = "n", script = "try { window.localStorage.setItem('smp.vanilla-keys-unbound', '' + n); } catch (e) {}")
	private static native void setVanillaUnbound(int n);

	/**
	 * Values we force whatever the player picks (V-Sync: with it off and the game faster than the monitor, mouse input
	 * breaks; webcraft's chunk-update priority). Applied quietly, so they never turn the player's preset into "Custom",
	 * and again after every preset (Options.webAfterPreset), so no preset undoes them. True when something changed.
	 */
	static boolean forced(final net.minecraft.client.Options options) {
		boolean[] dirty = {false};
		options.webQuietly(() -> {
			if (!options.enableVsync().get()) {
				SmpPresets.put(options.enableVsync(), true);   // (put: an open options screen's widget follows)
				dirty[0] = true;
			}
			dirty[0] |= SmpOptions.video(options);   // hidden video settings a preset touches (Max Framerate, Improved Transparency)
			if (options.prioritizeChunkUpdates().get() != net.minecraft.client.PrioritizeChunkUpdates.PLAYER_AFFECTED) {
				SmpPresets.put(options.prioritizeChunkUpdates(), net.minecraft.client.PrioritizeChunkUpdates.PLAYER_AFFECTED);
				dirty[0] = true;
			}
		});
		return dirty[0];
	}

	/** Sprint: Ctrl, vanilla's own default, in and out of fullscreen (owner 12-22). */
	static final String SPRINT_KEY = "key.keyboard.left.control";
	/** Keys our earlier rules moved sprint to: R (collided with reload), then X outside fullscreen (collided with
	 *  vanilla's Load Hotbar Activator and Toggle Improved Transparency). Moved back to Ctrl once. */
	static final String OLD_SPRINT_KEY = "key.keyboard.r";

	/**
	 * The sprint key while the player hasn't picked one: Ctrl, like vanilla. Ctrl+W in a window would close the tab, but
	 * in a world the leave-page prompt catches it (upstream armUnloadPrompt), and in fullscreen the keyboard lock gives
	 * the game every key but the Windows keys. Anyone on a key we set (R, X) goes back to Ctrl once; any other key they
	 * set is theirs and stays.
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
		String want = SPRINT_KEY;
		if (now.equals(want)) {
			return false;
		}
		mc.options.keySprint.setDown(false);
		mc.options.keySprint.setKey(com.mojang.blaze3d.platform.InputConstants.getKey(want));
		net.minecraft.client.KeyMapping.resetMapping();
		setSprintMode(want);
		return true;
	}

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
