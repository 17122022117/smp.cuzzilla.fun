// SMP: touch controls, game side (smp overlay, not upstream; docs/TOUCH-GAMEPAD-PLAN.md phase 3). The page side is
// client/smp-touch.js (window.__smpTouch); this reads it once per frame from SmpLock.frame().

package net.minecraft.client.web.smp;

import java.util.HashSet;
import java.util.Set;
import net.minecraft.client.KeyMapping;
import net.minecraft.client.Minecraft;
import net.minecraft.client.Options;
import net.minecraft.client.SmpKeys;
import net.minecraft.client.gui.screens.Screen;
import org.teavm.jso.JSBody;
import org.teavm.jso.typedarrays.Float32Array;

/**
 * In the world the touch state drives vanilla's own key bindings (rebinds and every vanilla rule keep working) and
 * turns the camera; one-off actions come as events. In menus the events are taps / long-presses / drags at a
 * position, sent as real SDL mouse events through SDLBrowser.smpInput, so every screen works unchanged.
 */
public final class SmpTouch {
	private static final SmpCombat.Repeat attackRepeat = new SmpCombat.Repeat();

	private SmpTouch() {
	}

	static final double MOVE = 0.35;           // joystick deflection that counts as a direction
	static final double DEG_PER_PX = 0.32;     // camera degrees per CSS px of finger drag (look speed 100%)

	private static final Set<KeyMapping> ours = new HashSet<>();
	private static boolean lastPlaying, lastContainer, held;
	private static String lastFlags = "";
	private static double lastF;
	private static int keyUp = -1;             // a tapped key's release, next frame
	private static int shiftStage;             // shift-click over frames: 1 Shift down → click, 2 → release
	private static String shiftXY;
	private static int ctrlStage;              // drop the whole stack: Ctrl + drop, Ctrl held across a tick
	private static long ctrlUntil;

	/** The page's row of top buttons while it shows, in GUI px: left edge * 10000 + bottom edge; -1 = none. */
	@JSBody(params = "guiWidth", script = "var root = document.getElementById('smp-touch'), c = document.getElementById('game_frame');"
		+ "var bar = root && c && root.classList.contains('st-on') ? root.querySelector('.st-top') : null;"
		+ "if (!bar) { return -1; }"
		+ "var r = bar.getBoundingClientRect(), g = c.getBoundingClientRect();"
		+ "if (r.height < 1 || g.width < 1 || getComputedStyle(bar).visibility === 'hidden') { return -1; }"
		+ "var k = guiWidth / g.width;"
		+ "return Math.max(0, Math.floor((r.left - g.left) * k)) * 10000 + Math.max(0, Math.ceil((r.bottom - g.top) * k));")
	static native int topBar(int guiWidth);

	/** The boss bars start under that row (Hud.webBossDown): how far down, GUI px. */
	static int bossDown(final int guiWidth) {
		int bar = topBar(guiWidth);
		return bar < 0 ? 0 : bar % 10000;
	}

	/** The upper edge of the round buttons and pedals that lie right of `left` (the top row aside), GUI px; -1 = none. */
	@JSBody(params = { "left", "guiWidth" }, script = "var c = document.getElementById('game_frame'), top = -1;"
		+ "if (!c) { return -1; }"
		+ "var g = c.getBoundingClientRect(), k = guiWidth / g.width;"
		+ "if (g.width < 1) { return -1; }"
		+ "document.querySelectorAll('#smp-touch.st-on > .st-b').forEach(function (b) {"
		+ "  var r = b.getBoundingClientRect(), y = Math.floor((r.top - g.top) * k);"
		+ "  if (r.width >= 1 && (r.right - g.left) * k > left && (top < 0 || y < top)) { top = y; } });"
		+ "return top;")
	static native int buttonsTop(int left, int guiWidth);

	/** The room between the round buttons and pedals at the heights y0 to y1, GUI px, as left * 1e8 + right * 1e4 + the
	 *  upper edge of those in the way (0 = none: left 0, right the GUI's width). */
	@JSBody(params = { "y0", "y1", "guiWidth" }, script = "var c = document.getElementById('game_frame'), left = 0, right = guiWidth, top = 0;"
		+ "var g = c && c.getBoundingClientRect(), k = c && g.width >= 1 ? guiWidth / g.width : 0;"
		+ "if (k) { document.querySelectorAll('#smp-touch.st-on > .st-b').forEach(function (b) {"
		+ "  var r = b.getBoundingClientRect(), a = (r.left - g.left) * k, z = (r.right - g.left) * k, t = (r.top - g.top) * k;"
		+ "  if (r.width < 1 || t >= y1 || (r.bottom - g.top) * k <= y0) { return; }"
		+ "  if (a + z > guiWidth) { right = Math.min(right, Math.floor(a)); } else { left = Math.max(left, Math.ceil(z)); }"
		+ "  t = Math.max(1, Math.floor(t)); top = top ? Math.min(top, t) : t; }); }"
		+ "right = Math.max(left + 1, right);"
		+ "return left * 1e8 + right * 1e4 + top;")
	static native double buttonsBeside(int y0, int y1, int guiWidth);

	/** The bottom of that row this frame, GUI px (-1: no touch buttons), and the screen's notch on the left. */
	static int barBottom = -1, notchLeft;

	@JSBody(params = "guiWidth", script = "var c = document.getElementById('game_frame'), p = document.getElementById('smp-notch');"
		+ "if (!p) { p = document.createElement('div'); p.id = 'smp-notch';"
		+ " p.style.cssText = 'position:fixed;left:0;top:0;height:0;width:env(safe-area-inset-left);visibility:hidden;pointer-events:none';"
		+ " document.body.appendChild(p); }"
		+ "var g = c ? c.getBoundingClientRect() : null;"
		+ "return !g || g.width < 1 ? 0 : Math.max(0, Math.ceil((p.getBoundingClientRect().width - g.left) * guiWidth / g.width));")
	private static native int notch(int guiWidth);

	/** The right edge of the menus' keyboard button (bottom left) in GUI px; 0 = no such button on this screen. */
	@JSBody(params = "guiWidth", script = "var b = document.querySelector('#smp-touch.st-on .tc-kb'), c = document.getElementById('game_frame');"
		+ "if (!b || !c) { return 0; }"
		+ "var r = b.getBoundingClientRect(), g = c.getBoundingClientRect();"
		+ "return r.width < 1 || g.width < 1 ? 0 : Math.max(0, Math.ceil((r.right - g.left) * guiWidth / g.width));")
	static native int keyboardButton(int guiWidth);

	/** The menus' "back" button (top left) in GUI px: right edge * 10000 + lower edge; 0 = no such button on this screen. */
	static int backButton(final int guiWidth) {
		return present() ? back(guiWidth) : 0;
	}

	@JSBody(params = "guiWidth", script = "var b = document.querySelector('#smp-touch.st-on .st-back'), c = document.getElementById('game_frame');"
		+ "if (!b || !c) { return 0; }"
		+ "var r = b.getBoundingClientRect(), g = c.getBoundingClientRect();"
		+ "if (r.width < 1 || g.width < 1) { return 0; }"
		+ "var k = guiWidth / g.width;"
		+ "return Math.max(0, Math.ceil((r.right - g.left) * k)) * 10000 + Math.max(0, Math.ceil((r.bottom - g.top) * k));")
	private static native int back(int guiWidth);

	/** CSS px per GUI px, as of this frame. */
	static double cssPerGui() {
		return lastF > 0 ? lastF : 1;
	}

	private static long rightAt;                       // when a menu long-press last sent a right click

	/** The right click being handled came from a touch long-press (the world map asks twice then: review CMAP-17). */
	static boolean rightFromTouch() {
		return System.currentTimeMillis() - rightAt < 500;
	}

	private static String sugFor;                      // the chat text the published suggestions belong to

	/**
	 * Command suggestions for touch players (owner 2026-12-13: the iOS keyboard covers the game's list at the bottom).
	 * The same completions vanilla shows (the client's command tree, server-asked ones included), published to the
	 * page as window.__smpSuggest = {"t": text, "s": [[start, end, "suggestion"], ...]}; smp-touch.js draws them under
	 * the chat bar at the top and a tap applies one.
	 */
	private static void suggestions(final Minecraft mc, final Screen screen) {
		String t = net.minecraft.client.gui.screens.SmpChatAccess.text(screen);
		if (t == null || !t.startsWith("/") || mc.player == null || mc.player.connection == null) {
			if (sugFor != null) {
				sugFor = null;
				publishSuggest("");
			}
			return;
		}
		if (t.equals(sugFor)) {
			return;
		}
		sugFor = t;
		final String asked = t;
		var conn = mc.player.connection;
		String cmd = t.substring(1);
		try {
			var parse = conn.getCommands().parse(cmd, conn.getSuggestionsProvider());
			conn.getCommands().getCompletionSuggestions(parse, cmd.length()).thenAccept(sg -> {
				if (!asked.equals(sugFor)) {
					return;                                 // typed on meanwhile: a newer request follows
				}
				StringBuilder b = new StringBuilder("{\"t\":").append(jsonString(asked)).append(",\"s\":[");
				int n = 0;
				for (com.mojang.brigadier.suggestion.Suggestion x : sg.getList()) {
					if (n == 12) {
						break;
					}
					if (n++ > 0) {
						b.append(',');
					}
					b.append('[').append(x.getRange().getStart() + 1).append(',').append(x.getRange().getEnd() + 1).append(',')
						.append(jsonString(x.getText())).append(']');
				}
				publishSuggest(b.append("]}").toString());
			});
		} catch (RuntimeException e) {
			publishSuggest("");
		}
	}

	private static String jsonString(final String v) {
		StringBuilder b = new StringBuilder("\"");
		for (char c : v.toCharArray()) {
			if (c == '"' || c == '\\') {
				b.append('\\').append(c);
			} else if (c < 0x20) {
				String h = Integer.toHexString(c);
				b.append("\\u").append("0000".substring(h.length())).append(h);
			} else {
				b.append(c);
			}
		}
		return b.append('"').toString();
	}

	private static String lastFields = "";

	/**
	 * GUI px from the top a page with a text box keeps free of its own controls on a touch screen: the bar one types in
	 * lies there (smp-guard.js § 8, 8 + 40 CSS px), and the browser gives it taps that land close beside it as well. 0 without touch.
	 */
	static int underTextBar() {
		return present() ? (int) Math.ceil(64 / (canvasWidth() / Math.max(1.0, Minecraft.getInstance().getWindow().getGuiScaledWidth()))) : 0;
	}

	/**
	 * Where the open screen's text boxes are, in CSS px from the canvas corner ("x,y,w,h;…"): iOS only opens the
	 * keyboard when a page field is focused inside the tap itself, so smp-guard.js focuses the hidden field in the
	 * touchend of a tap on one (owner 2026-12-14: the screenshot caption box didn't bring up the keyboard).
	 */
	private static String textFields(final Screen screen, final double f) {
		if (screen == null) {
			return "";
		}
		StringBuilder b = new StringBuilder();
		try {
			for (Object c : screen.children()) {
				if ((c instanceof net.minecraft.client.gui.components.EditBox
						|| c instanceof net.minecraft.client.gui.components.MultiLineEditBox)
						&& ((net.minecraft.client.gui.components.AbstractWidget) c).visible) {
					net.minecraft.client.gui.components.AbstractWidget w = (net.minecraft.client.gui.components.AbstractWidget) c;
					if (b.length() > 0) {
						b.append(';');
					}
					b.append(Math.round(w.getX() * f)).append(',').append(Math.round(w.getY() * f)).append(',')
						.append(Math.round(w.getWidth() * f)).append(',').append(Math.round(w.getHeight() * f));
				}
			}
		} catch (Throwable ignored) {
			return "";
		}
		return b.toString();
	}

	@JSBody(params = "s", script = "window.__smpFields = s;")
	private static native void publishFields(String s);

	@JSBody(params = "s", script = "window.__smpSuggest = s;")
	private static native void publishSuggest(String s);

	public static void frame() {
		if (!present()) {
			return;
		}
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.options == null || mc.gui == null) {
			return;
		}
		if (keyUp >= 0) {
			org.lwjgl.sdl.SDLBrowser.smpInput(0, keyUp, 0);
			keyUp = -1;
		}
		Screen screen = mc.gui.screen();
		suggestions(mc, screen);
		boolean playing = screen == null && mc.player != null;
		// (card menus too: a finger drags them, both ways)
		boolean container = screen instanceof SmpCardScreen || net.minecraft.client.gui.screens.inventory.SmpSlots.centers(screen) != null;
		double f = canvasWidth() / Math.max(1.0, mc.getWindow().getGuiScaledWidth());   // CSS px per GUI px
		String flags = flags(mc, screen, playing);
		if (playing != lastPlaying || container != lastContainer || Math.abs(f - lastF) > 0.01 || !flags.equals(lastFlags)) {
			mode(playing, container, f, flags);
			lastPlaying = playing;
			lastContainer = container;
			lastF = f;
			lastFlags = flags;
		}
		String fields = textFields(screen, f);
		if (!fields.equals(lastFields)) {
			publishFields(fields);
			lastFields = fields;
		}
		int gw = mc.getWindow().getGuiScaledWidth(), bar = playing ? topBar(gw) : -1;
		barBottom = bar < 0 ? -1 : bar % 10000;
		notchLeft = bar < 0 ? 0 : notch(gw);
		Float32Array s = state();
		long ms = System.nanoTime() / 1_000_000L;
		stages(mc.options, ms);
		String ev = events();
		if (!ev.isEmpty()) {
			for (String e : ev.split("\n")) {
				try {
					event(mc, e, playing, ms);
				} catch (RuntimeException bad) {
					System.out.println("[smp] touch event " + e + ": " + bad);
				}
			}
		}
		if (playing) {
			world(mc, s);
		} else {
			release();
		}
	}

	/** "chat" (chat open: complete / history buttons), "fly" (sneak button held, not toggled), "spec" (fly speed) */
	private static String flags(Minecraft mc, Screen screen, boolean playing) {
		StringBuilder b = new StringBuilder();
		if (screen instanceof net.minecraft.client.gui.screens.ChatScreen) {
			b.append("chat ");
		}
		if (screen instanceof SmpCardScreen) {
			b.append("cards ");                 // nothing to type and no stacks to move: only "back" stays
		}
		if (SmpTv.fullShows(screen)) {
			b.append("tv ");                    // its picture takes the taps itself (SmpTv.jsFull); without this word the page takes them back
		}
		if (playing && SmpReel.showing()) {
			b.append("reel ");                  // a tap on the strip skips it
		}
		if (playing && mc.player != null) {
			if (mc.player.getAbilities().flying) {
				b.append("fly ");
			}
			if (mc.player.isSpectator()) {
				b.append("spec ");
			}
			if (SmpCarInput.driving()) {
				b.append("car ");               // pedals and steering instead of the walking controls
				if (SmpCarInput.manual()) {     // the shift buttons; on the drag strip one big one
					b.append(SmpCarInput.forced() ? "man strip " : "man ");
				}
				if (SmpCarNet.eatsOrDrinks()) {
					b.append("eat ");           // food or a drink in a hand: the Use button is back (a driver may eat)
				}
			}
			if (SmpGuns.current() != null) {
				b.append("gun ");
				if (SmpGuns.aimProgress() > 0.5f) {
					b.append("ads ");
				}
			}
		}
		return b.toString().trim();
	}

	// ---------------------------------------------------------------------------------------------------- world
	private static void world(Minecraft mc, Float32Array s) {
		Options o = mc.options;
		double mx = s.get(0), my = s.get(1);
		if (s.getLength() >= 15 && SmpCarInput.driving()) {      // driving: the page shows pedals, and the stick steers
			double steer = Math.max(-1, Math.min(1, s.get(12)));
			SmpCarInput.touch(s.get(10), s.get(11), Math.signum(steer) * Math.pow(Math.abs(steer), 1.5), s.get(13) > 0.5, s.get(14) > 0.5);
			SmpCarInput.touchUp = s.getLength() >= 17 && s.get(15) > 0.5;
			SmpCarInput.touchDown = s.getLength() >= 17 && s.get(16) > 0.5;
			mx = my = 0;
		} else {
			SmpCarInput.touchGone();
		}
		hold(o.keyUp, my < -MOVE);
		hold(o.keyDown, my > MOVE);
		hold(o.keyLeft, mx < -MOVE);
		hold(o.keyRight, mx > MOVE);
		hold(o.keySprint, s.get(8) > 0.5);
		hold(o.keyJump, s.get(4) > 0.5);
		hold(o.keyShift, s.get(5) > 0.5);
		holdClick(o.keyUse, s.get(6) > 0.5);
		holdClick(o.keyAttack, s.get(7) > 0.5);
		attackRepeat.update(mc, o.keyAttack, s.get(7) > 0.5);   // 1.8 combat: hold = re-hit every 10 ticks (SmpCombat)
		hold(o.keyPlayerList, s.get(9) > 0.5);
		held = true;
		double dx = s.get(2), dy = s.get(3);
		if ((dx != 0 || dy != 0) && mc.player != null) {
			mc.player.turn(dx * DEG_PER_PX / 0.15, dy * DEG_PER_PX / 0.15);   // Entity.turn scales by 0.15
		}
	}

	/**
	 * A tap on a mob or player hits it (as on Bedrock); a tap stays "use" for what you talk to, ride, tame or feed:
	 * villagers, armor stands, non-living things (boats, item frames), tamed pets and horses, an animal holding its food,
	 * and the interaction items (name tag, lead, shears, bucket, saddle, bowl).
	 */
	static boolean tapAttacks(Minecraft mc) {
		if (mc.player == null || !(mc.hitResult instanceof net.minecraft.world.phys.EntityHitResult hit)) {
			return false;
		}
		net.minecraft.world.entity.Entity e = hit.getEntity();
		if (!(e instanceof net.minecraft.world.entity.LivingEntity)
				|| e instanceof net.minecraft.world.entity.npc.villager.AbstractVillager
				|| e instanceof net.minecraft.world.entity.decoration.ArmorStand) {
			return false;
		}
		if (e instanceof net.minecraft.world.entity.TamableAnimal t && t.isTame()
				|| e instanceof net.minecraft.world.entity.animal.equine.AbstractHorse h && h.isTamed()) {
			return false;
		}
		net.minecraft.world.item.ItemStack held = mc.player.getMainHandItem();
		if (e instanceof net.minecraft.world.entity.animal.Animal a && a.isFood(held)) {
			return false;
		}
		net.minecraft.world.item.Item i = held.getItem();
		return i != net.minecraft.world.item.Items.NAME_TAG && i != net.minecraft.world.item.Items.LEAD
				&& i != net.minecraft.world.item.Items.SHEARS && i != net.minecraft.world.item.Items.BUCKET
				&& i != net.minecraft.world.item.Items.SADDLE && i != net.minecraft.world.item.Items.BOWL;
	}

	private static void event(Minecraft mc, String e, boolean playing, long ms) {
		Options o = mc.options;
		int colon = e.indexOf(':');
		String kind = colon < 0 ? e : e.substring(0, colon), arg = colon < 0 ? "" : e.substring(colon + 1);
		switch (kind) {
			// world
			case "use" -> { if (playing && !(SmpCarInput.driving() && SmpCarInput.manual() && !SmpCarNet.eatsOrDrinks() && !SmpCarNet.holdsWheelItem())) SmpKeys.click(tapAttacks(mc) || SmpGuns.current() != null ? o.keyAttack : o.keyUse); }   // with a gun: a tap fires
			case "slot" -> { if (playing) SmpKeys.click(o.keyHotbarSlots[Math.max(0, Math.min(8, Integer.parseInt(arg)))]); }
			case "drop" -> { if (playing) SmpKeys.click(o.keyDrop); }
			case "dropstack" -> {
				if (playing && ctrlStage == 0) {
					org.lwjgl.sdl.SDLBrowser.smpInput(0, 341, 1);
					ctrlStage = 1;
				}
			}
			case "inv" -> SmpKeys.click(o.keyInventory);
			case "chat" -> SmpKeys.click(o.keyChat);
			case "pause" -> { if (playing) mc.pauseGame(false); }
			case "persp" -> SmpKeys.click(o.keyTogglePerspective);
			case "ping" -> SmpPings.request();                          // QoL batch 4 #14
			case "reelskip" -> SmpReel.skip();
			case "pick" -> SmpKeys.click(o.keyPickItem);
			case "offhand" -> SmpKeys.click(o.keySwapOffhand);
			// the capture itself (owner 2026-12-14: a synthetic F2 press did nothing on iPhones, Safari and home-screen app)
			case "shot" -> SmpGallery.request();
			case "carmenu" -> { if (playing) SmpCarNet.menu(); }
			case "carlights" -> { if (playing) SmpCarInput.toggleLights(); }
			case "aim" -> { if (playing) SmpGuns.toggleAim(); }
			case "reload" -> { if (playing) SmpGuns.reloadNow(); }
			case "f1" -> SmpKeys.click(o.keyToggleGui);
			// the debug screen only toggles from a real F3 key event, never from a binding click (owner 2026-12-14)
			case "f3" -> mc.debugEntries.toggleDebugOverlay();
			case "people" -> { if (playing) mc.gui.setScreen(new SmpVoiceScreen.People(null)); }
			// spectator fly speed: the mouse wheel's job (vanilla: wheel in spectator = flying speed)
			case "flyspeed" -> { if (playing && mc.player != null && mc.player.isSpectator()) org.lwjgl.sdl.SDLBrowser.smpInput(5, 0, Integer.parseInt(arg)); }
			// typing (the hidden field) and keys
			case "t" -> org.lwjgl.sdl.SDLBrowser.smpInput(4, Integer.parseInt(arg), 0);
			case "key" -> tap(Integer.parseInt(arg));
			// menus: positions are CSS px on the canvas
			case "click" -> { at(arg); org.lwjgl.sdl.SDLBrowser.smpInput(1, 0, 1); org.lwjgl.sdl.SDLBrowser.smpInput(1, 0, 0); }
			case "right" -> { at(arg); rightAt = System.currentTimeMillis(); org.lwjgl.sdl.SDLBrowser.smpInput(1, 1, 1); org.lwjgl.sdl.SDLBrowser.smpInput(1, 1, 0); }
			case "down" -> { at(arg); org.lwjgl.sdl.SDLBrowser.smpInput(1, 0, 1); }
			case "move" -> at(arg);
			case "up" -> { at(arg); org.lwjgl.sdl.SDLBrowser.smpInput(1, 0, 0); }
			case "shift" -> {
				if (shiftStage == 0) {
					at(arg);
					org.lwjgl.sdl.SDLBrowser.smpInput(0, 340, 1);
					shiftStage = 1;
					shiftXY = arg;
				}
			}
			case "scroll" -> org.lwjgl.sdl.SDLBrowser.smpInput(5, 0, Integer.parseInt(arg));
			default -> { }
		}
	}

	/** Multi-frame gestures: input is queued and the game reads modifiers when it handles the click / the tick. */
	private static void stages(Options o, long ms) {
		if (shiftStage == 1) {
			at(shiftXY);
			org.lwjgl.sdl.SDLBrowser.smpInput(1, 0, 1);
			org.lwjgl.sdl.SDLBrowser.smpInput(1, 0, 0);
			shiftStage = 2;
		} else if (shiftStage == 2) {
			org.lwjgl.sdl.SDLBrowser.smpInput(0, 340, 0);
			shiftStage = 0;
		}
		if (ctrlStage == 1) {
			SmpKeys.click(o.keyDrop);
			ctrlUntil = ms + 150;
			ctrlStage = 2;
		} else if (ctrlStage == 2 && ms >= ctrlUntil) {
			org.lwjgl.sdl.SDLBrowser.smpInput(0, 341, 0);
			ctrlStage = 0;
		}
	}

	private static void at(String xy) {
		int c = xy.indexOf(':');
		org.lwjgl.sdl.SDLBrowser.smpInput(2, Double.parseDouble(xy.substring(0, c)), Double.parseDouble(xy.substring(c + 1)));
	}

	private static void tap(int glfw) {
		org.lwjgl.sdl.SDLBrowser.smpInput(0, glfw, 1);
		keyUp = glfw;
	}

	/** Hold a binding while touch says so; only ever release what touch pressed (a real key stays down). */
	private static void hold(KeyMapping m, boolean down) {
		if (down) {
			m.setDown(true);
			ours.add(m);
		} else if (ours.remove(m)) {
			m.setDown(false);
		}
	}

	private static void holdClick(KeyMapping m, boolean down) {
		if (down && !ours.contains(m)) {
			SmpKeys.click(m);
		}
		hold(m, down);
	}

	private static void release() {
		SmpCarInput.touchGone();
		if (!held) {
			return;
		}
		held = false;
		for (KeyMapping m : ours) {
			m.setDown(false);
		}
		ours.clear();
	}

	@JSBody(script = "return !!(window.__smpTouch && window.__smpTouch.state);")
	private static native boolean present();

	@JSBody(script = "return window.__smpTouch.state();")
	private static native Float32Array state();

	/** A finger is on the glass, anywhere, or was since the last time this was asked. */
	@JSBody(script = "var t = window.__smpTouch; return !!(t && t.finger && t.finger());")
	static native boolean finger();

	@JSBody(script = "return window.__smpTouch.events();")
	private static native String events();

	@JSBody(params = {"playing", "container", "f", "flags"}, script = "window.__smpTouch.mode(playing, container, f, flags);")
	private static native void mode(boolean playing, boolean container, double f, String flags);

	@JSBody(script = "var c = document.getElementById('game_frame'); return c ? c.getBoundingClientRect().width : 1;")
	private static native double canvasWidth();
}
