// SMP: client mods round (owner 2026-12-10): minimap + waypoints, look-at panel, AppleSkin, zoom key. Smp overlay.

package net.minecraft.client.web.smp;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.gui.GuiGraphicsExtractor;
import net.minecraft.client.gui.Hud;
import net.minecraft.resources.Identifier;
import org.teavm.jso.JSBody;

/**
 * The hub of the client mods round: our keys (Options › Controls, category smp.cuzzilla.fun: B add waypoint, U map &
 * waypoints screen, Y minimap on/off, J fullscreen world map (SmpMapScreen) — Xaero's keys, except the world map's M; M/N are voice mute/deafen; vanilla's own zoom key bound to C the first time), the per-browser settings
 * (localStorage "smp.hud"), the Hud hooks (client/apply_smp.py) and the test/debug state (window.__smpHud, commands
 * through window.__smpHudCmd). Fair by design: only what the client already knows (no cave map, no player or mob radar,
 * no container contents).
 */
public final class SmpHud {
	static KeyMapping keyWaypoint, keyScreen, keyMinimap, keyWorldMap;
	static boolean minimap = true, waypoints = true, lookAt = true, food = true, pickups = true;
	/** Cars: the driver sees their own arms on the wheel in first person (off: vanilla's hand, as on foot). */
	static boolean carArms = true;
	/** Cars: the view trembles a little near top speed. */
	static boolean carShake = true;
	static int size = 64;
	private static int frames, probe;

	private SmpHud() {
	}

	/** Before Options is built (WebMain boot): our keys, and vanilla zoom on C unless the player bound it. */
	public static void bootOptions(final java.io.File optionsFile) {
		try {
			KeyMapping.Category cat = KeyMapping.Category.register(Identifier.fromNamespaceAndPath("smp", "main"));
			keyWaypoint = new KeyMapping("key.smp.waypoint", com.mojang.blaze3d.platform.InputConstants.KEY_B, cat);
			keyScreen = new KeyMapping("key.smp.waypoints", com.mojang.blaze3d.platform.InputConstants.KEY_U, cat);
			keyMinimap = new KeyMapping("key.smp.minimap", com.mojang.blaze3d.platform.InputConstants.KEY_Y, cat);
			keyWorldMap = new KeyMapping("key.smp.worldmap", com.mojang.blaze3d.platform.InputConstants.KEY_J, cat);
			SmpPings.keyPing = new KeyMapping("key.smp.ping", com.mojang.blaze3d.platform.InputConstants.KEY_O, cat);
			SmpReel.keySkip = new KeyMapping("key.smp.reel", com.mojang.blaze3d.platform.InputConstants.KEY_RETURN, cat);
			Options.webExtraKeys = new KeyMapping[] {keyWaypoint, keyScreen, keyMinimap, keyWorldMap, SmpPings.keyPing, SmpReel.keySkip,
					SmpTv.keyFull = new KeyMapping("key.smp.tvfull", com.mojang.blaze3d.platform.InputConstants.KEY_F8, cat),
					SmpGuns.keyReload = new KeyMapping("key.smp.reload", com.mojang.blaze3d.platform.InputConstants.KEY_R, cat),
					SmpGuns.keyInspect = new KeyMapping("key.smp.inspect", com.mojang.blaze3d.platform.InputConstants.KEY_I, cat),
					SmpGuns.keyFireMode = new KeyMapping("key.smp.firemode", com.mojang.blaze3d.platform.InputConstants.KEY_G, cat),
					SmpGuns.keyZoom = new KeyMapping("key.smp.zoom", com.mojang.blaze3d.platform.InputConstants.KEY_Z, cat)};
			Options.webExtraKeys = SmpCarInput.keys(Options.webExtraKeys, cat);   // cars: horn, headlights
		} catch (Throwable t) {
			System.out.println("[smp] hud keys: " + t);
		}
		try {
			String text = net.minecraft.client.OptionsStorage.read(optionsFile);
			if (text != null && !text.contains("key_key.zoom:")) {
				net.minecraft.client.OptionsStorage.write(optionsFile, text + (text.endsWith("\n") || text.isEmpty() ? "" : "\n")
					+ "key_key.zoom:key.keyboard.c\n");
			}
		} catch (Throwable t) {
			System.out.println("[smp] zoom key: " + t);
		}
		load();
	}

	/** Driving on a track, the server says (SmpQolNet HUD): the minimap would cover the windscreen. Its switch, its key
	 *  and the world map stay as they are; out of the car, or on a server without racing, it is back whatever was said
	 *  last. A server whose map says nothing (Brawl: redstone rooms and a void) has none at all: F_NO_MAP. */
	static boolean driving;

	static boolean minimapShown() {
		net.minecraft.client.player.LocalPlayer p = Minecraft.getInstance().player;
		return minimap && !SmpQolNet.has(SmpQolNet.F_NO_MAP) && !(driving && SmpQolNet.has(SmpQolNet.F_HUD) && p != null && p.isPassenger());
	}

	public static void install() {
		Hud.webHudExtra = SmpHud::draw;
		Hud.webBossBars = SmpLookAt::bossBar;
		Hud.webBossDown = SmpTouch::bossDown;
		Hud.webSidebar = SmpHud::sidebarBottom;
		Hud.webSidebarRows = SmpHud::sidebarRows;
		Hud.webOverlay = SmpActionBar::place;
		net.minecraft.client.gui.Gui.webScreenOver = SmpActionBar::overChat;
		// right of other players' name tags: first what they're busy with (it stays for a while), then the voice mic (it
		// comes and goes with every word: last, so it never pushes the icon sideways); above the tag: what they're typing
		SmpNameMarks.register(SmpActivity::mark);
		SmpVoiceTags.install();
		SmpTyping.install();
		// a fight at arm's length (Brawl): the name of whoever you hit would cover half the screen
		net.minecraft.client.renderer.SubmitNodeCollection.webNearNames = () -> SmpQolNet.has(SmpQolNet.F_NEAR_NAMES);
		SmpPictures.install();
		Hud.webCrosshair = SmpGunFx::crosshair;   // guns: blooming crosshair, none while aiming
		Hud.webFoodOverlay = (g, p, y, x) -> food && SmpFood.draw(g, p, y, x);
		// every frame only while waypoint markers are on screen (they follow the camera); the minimap is fine per tick
		Hud.webHudAlwaysRebuild = () -> waypoints && SmpWaypoints.anyShown() || SmpSchematics.arrow(Minecraft.getInstance()) != null;
		Hud.webHudFingerprintExtra = () -> (lookAt ? SmpLookAt.hash() : 0L) ^ SmpGunFx.hash() ^ SmpVoiceHud.hash() ^ SmpSignal.hash() ^ SmpClick.hash()
			^ (SmpPickupFeed.version * 0x9E3779B97F4A7C15L) ^ (SmpPings.version * 0xC2B2AE3D27D4EB4FL) ^ (SmpShopMarkers.version * 0x165667B19E3779F9L)
			^ (SmpFriends.version * 0x27D4EB2F165667C5L) ^ (minimapShown() ? 0L : 0x632BE59BD9B4E019L) ^ (SmpReel.version * 0x85EBCA77C2B2AE63L)
			^ (SmpLive.hash() * 0xFF51AFD7ED558CCDL);
		// after the chat: the finale's static over the whole picture, then your own voice badge + radio label (bottom left)
		Hud.webHudLate = g -> SmpSignal.draw(g) | SmpVoiceHud.draw(g) | SmpLive.draw(g);
	}

	private static int sideTop, sideBottom, sideLeft, sideScale, sideTick = -99;
	static final float SIDE_SMALLEST = 0.7F;       // smaller than this nobody reads it on a phone
	private static String sideRows = "[]";

	/** The room a phone has for the sidebar: from under one boss bar (its text and line end 17 down) to the buttons. */
	private static int[] sideRoom(final int left, final int w, final int h) {
		int buttons = SmpTouch.buttonsTop(left, w);
		return buttons > h / 4 ? new int[] {SmpTouch.bossDown(w) + 19, buttons - 2} : null;   // (a menu's own buttons sit at the top)
	}

	/** The rows to show: all of them, or on a phone as many as fit at the smallest size. The race server ranks its rows
	 *  ("row:7" as the team's name, RaceHud.Row): the highest go first, 0 never. Others lose the lower ones, and a last
	 *  row says how many. */
	private static java.util.List<net.minecraft.world.scores.PlayerScoreEntry> sidebarRows(final net.minecraft.world.scores.Scoreboard board,
			final java.util.List<net.minecraft.world.scores.PlayerScoreEntry> rows) {
		Minecraft mc = Minecraft.getInstance();
		int w = mc.getWindow().getGuiScaledWidth();
		int[] room = sideRoom(w / 2, w, mc.getWindow().getGuiScaledHeight());
		int fit = room == null ? 15 : Math.max(3, (int) (((room[1] - room[0]) / SIDE_SMALLEST - 10) / 9));
		java.util.List<net.minecraft.world.scores.PlayerScoreEntry> out = new java.util.ArrayList<>(rows);
		if (rows.size() > fit) {
			java.util.List<Integer> ranks = new java.util.ArrayList<>();
			for (net.minecraft.world.scores.PlayerScoreEntry e : rows) {
				net.minecraft.world.scores.PlayerTeam team = board.getPlayersTeam(e.owner());
				String name = team == null ? "" : team.getDisplayName().getString();
				ranks.add(name.matches("row:\\d{1,4}") ? Integer.parseInt(name.substring(4)) : -1);
			}
			if (ranks.contains(-1)) {
				int more = rows.size() - (fit - 1);
				out = new java.util.ArrayList<>(rows.subList(0, fit - 1));
				out.add(new net.minecraft.world.scores.PlayerScoreEntry("", 0, net.minecraft.network.chat.Component.literal("+" + more + " more")
					.withStyle(net.minecraft.ChatFormatting.GRAY), net.minecraft.network.chat.numbers.BlankFormat.INSTANCE));
			} else {
				while (out.size() > fit) {
					int worst = ranks.lastIndexOf(java.util.Collections.max(ranks));
					if (ranks.get(worst) == 0) {
						break;
					}
					ranks.remove(worst);
					out.remove(worst);
				}
			}
		}
		StringBuilder b = new StringBuilder("[");
		for (net.minecraft.world.scores.PlayerScoreEntry e : out) {
			b.append(b.length() > 1 ? "," : "").append(json(net.minecraft.world.scores.PlayerTeam.formatNameForTeam(board.getPlayersTeam(e.owner()), e.ownerName()).getString()));
		}
		sideRows = b.append(']').toString();
		return out;
	}

	/** The sidebar's lower edge (vanilla's wish, its rows): the whole of it below the minimap and its coordinates. On a
	 *  phone it lies between the boss bar and the round buttons, and rows that don't fit there make it smaller. */
	private static int sidebarBottom(final GuiGraphicsExtractor g, final int left, final int bottom, final int rows) {
		int w = g.guiWidth(), high = rows * 9 + 10;
		int b = minimapShown() ? Math.max(bottom, mapSlot().y1() + high) : bottom;
		int[] room = sideRoom(left, w, g.guiHeight());
		float scale = 1;
		if (room != null) {
			int from = room[0], to = room[1];
			scale = Math.clamp((to - from) / (float) high, SIDE_SMALLEST, 1);
			b = Math.min(to, Math.max(b, from + high));
			g.pose().translate(w * (1 - scale), b * (1 - scale));
			g.pose().scale(scale, scale);
		}
		sideTop = Math.round(b - high * scale);
		sideTick = Minecraft.getInstance().gui.hud.getGuiTicks();
		sideScale = Math.round(scale * 100);
		sideBottom = b;
		sideLeft = Math.round(w - (w - left) * scale);
		return b;
	}

	/** The sidebar drawn a moment ago: left, top, bottom; null without one. */
	static int[] sidebar() {
		return Math.abs(Minecraft.getInstance().gui.hud.getGuiTicks() - sideTick) <= 2 ? new int[] {sideLeft, sideTop, sideBottom} : null;
	}

	private static SmpHudKit.Rect mapSlot() {
		com.mojang.blaze3d.platform.Window w = Minecraft.getInstance().getWindow();
		return SmpHudKit.slot(SmpHudKit.Slot.MAP, w.getGuiScaledWidth(), w.getGuiScaledHeight());
	}

	/** The most the minimap may measure so that a sidebar fits between it and a car's gauges (small GUIs; on phones
	 *  the gauges are at the top left, out of the way). */
	static int minimapRoom(final int w, final int h) {
		Minecraft mc = Minecraft.getInstance();
		net.minecraft.world.scores.Objective side = mc.level == null || mc.player == null || !mc.player.isPassenger() ? null
			: mc.level.getScoreboard().getDisplayObjective(net.minecraft.world.scores.DisplaySlot.SIDEBAR);
		if (side == null) {
			return h;
		}
		int rows = Math.min(15, mc.level.getScoreboard().listPlayerScores(side).size());
		SmpHudKit.Rect car = SmpHudKit.slot(SmpHudKit.Slot.CAR, w, h);
		return (car.x0() > w / 2 ? car.y0() : h) - 2 - (rows * 9 + 10) - 14 - 4 - effectRows(mc);
	}

	static boolean draw(final GuiGraphicsExtractor g) {
		boolean moving = false;
		try {
			if (minimapShown()) {
				moving |= SmpMinimap.draw(g);
			} else if (driving || SmpQolNet.has(SmpQolNet.F_NO_MAP)) {
				SmpMinimap.shown = false;
			}
			if (waypoints) {
				moving |= SmpWaypoints.draw(g);
			}
			moving |= SmpGunFx.hud(g);              // guns: hitmarker + ammo
			moving |= SmpGunFx.hurtArc(g);          // guns: where that shot came from
			moving |= SmpGunFx.flashOverlay(g);     // a flashbang's white-out
			moving |= SmpCarRiders.trunkDark(g);    // cars: lying in a closed trunk
			moving |= SmpCarHud.draw(g);            // cars: speed, gear, revs, fuel
			moving |= SmpDriftHud.draw(g);          // drift maps: the angle, the points, the combo
			moving |= SmpSchematics.drawArrow(g);   // the way to the next missing block of a placed schematic (COVL-15)
			if (lookAt) {
				SmpLookAt.draw(g);                // its content is in the fingerprint (webHudFingerprintExtra): no per-tick rebuild
			}
			if (pickups) {
				moving |= SmpPickupFeed.draw(g);  // QoL batch 4 #11: every frame only while lines show (they fade)
			}
			SmpClick.draw(g);                     // "click to play" while the browser holds the mouse back
			moving |= SmpReel.draw(g);            // the lucky block reel (every frame only while one shows)
			moving |= SmpPings.draw(g);           // QoL batch 4 #14: pinged spots (follow the camera while shown)
		} catch (Throwable t) {
			System.out.println("[smp] hud: " + t);
		}
		return moving;
	}

	/** Every frame (SmpLock.frame). */
	private static boolean hadLevel;

	/** Vanilla focuses the clicked widget after its handler ran: when that handler rebuilt the screen, the focus is a
	 *  removed button that Enter / Space would press again (review COVL-9). Cleared once the click is done. */
	static void unfocusLater(final net.minecraft.client.gui.screens.Screen s) {
		Minecraft.getInstance().execute(() -> {
			if (s.getFocused() != null && !s.children().contains(s.getFocused())) {
				s.setFocused(null);
			}
		});
	}

	/** The key a binding is on now, for hints (rebinding in Controls changes it; review CMAP-16). */
	static String keyName(final KeyMapping k) {
		try {
			return k == null ? "?" : k.getTranslatedKeyMessage().getString();
		} catch (Throwable t) {
			return "?";
		}
	}

	public static void frame() {
		String cmd = takeCommand();
		if (cmd != null) {
			command(cmd);
		}
		Minecraft mc = Minecraft.getInstance();
		SmpOptions.frame(mc);                 // Improved Transparency / secure chat: a key or a preset can flip them
		SmpGallery.reportOrphan();
		SmpGallery.checkRequest();
		if (mc.level == null || mc.player == null) {
			if (hadLevel) {                                          // left the world: keep the last seconds of the map
				hadLevel = false;
				SmpWorldMap.save();
				SmpTv.gone();
			}
			return;
		}
		hadLevel = true;
		SmpSignal.frame(mc);
		SmpClick.frame(mc);
		if (mc.gui.screen() == null && keyWaypoint != null) {
			while (keyWaypoint.consumeClick()) {
				SmpWaypoints.addHere(null);
			}
			while (keyScreen.consumeClick()) {
				mc.gui.setScreen(new SmpHudScreen(null));
			}
			while (keyMinimap.consumeClick()) {
				minimap = !minimap;
				save();
			}
			while (keyWorldMap.consumeClick()) {
				mc.gui.setScreen(new SmpMapScreen(null));
			}
		}
		SmpWaypoints.frame(mc);
		SmpPings.frame(mc);
		SmpTyping.frame(mc);                  // (first: it knows whether the chat line is a command)
		SmpActivity.frame(mc);
		SmpLive.frame(mc);
		SmpPictures.frame(mc);
		SmpTvNet.frame(mc);
		SmpTv.frame(mc);
		SmpReel.frame(mc);
		SmpWorldMap.frame(mc);
		if (minimap) {
			SmpMinimap.frame(mc);
		}
		if (watchFrames >= 0) {                                       // (both maps change only in their frame(): none is missed)
			watchFrames++;
			WATCH_MAP.add(SmpWorldMap.get(watchX, watchZ));
			WATCH_MINI.add(SmpMinimap.at(watchX, watchZ));
		}
		if (lookAt) {
			SmpLookAt.frame(mc);
		}
		if (++frames % 15 == 0) {
			publish();
		}
	}

	static void command(final String cmd) {
		String[] a = cmd.trim().split("\\s+", 2);
		switch (a[0]) {
			case "waypoint" -> SmpWaypoints.addHere(a.length > 1 ? a[1] : null);
			case "delete" -> SmpWaypoints.delete(SmpWaypoints.list().get(Integer.parseInt(a[1].trim())));
			case "minimap" -> minimap = a.length < 2 || !a[1].equals("off");
			case "waypoints" -> waypoints = a.length < 2 || !a[1].equals("off");
			case "lookat" -> lookAt = a.length < 2 || !a[1].equals("off");
			case "food" -> food = a.length < 2 || !a[1].equals("off");
			case "carArms" -> carArms = a.length < 2 || !a[1].equals("off");
			case "pickups" -> pickups = a.length < 2 || !a[1].equals("off");
			case "friends" -> Minecraft.getInstance().gui.setScreen(new SmpFriendsScreen(null));   // the phone's "…" menu
			case "tv" -> SmpTv.command(a.length > 1 ? a[1].trim() : "");
			case "calm" -> Minecraft.getInstance().options.hideLightningFlash().set(a.length > 1 && a[1].trim().equals("on"));   // tests
			case "reel" -> {
				SmpReel.on = a.length < 2 || !a[1].equals("off");
				SmpReel.tellServer();
			}
			case "typing" -> SmpTyping.setMode(Math.max(0, java.util.Arrays.asList(SmpTyping.MODES).indexOf(a[1].trim())));
			case "live" -> SmpLive.setMode(Math.max(0, java.util.Arrays.asList(SmpLive.MODES).indexOf(a[1].trim())));
			case "screen" -> Minecraft.getInstance().gui.setScreen(new SmpHudScreen(null));
			case "worldmap" -> Minecraft.getInstance().gui.setScreen(a.length > 1 && a[1].equals("off") ? null : new SmpMapScreen(null));
			case "probe" -> {                                            // tests: "probe x z" = the map's pixel for that column
				String[] v = a[1].trim().split("\\s+");
				probe = SmpMinimap.at(Integer.parseInt(v[0]), Integer.parseInt(v[1]));
			}
			case "watchcol" -> {                                         // tests: everything both maps show at x z from now on
				String[] v = a[1].trim().split("\\s+");
				watchX = Integer.parseInt(v[0]);
				watchZ = Integer.parseInt(v[1]);
				watchFrames = 0;
				WATCH_MAP.clear();
				WATCH_MINI.clear();
			}
			case "wp-share" -> SmpWaypoints.share(SmpWaypoints.list().get(Integer.parseInt(a[1].trim())));
			case "wp-range" -> SmpWaypoints.nextRange(SmpWaypoints.list().get(Integer.parseInt(a[1].trim())));
			case "wp-add-shared" -> SmpWaypoints.addShared(SmpWaypoints.shared().get(Integer.parseInt(a[1].trim())));
			case "map-forget" -> probe = SmpWorldMap.forget(Minecraft.getInstance(), a.length > 1 && a[1].trim().equals("all"));
			case "map-size" -> SmpWorldMap.measure();
			case "options" -> {                                          // tests + screenshots: one options screen
				Minecraft mc = Minecraft.getInstance();
				net.minecraft.client.Options o = mc.options;
				String which = a.length > 1 ? a[1].trim() : "";
				mc.gui.setScreen(switch (which) {
					case "sound" -> new net.minecraft.client.gui.screens.options.SoundOptionsScreen(null, o);
					case "chat" -> new net.minecraft.client.gui.screens.options.ChatOptionsScreen(null, o);
					case "accessibility" -> new net.minecraft.client.gui.screens.options.AccessibilityOptionsScreen(null, o);
					case "skin" -> new net.minecraft.client.gui.screens.options.SkinCustomizationScreen(null, o);
					case "mouse" -> new net.minecraft.client.gui.screens.options.MouseSettingsScreen(null, o);
					case "controls" -> new net.minecraft.client.gui.screens.options.controls.ControlsScreen(null, o);
					case "smp" -> new SmpVoiceScreen.Hub(null);
					case "video" -> new net.minecraft.client.gui.screens.options.VideoSettingsScreen(null, mc, o);
					default -> null;
				});
			}
			case "guiscale" -> {                                         // tests + screenshots: Options › Video › GUI Scale
				Minecraft mc = Minecraft.getInstance();
				mc.options.guiScale().set(Integer.parseInt(a[1].trim()));
				mc.resizeGui();
			}
			case "video" -> Minecraft.getInstance().gui.setScreen(new net.minecraft.client.gui.screens.options.VideoSettingsScreen(
				null, Minecraft.getInstance(), Minecraft.getInstance().options));   // tests: a long list to scroll
			case "mapprobe" -> {                                         // tests: the world map's colour for that column (0: unseen)
				String[] v = a[1].trim().split("\\s+");
				int p = SmpWorldMap.get(Integer.parseInt(v[0]), Integer.parseInt(v[1]));
				probe = p < 4 ? 0 : net.minecraft.world.level.material.MapColor.getColorFromPackedId(p);
			}
			default -> {
			}
		}
		save();
	}

	// ------------------------------------------------------------------ settings (this browser)
	static void load() {
		try {
			String s = lsGet("smp.hud");
			if (s == null) {
				minimap = !coarsePointer();                                // phones: the touch top bar lives up there
				return;
			}
			JsonObject o = JsonParser.parseString(s).getAsJsonObject();
			minimap = !o.has("minimap") || o.get("minimap").getAsBoolean();
			waypoints = !o.has("waypoints") || o.get("waypoints").getAsBoolean();
			lookAt = !o.has("lookat") || o.get("lookat").getAsBoolean();
			food = !o.has("food") || o.get("food").getAsBoolean();
			carArms = !o.has("carArms") || o.get("carArms").getAsBoolean();
			carShake = !o.has("carShake") || o.get("carShake").getAsBoolean();
			pickups = !o.has("pickups") || o.get("pickups").getAsBoolean();
			SmpLive.mode = o.has("live") ? Math.max(0, java.util.Arrays.asList(SmpLive.MODES).indexOf(o.get("live").getAsString())) : 0;
			SmpTyping.mode = o.has("typing") ? Math.max(0, java.util.Arrays.asList(SmpTyping.MODES).indexOf(o.get("typing").getAsString())) : 0;
			SmpReel.on = !o.has("reel") || o.get("reel").getAsBoolean();
			size = o.has("size") ? Math.max(48, Math.min(128, o.get("size").getAsInt())) : 64;
		} catch (Throwable ignored) {
		}
	}

	static void save() {
		lsSet("smp.hud", "{\"minimap\":" + minimap + ",\"waypoints\":" + waypoints + ",\"lookat\":" + lookAt + ",\"food\":" + food
			+ ",\"pickups\":" + pickups + ",\"carArms\":" + carArms + ",\"carShake\":" + carShake + ",\"reel\":" + SmpReel.on + ",\"live\":\"" + SmpLive.MODES[SmpLive.mode] + "\",\"typing\":\"" + SmpTyping.MODES[SmpTyping.mode] + "\",\"size\":" + size + "}");
	}

	/** Tests: how far the open screen's list is scrolled (-1 = no list). */
	private static double listScroll(final Minecraft mc) {
		if (mc.gui.screen() == null) {
			return -1;
		}
		for (Object c : mc.gui.screen().children()) {
			if (c instanceof net.minecraft.client.gui.components.AbstractScrollArea a) {
				return a.scrollAmount();
			}
		}
		return -1;
	}

	/** Tests: the open screen's widget captions, lists included (e.g. no exclusive-fullscreen slider in Video Settings). */
	/** Tests: the open screen's widget captions, lists included (e.g. no exclusive-fullscreen slider in Video Settings). */
	private static String labels(final Minecraft mc) {
		if (mc.gui.screen() == null) {
			return "[]";
		}
		StringBuilder b = new StringBuilder("[");
		labels(mc.gui.screen().children(), b, 0);
		return b.append(']').toString();
	}

	private static void labels(final java.util.List<? extends net.minecraft.client.gui.components.events.GuiEventListener> kids,
			final StringBuilder b, final int depth) {
		for (net.minecraft.client.gui.components.events.GuiEventListener c : kids) {
			if (c instanceof net.minecraft.client.gui.components.AbstractWidget w) {
				b.append(b.length() > 1 ? "," : "").append(json(w.getMessage().getString()));
			}
			if (depth < 4 && c instanceof net.minecraft.client.gui.components.events.ContainerEventHandler h) {
				labels(h.children(), b, depth + 1);
			}
		}
	}

	/** Tests: every widget of the open screen with its rect in GUI pixels ({label,x,y,w,h}), lists included. A list's
	 *  rows that were never scrolled into view keep stale positions: only rows on screen are placed. */
	private static String widgets(final Minecraft mc) {
		StringBuilder b = new StringBuilder("[");
		if (mc.gui.screen() != null) {
			widgets(mc.gui.screen().children(), b, 0);
		}
		return b.append(']').toString();
	}

	private static void widgets(final java.util.List<? extends net.minecraft.client.gui.components.events.GuiEventListener> kids,
			final StringBuilder b, final int depth) {
		for (net.minecraft.client.gui.components.events.GuiEventListener c : kids) {
			if (c instanceof net.minecraft.client.gui.components.AbstractWidget w) {
				b.append(b.length() > 1 ? "," : "").append("{\"label\":").append(json(w.getMessage().getString()))
					.append(",\"x\":").append(w.getX()).append(",\"y\":").append(w.getY()).append(",\"w\":").append(w.getWidth())
					.append(",\"h\":").append(w.getHeight()).append('}');
			}
			if (depth < 4 && c instanceof net.minecraft.client.gui.components.events.ContainerEventHandler h) {
				widgets(h.children(), b, depth + 1);
			}
		}
	}

	/** Tests: an options list row by row, each row its widgets' widths (a lone half-width button = a gap). */
	private static String rows(final Minecraft mc) {
		StringBuilder b = new StringBuilder("[");
		if (mc.gui.screen() != null) {
			for (net.minecraft.client.gui.components.events.GuiEventListener c : mc.gui.screen().children()) {
				if (c instanceof net.minecraft.client.gui.components.OptionsList list) {
					for (net.minecraft.client.gui.components.events.GuiEventListener e : list.children()) {
						if (!(e instanceof net.minecraft.client.gui.components.events.ContainerEventHandler row)) {
							continue;
						}
						b.append(b.length() > 1 ? "," : "").append('[');
						int n = 0;
						for (net.minecraft.client.gui.components.events.GuiEventListener k : row.children()) {
							if (k instanceof net.minecraft.client.gui.components.AbstractWidget w
								&& !(k instanceof net.minecraft.client.gui.components.AbstractStringWidget)) {   // not section headers
								b.append(n++ > 0 ? "," : "").append(w.getWidth());
							}
						}
						b.append(']');
					}
				}
			}
		}
		return b.append(']').toString();
	}

	private static boolean debugShown(final Minecraft mc) {
		try {
			return mc.getDebugOverlay().showDebugScreen();
		} catch (Throwable t) {
			return false;
		}
	}

	private static int watchX, watchZ, watchFrames = -1;                // (-1: not watching)
	private static final java.util.Set<Integer> WATCH_MAP = new java.util.TreeSet<>(), WATCH_MINI = new java.util.TreeSet<>();

	private static void publish() {
		Minecraft mc = Minecraft.getInstance();
		String zoom = mc.options.keyZoom.saveString();
		String map = mc.gui.screen() instanceof SmpMapScreen m ? m.state() : "{\"open\":false}";
		publishState("{\"minimap\":" + SmpMinimap.state() + ",\"worldmap\":" + SmpWorldMap.state() + ",\"mapscreen\":" + map
			+ ",\"waypoints\":" + SmpWaypoints.state() + ",\"shared\":" + SmpWaypoints.sharedState() + ",\"lookat\":" + SmpLookAt.state()
			+ ",\"screen\":[" + mc.getWindow().getGuiScaledWidth() + "," + mc.getWindow().getGuiScaledHeight() + "," + SmpTouch.bossDown(mc.getWindow().getGuiScaledWidth()) + "]"
			+ ",\"side\":[" + sideTop + "," + sideBottom + "," + mapSlot().y1() + "," + SmpHudKit.slot(SmpHudKit.Slot.CAR, mc.getWindow().getGuiScaledWidth(), mc.getWindow().getGuiScaledHeight()).y0() + "," + sideLeft + "]"
			+ ",\"sideRows\":" + sideRows + ",\"sideScale\":" + sideScale
			+ ",\"overlay\":" + SmpActionBar.drawn
			+ ",\"food\":" + SmpFood.state() + ",\"probe\":" + probe + ",\"watch\":{\"frames\":" + watchFrames + ",\"map\":" + WATCH_MAP + ",\"minimap\":" + WATCH_MINI + "}" + ",\"zoomKey\":\"" + zoom + "\",\"settings\":{\"minimap\":" + minimap + ",\"waypoints\":" + waypoints
			+ ",\"lookat\":" + lookAt + ",\"food\":" + food + ",\"pickups\":" + pickups + ",\"carArms\":" + carArms + "},\"pickupFeed\":" + SmpPickupFeed.state() + ",\"feed\":" + SmpPickupFeed.box + ",\"pings\":" + SmpPings.state() + ",\"shopMarkers\":" + SmpShopMarkers.state() + ",\"activity\":" + SmpActivity.state() + ",\"friends\":" + SmpFriends.state()
			+ ",\"reel\":" + SmpReel.state() + ",\"live\":" + SmpLive.state() + ",\"typing\":" + SmpTyping.state() + ",\"pictures\":" + SmpPictures.state() + ",\"tv\":" + SmpTvNet.state()
			+ ",\"debug\":" + debugShown(mc) + ",\"scroll\":" + listScroll(mc) + ",\"labels\":" + labels(mc) + ",\"rows\":" + rows(mc) + ",\"widgets\":" + widgets(mc) + "}");
	}

	static String json(final String s) {
		StringBuilder b = new StringBuilder("\"");
		for (int i = 0; i < s.length(); i++) {
			char c = s.charAt(i);
			if (c == '"' || c == '\\') {
				b.append('\\').append(c);
			} else if (c >= 0x20) {
				b.append(c);
			}
		}
		return b.append('"').toString();
	}

	@JSBody(params = "k", script = "try { return window.localStorage.getItem(k); } catch (e) { return null; }")
	static native String lsGet(String k);

	@JSBody(params = {"k", "v"}, script = "try { window.localStorage.setItem(k, v); } catch (e) {}")
	static native void lsSet(String k, String v);

	@JSBody(script = "try { return window.matchMedia('(pointer: coarse)').matches; } catch (e) { return false; }")
	private static native boolean coarsePointer();

	@JSBody(script = "var c = window.__smpHudCmd; window.__smpHudCmd = null; return typeof c === 'string' ? c : null;")
	private static native String takeCommand();

	@JSBody(params = "s", script = "window.__smpHud = s;")
	private static native void publishState(String s);

	/** (Here, not in SmpMinimap: the minimap source must never touch mobs or entities; test_configs ESP check.)
	 *  Vanilla draws status-effect icons top-right: good ones at y 1, bad ones at y 27 (24 tall). The map goes below. */
	static int effectRows(final Minecraft mc) {
		boolean good = false, bad = false;
		for (net.minecraft.world.effect.MobEffectInstance e : mc.player.getActiveEffects()) {
			if (!e.showIcon()) {
				continue;
			}
			if (e.getEffect().value().isBeneficial()) {
				good = true;
			} else {
				bad = true;
			}
		}
		return bad ? 51 : good ? 25 : 0;
	}
}
