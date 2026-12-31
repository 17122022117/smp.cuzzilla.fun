// SMP: TVs, what the server says of them and the video's clock (docs/TV-PLAN.md). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import java.io.DataInputStream;
import java.io.IOException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.core.BlockPos;
import net.minecraft.core.component.DataComponents;
import net.minecraft.network.chat.Component;
import net.minecraft.resources.Identifier;
import net.minecraft.sounds.SoundSource;
import net.minecraft.world.item.ItemStack;
import net.minecraft.world.item.Items;
import net.minecraft.world.level.ClipContext;
import net.minecraft.world.level.block.Blocks;
import net.minecraft.world.level.block.state.BlockState;
import net.minecraft.world.level.block.state.properties.BlockStateProperties;
import net.minecraft.world.phys.HitResult;
import net.minecraft.world.phys.Vec3;
import org.teavm.jso.JSBody;

/**
 * TVs over smp:qol 16-19 (the messages are described in smp-polish TvNet; change both), and the one video that plays:
 * the nearest running TV's, in YouTube's own player (client/smp-tv-player.js), kept on the server's clock.
 * <p>
 * Everybody at a TV sees the same moment: the server says when the video was at 0, each client knows how its own clock
 * differs from the server's, and moves its player there: a jump when it is far off (it came late, an ad, a stall), a
 * slightly other speed when it is a little off. Nobody waits for anybody.
 */
final class SmpTvNet {
	private SmpTvNet() {}

	static final int PAGE = 0, PLAY = 1, PAUSE = 2, SEEK = 3, SKIP = 4, VOTE = 5, REMOVE = 6, LOCK = 7, WHO = 8, CLEAR = 9, UPGRADE = 10, DOWN = 11, HOW = 12, VOTING = 13;
	/** What a TV shows: 0 = the video. (1, 2 = its HDMI sockets, for the game console: docs/CONSOLE-PLAN.md.) */
	static final int VIDEO = 0;

	static final class Tv {
		int n, x, y, z, face, w, h, tier, range;
		boolean power, playing, locked, waits, choose, yours, noVotes, known;
		int input, entry, votes, needed, waiting;
		String video = "", title = "", channel = "", by = "";
		long at, length;
		int nx, nz, rx, rz;                       // the way it looks; its left to its right as you see it
		float on;                                 // SmpTv: the switch-on, 0 dark .. 1 there
		boolean seen;

		double midX() { return x + 0.5 + rx * (w - 1) / 2.0; }
		double midY() { return y + h / 2.0; }
		double midZ() { return z + 0.5 + rz * (w - 1) / 2.0; }

		/** From an eye to the nearest point of the screen. */
		double distance(final Vec3 e) {
			double dx = e.x - midX(), dz = e.z - midZ();
			double u = Math.max(0, Math.abs(dx * rx + dz * rz) - w / 2.0), v = Math.max(0, Math.abs(e.y - midY()) - h / 2.0), d = dx * nx + dz * nz;
			return Math.sqrt(u * u + v * v + d * d);
		}

		/** Milliseconds into the video, now. */
		long position() {
			long p = this.playing ? serverNow() - this.at : this.at;
			return Math.max(0, this.length > 0 ? Math.min(this.length, p) : p);
		}
	}

	record Line(int n, String title, String by, boolean yours) {}

	/** The open page's own news. */
	static final class Page {
		int tv, who;
		String owner = "", next = "", price = "";
		List<Line> list = List.of();
	}

	private static final int[][] FACES = {{0, -1, -1, 0}, {0, 1, 1, 0}, {1, 0, 0, -1}, {-1, 0, 0, 1}};
	static final Map<Integer, Tv> tvs = new LinkedHashMap<>();
	static Page page;
	static int pageVersion;
	static String reply = "", news = "", chat = "";
	static long replyAt, newsAt, chatAt;

	static boolean on() {
		return SmpQolNet.has(SmpQolNet.F_TV);
	}

	static void reset() {
		tvs.clear();
		page = null;
		reply = news = "";
		best = Long.MAX_VALUE;
		clocks = 0;
		clockAt = 0;
		stop();
	}

	// ------------------------------------------------------------------ settings (this browser)
	/** 0 = not asked yet, 1 = yes, 2 = no. */
	static int consent;
	static double volume = 0.7;
	private static boolean loaded;

	static void load() {
		if (loaded) {
			return;
		}
		loaded = true;
		try {
			String[] v = String.valueOf(SmpHud.lsGet("smp.tv")).split(",");
			consent = Math.max(0, Math.min(2, Integer.parseInt(v[0])));
			volume = Math.max(0, Math.min(1, Double.parseDouble(v[1])));
		} catch (RuntimeException ignored) {
		}
	}

	static void save() {
		SmpHud.lsSet("smp.tv", consent + "," + Math.round(volume * 100) / 100.0);
	}

	private static final String[] COLOURS = {"white", "orange", "magenta", "light_blue", "yellow", "lime", "pink", "gray", "light_gray", "cyan", "purple",
		"blue", "brown", "green", "red", "black"};

	/** A block of a TV this client has been told of (that comes a moment after the blocks). */
	static boolean isTv(final BlockPos at, final BlockState s) {
		if (s.is(Blocks.IRON_TRAPDOOR)) {
			for (Tv t : tvs.values()) {
				int dx = at.getX() - t.x, dz = at.getZ() - t.z, u = dx * t.rx + dz * t.rz, v = at.getY() - t.y;
				if (dx * t.nx + dz * t.nz == 0 && u >= 0 && u < t.w && v >= 0 && v < t.h) {
					return true;
				}
			}
		}
		return false;
	}

	/** Our part that this block is, as its item (name + picture), or null. The block states are smp-polish TvItems' and Tvs'. */
	static ItemStack part(final BlockPos at, final BlockState s) {
		if (isTv(at, s)) {
			return named("tv", "TV");
		} else if (s.is(Blocks.TRIPWIRE) && s.getValue(BlockStateProperties.DISARMED)) {
			return named("tv_cable", "TV Cable");
		} else if (s.is(Blocks.MUSHROOM_STEM) && s.getValue(BlockStateProperties.UP) && !s.getValue(BlockStateProperties.DOWN)) {
			String c = COLOURS[(s.getValue(BlockStateProperties.NORTH) ? 1 : 0) | (s.getValue(BlockStateProperties.EAST) ? 2 : 0)
				| (s.getValue(BlockStateProperties.SOUTH) ? 4 : 0) | (s.getValue(BlockStateProperties.WEST) ? 8 : 0)];
			StringBuilder b = new StringBuilder();
			for (String w : c.split("_")) {
				b.append(Character.toUpperCase(w.charAt(0))).append(w.substring(1)).append(' ');
			}
			return named("tv_block_" + c, b + "Plastic");
		}
		return null;
	}

	private static ItemStack named(final String model, final String name) {
		ItemStack i = new ItemStack(Items.PAPER);
		i.set(DataComponents.ITEM_MODEL, Identifier.fromNamespaceAndPath("smp", model));
		i.set(DataComponents.CUSTOM_NAME, Component.literal(name));
		return i;
	}

	// ------------------------------------------------------------------ messages
	static void act(final Tv t, final int op, final int arg) {
		SmpQolNet.send(17, o -> {
			o.writeInt(t.n);
			o.writeByte(op);
			o.writeInt(arg);
		});
	}

	static void add(final Tv t, final String text) {
		SmpQolNet.send(18, o -> {
			o.writeInt(t.n);
			o.writeUTF(text.length() > 300 ? text.substring(0, 300) : text);
		});
	}

	static void receivedList(final DataInputStream in) throws IOException {
		int n = in.readUnsignedShort();
		List<Integer> there = new ArrayList<>();
		for (int i = 0; i < n; i++) {
			int id = in.readInt();
			Tv t = tvs.computeIfAbsent(id, k -> new Tv());
			t.n = id;
			t.x = in.readInt();
			t.y = in.readInt();
			t.z = in.readInt();
			t.face = Math.min(3, in.readUnsignedByte());
			t.w = in.readUnsignedByte();
			t.h = in.readUnsignedByte();
			t.tier = in.readUnsignedByte();
			t.range = in.readUnsignedShort();
			int[] f = FACES[t.face];
			t.nx = f[0];
			t.nz = f[1];
			t.rx = f[2];
			t.rz = f[3];
			there.add(id);
		}
		tvs.keySet().retainAll(there);
	}

	static void receivedState(final DataInputStream in) throws IOException {
		Tv t = tvs.get(in.readInt());
		if (t == null) {
			return;
		}
		long was = t.position();
		int f = in.readUnsignedByte();
		if (!t.known) {
			t.on = (f & 1) != 0 ? 1 : 0;              // it was running before you came: no switch-on for you
		}
		t.known = true;
		t.power = (f & 1) != 0;
		t.playing = (f & 2) != 0;
		t.locked = (f & 4) != 0;
		t.waits = (f & 8) != 0;
		t.choose = (f & 16) != 0;
		t.yours = (f & 32) != 0;
		t.noVotes = (f & 64) != 0;
		t.input = in.readUnsignedByte();
		t.entry = in.readInt();
		t.video = in.readUTF();
		t.at = in.readLong();
		t.length = in.readLong();
		t.title = in.readUTF();
		t.channel = in.readUTF();
		t.by = in.readUTF();
		t.votes = in.readUnsignedByte();
		t.needed = in.readUnsignedByte();
		t.waiting = in.readUnsignedByte();
		if (t == playing && Math.abs(t.position() - was) > 700) {
			// somebody moved the film: that jump is made at once, and the one before it proves nothing about ads or live streams
			settle = false;
			fails = 0;
			seekAt = 0;
		}
		pageVersion++;
	}

	static void receivedPage(final DataInputStream in) throws IOException {
		Page p = new Page();
		p.tv = in.readInt();
		p.who = in.readUnsignedByte();
		p.owner = in.readUTF();
		p.next = in.readUTF();
		p.price = in.readUTF();
		int n = in.readUnsignedByte();
		List<Line> l = new ArrayList<>();
		for (int i = 0; i < n; i++) {
			l.add(new Line(in.readInt(), in.readUTF(), in.readUTF(), in.readByte() != 0));
		}
		p.list = l;
		page = p;
		pageVersion++;
	}

	static void receivedSay(final DataInputStream in) throws IOException {
		int what = in.readUnsignedByte();
		if (what == 0) {
			clock(in.readLong(), in.readLong());
			return;
		}
		int n = in.readInt();
		Minecraft mc = Minecraft.getInstance();
		switch (what) {
			case 1 -> {
				reply = in.readUTF();
				replyAt = System.currentTimeMillis();
			}
			case 2 -> {
				if (tvs.containsKey(n)) {
					page = null;
					reply = "";
					mc.gui.setScreen(consent == 0 ? new SmpTvSettings(null, n) : new SmpTvScreen(n));
				}
			}
			case 3 -> {
				news = in.readUTF();
				newsAt = System.currentTimeMillis();
				if (!SmpTv.full()) {                        // (the full picture has its own line for it)
					mc.gui.hud.setOverlayMessage(Component.literal("▚ " + news), false);
				}
			}
			default -> {
			}
		}
	}

	// ------------------------------------------------------------------ the server's clock
	private static long offset, best = Long.MAX_VALUE, clockAt;
	private static int clocks;

	private static void clock(final long sent, final long server) {
		long now = System.currentTimeMillis(), trip = now - sent;
		if (trip < 0 || trip > 10_000) {
			return;
		}
		clocks++;
		// the quickest answer is the truest; an old one is worth less each time (clocks drift)
		if (trip <= best) {
			best = trip;
			offset = server - (sent + trip / 2);
		} else {
			best += 1 + best / 20;
		}
	}

	static long serverNow() {
		return System.currentTimeMillis() + offset;
	}

	// ------------------------------------------------------------------ the player
	static Tv playing;                            // whose video is in the player
	private static Tv last;                       // ... or was: the full screen's last words are about it
	private static String video = "";
	private static int entry;
	private static boolean ready, begun, muted, silent;
	/** What kept it from starting: the browser wanted a click ({@link #refused}), or no film came yet (not {@link #hasFilm}). Only a refusal is
	 *  answered with silence and "click"; for a film YouTube holds back neither helps (measured 2026-12-29). */
	private static boolean refused, hasFilm, asked, askedOnce;
	private static int presses, pressedAt;
	static boolean needsTap;
	private static int state = -1, error, saidVolume = -1, fails, seeks, nudges;
	private static double time, rate = 1, lead = 0.4, apart = Double.NaN, wall = 1, length;
	private static long measured, seekAt, openedAt, reportAt, playAt, unseenAt;
	private static boolean settle;
	/** The player stopped for good (until a click on "Try again"); {@link #why} says it in words. */
	static boolean cant;
	/** An error isn't the end: a new player is built after a pause, each longer than the one before. */
	private static final int[] PAUSES = {2_000, 5_000, 12_000, 30_000};
	private static final int NO_NUMBER = 999, NO_ANSWER = -1, NO_FRAME = -2, NO_FILM = -3, LOST = -4;
	private static int tries;
	/** How long a film that already ran has been "not started" again, in ms (seen 2026-12-31: YouTube's player lost it without an error and
	 *  no "play" or jump brought it back). As long as {@link #NO_FILM}'s wait: an ad may look the same meanwhile. */
	private static long lost;
	private static final int LOST_SAY = 8_000, LOST_NEW = 45_000;
	/** How long a film that ran has been loading, in ms. While YouTube's servers are gone the player says "loading" once and then nothing (measured
	 *  2026-12-31), so there is only the time to go by. The words are true on a slow connection too; nothing is asked again, it comes back by itself. */
	private static long loading;
	private static final int LOADING_SAY = 8_000;
	private static long saidLost;
	private static String said = "";                  // our line above the hotbar, "" = none
	/** A film was lost: only a long good run forgets the tries, or a player that dies every minute would be built for ever. */
	private static boolean lostOne;
	private static long retryAt;                      // 0 = none is planned
	private static String errors = "";                // for the test probe

	/** YouTube's word about the video itself: nobody here can play it, and asking again changes nothing. */
	private static boolean theVideo() {
		return error == 2 || error == 100 || error == 101 || error == 150;
	}

	/** It gave up, but another try could work. */
	static boolean gaveUp() {
		return cant && !theVideo() && error != NO_FRAME;
	}

	private static void broke(final int with, final long now) {
		error = with;
		errors += (errors.isEmpty() ? "" : ",") + with;
		if (theVideo() || with == 153 || tries >= PAUSES.length) {
			cant = true;
		} else {
			retryAt = now + PAUSES[tries++];
		}
		pageVersion++;
	}

	private static void rebuild(final Tv t) {
		int n = tries;
		String e = errors;
		boolean l = lostOne;
		open(t);
		tries = n;
		errors = e;
		lostOne = l;
		pageVersion++;
	}

	/** The film that ran stands at "not started" for a while. It may be an ad, so nothing is laid over the picture: the line above the hotbar, the
	 *  page and the bar of the full screen say it and offer "Try again". */
	static boolean stands() {
		return playing != null && !cant && retryAt == 0 && lost > LOST_SAY;
	}

	private static boolean loads() {
		return playing != null && !cant && retryAt == 0 && loading > LOADING_SAY;
	}

	/** "Try again", on the page and in the full screen. For a film that stands the first press builds the new player at once; every further one
	 *  counts like a try of its own, with the same growing pauses, so nobody presses past ad after ad. */
	static void again() {
		if (playing == null) {
			return;
		}
		long now = System.currentTimeMillis();
		if (stands()) {
			boolean first = tries == 0;
			lostOne = true;
			broke(LOST, now);
			if (first) {
				retryAt = now;
			}
			return;
		}
		if (retryAt != 0) {
			return;                                     // (one is planned already)
		}
		boolean l = lostOne;
		open(playing);
		if (l) {
			lostOne = true;
			tries = PAUSES.length - 1;                  // it gave up on lost films: one more now, one after the longest pause
		}
		pageVersion++;
	}

	/** Why there is no film any more, for the moment the full picture still stands. */
	static String overWhy() {
		return last == null || tvs.get(last.n) != last ? "the TV is gone" : !last.power ? "the TV has no power" : last.entry == 0 ? "that was the last one" : "one moment";
	}

	/** The video on YouTube's own site, at this moment. */
	static String link(final Tv t) {
		return "https://www.youtube.com/watch?v=" + t.video + "&t=" + t.position() / 1000 + "s";
	}

	/** Why the picture isn't there, for the TV's card and its page ("" = nothing is wrong). */
	static String why() {
		if (cant) {
			return switch (error) {
				case 100 -> "this video was deleted or made private";
				case 101, 150 -> "its maker doesn't let it play outside YouTube";
				case 153 -> "YouTube didn't accept this page: tell the owner";
				case 2 -> "YouTube doesn't know this video";
				case NO_FRAME -> "this browser refused the player: tell the owner";
				case NO_ANSWER -> "YouTube doesn't answer: is something blocking it?" + hint();
				default -> "YouTube won't start it here right now" + hint();
			};
		}
		if (retryAt != 0) {
			return error == NO_ANSWER ? "YouTube doesn't answer: is something blocking it? trying again ..." : "YouTube stopped it · trying again ...";
		}
		if (stands()) {
			return "the film isn't running here" + hint();
		}
		if (loads()) {
			return "YouTube is loading ...";
		}
		if (needsTap) {
			return SmpFullscreen.touchOnly() ? "your browser wants a tap first: open the TV, Full screen, tap the picture" : "click to watch";
		}
		if (playing == null || begun || !playing.playing) {
			return "";
		}
		long since = System.currentTimeMillis() - openedAt;
		return !ready && since > 12_000 ? "YouTube doesn't answer: is something blocking it?"
			: since > 5000 || tries > 0 ? "YouTube is slow · still trying, nothing to click" : "";
	}

	private static String hint() {
		return " · " + SmpInput.use() + ": try again";
	}

	/** The same for the TV's page, whose button "Try again" says the rest (the line has no room for both). */
	static String whyOnPage() {
		return why().replace(hint(), "");
	}

	private static boolean clicked;

	/** Browsers let nothing sound before the first click on a page (after a reload you can stand at a TV without one). Until then
	 *  no player is opened and the TV says so: it would only be a black or silent picture. */
	static boolean clicked() {
		return clicked || (clicked = jsClicked());
	}

	@JSBody(script = "var a = navigator.userActivation; return !a || a.hasBeenActive;")
	private static native boolean jsClicked();

	/** A film runs in view: whoever watches presses nothing (12-31: after ten minutes the game around the film drew 10 frames a second). */
	static boolean watched() {
		return playing != null && playing.playing && begun && state == 1 && System.currentTimeMillis() - unseenAt < 1000;
	}

	/** There is a picture in the player for this TV (else the TV shows its card). */
	static boolean shows(final Tv t) {
		return t == playing && begun && !cant && retryAt == 0 && t.entry == entry;
	}

	static void stop() {
		if (playing != null || !video.isEmpty()) {
			jsClose();
		}
		if (!said.isEmpty()) {
			unsay(Minecraft.getInstance());
		}
		playing = null;
		video = "";
		entry = 0;
		ready = begun = cant = needsTap = false;
		tries = 0;
		lost = loading = 0;
		lostOne = false;
		retryAt = 0;
		errors = "";
		apart = Double.NaN;
	}

	private static void open(final Tv t) {
		stop();
		playing = last = t;
		video = t.video;
		entry = t.entry;
		state = -1;
		error = fails = 0;
		saidVolume = -1;
		rate = 1;
		time = length = 0;
		measured = seekAt = playAt = reportAt = unseenAt = 0;
		settle = muted = silent = refused = hasFilm = asked = askedOnce = false;
		openedAt = System.currentTimeMillis();
		if (!jsOpen(video, (int) (t.position() / 1000) + (t.playing && t.position() > 3000 ? 2 : 0))) {
			error = NO_FRAME;
			cant = true;
		}
	}

	private static Tv choose(final Vec3 eye) {
		Tv found = null;
		double near = 0;
		for (Tv t : tvs.values()) {
			if (!t.power || t.entry == 0 || t.input != VIDEO || t.waits) {
				continue;
			}
			double d = t.distance(eye);
			if (d > t.range) {
				continue;
			}
			if (t == playing) {
				d -= 3;                                 // between two TVs it doesn't flap
			}
			if (found == null || d < near) {
				found = t;
				near = d;
			}
		}
		return found;
	}

	/** The running TV somebody means who presses the full-screen key. */
	static Tv nearest(final Vec3 eye) {
		return playing != null ? playing : choose(eye);
	}

	private static int ticks;
	private static long lastTick;
	private static boolean told;

	/** Every frame (SmpHud.frame); works 20 times a second. */
	static void frame(final Minecraft mc) {
		long now = System.currentTimeMillis(), step = Math.min(250, now - lastTick);   // (a page that slept counts as one short step)
		if (now - lastTick < 50) {
			return;
		}
		lastTick = now;
		load();
		if (!on() || tvs.isEmpty()) {
			if (playing != null) {
				stop();
			}
			return;
		}
		if (now - clockAt > (clocks < 5 ? 400 : 10_000)) {
			clockAt = now;
			SmpQolNet.send(16, o -> o.writeLong(System.currentTimeMillis()));
		}
		Vec3 eye = mc.player.getEyePosition();
		Tv t = clocks == 0 ? null : choose(eye);
		if (t != null && consent == 0 && !told && mc.gui.screen() == null) {
			told = true;                                // once per visit; the TV itself says it too
			mc.gui.hud.setOverlayMessage(Component.literal("▚ a video is on here · " + SmpInput.useOn() + " the TV to watch"), false);
		}
		if (t == null || consent != 1 || !clicked()) {
			if (playing != null) {
				stop();
			}
			return;
		}
		if (t != playing || t.entry != entry || !t.video.equals(video)) {
			if (now - openedAt < 700 && playing != null) {
				return;                                 // somebody skips through the list
			}
			open(t);
		}
		if (retryAt != 0) {
			if (now < retryAt) {
				return;
			}
			rebuild(t);
		}
		read(now);
		if (!cant && retryAt == 0) {
			if (error != 0) {
				broke(error, now);
			} else if (!ready && now - openedAt > 20_000) {
				broke(NO_ANSWER, now);
			} else if (ready && !begun && !hasFilm && !refused && t.playing && now - unseenAt < 1000 && now - openedAt > 45_000) {
				broke(NO_FILM, now);                       // (YouTube's own error comes after about 19 s: this is for when it says nothing)
			} else if (lost(t, step) > LOST_NEW && now - unseenAt < 1000) {
				lostOne = true;
				broke(LOST, now);
			} else if (tries > 0 && state == 1 && now - openedAt > (lostOne ? 300_000 : 20_000)) {
				tries = 0;                              // it runs well again
				lostOne = false;
			}
		}
		loading = ready && begun && state == 3 && !cant && retryAt == 0 && t.playing ? loading + step : 0;
		if (!(stands() || loads()) && !said.isEmpty()) {
			unsay(mc);
		} else if ((stands() || loads()) && t.seen && mc.gui.screen() == null && now - saidLost > 2000) {
			saidLost = now;
			said = "▚ " + why();
			mc.gui.hud.setOverlayMessage(Component.literal(said), false);
		}
		if (silent && asked && presses != pressedAt) {
			asked = false;
			askedOnce = true;                           // the first click anywhere brings the sound (once: a browser that still says no isn't asked at every click)
			pressed();
			say("unmute", 0);
			if (state != 1) {
				playAt = now;
				say("play", 0);
			}
		}
		// nobody looks at it for a while: YouTube wants no player that only sounds. It is back, at the right moment, with the next look
		if (t.seen || SmpTv.full() || unseenAt == 0) {
			unseenAt = now;
		}
		follow(t, now, now - unseenAt > 30_000);
		if (++ticks % 4 == 0) {
			wall += (free(mc, t, eye) - wall) * 0.35;      // sampled 5 times a second, smooth over about half a second
			loudness(mc, t, eye);
		}
		if (now - reportAt > 3000 && (cant && theVideo() || ready && !cant && retryAt == 0)) {
			reportAt = now;
			final int len = (int) Math.min(Integer.MAX_VALUE, Math.round(length * 1000));
			final boolean no = cant;
			if (no || state == 1 || state == 2 || state == 3) {
				SmpQolNet.send(19, o -> {
					o.writeInt(t.n);
					o.writeInt(entry);
					o.writeByte(no ? 1 : 0);
					o.writeInt(no ? 0 : len);
				});
			}
		}
	}

	/** Only "not started" after it ran, while it should run: not paused, loading or at its end, and not a browser that wants a click. */
	private static long lost(final Tv t, final long step) {
		boolean gone = ready && begun && state == -1 && !refused && t.playing && !(t.length > 0 && t.position() >= t.length - 300);
		boolean stood = stands();
		lost = gone ? lost + step : 0;
		if (stood != stands()) {
			pageVersion++;                              // the page's and the full screen's button comes and goes with it
		}
		return lost;
	}

	/** The film runs: our line goes at once, not with the game's three seconds. Somebody else's line stays. */
	private static void unsay(final Minecraft mc) {
		if (SmpActionBar.drawn.contains(said)) {
			mc.gui.hud.setOverlayMessage(Component.empty(), false);
		}
		said = "";
	}

	private static void read(final long now) {
		String s = jsRead();
		if (s.isEmpty()) {
			return;
		}
		String[] v = s.split("\\|");
		ready = v[1].equals("1");
		state = Integer.parseInt(v[2]);
		double t = Double.parseDouble(v[3]);
		if (state == 1 && t > time + 0.01) {
			begun = true;
		}
		time = t;
		measured = now - (long) Math.max(0, Double.parseDouble(v[4]));
		length = Double.parseDouble(v[6]);
		error = Integer.parseInt(v[9]);
		refused = v[10].equals("1");                       // (about the last "play" only)
		hasFilm |= v[11].equals("1");
		presses = Integer.parseInt(v[12]);
	}

	private static void follow(final Tv t, final long now, final boolean away) {
		if (!ready || cant || retryAt != 0) {
			return;
		}
		if (!t.playing || away) {
			if (state == 1 || state == 3) {
				if (now - playAt > 500) {
					playAt = now;
					say("pause", 0);
				}
			} else if (!t.playing && state == 2 && Math.abs(time - t.at / 1000.0) > 0.3 && now - seekAt > 2500) {
				seekAt = now;                          // paused: everybody looks at the same picture
				say("seek", t.at / 1000.0);
			}
			return;
		}
		if (t.length > 0 && t.position() >= t.length - 300) {
			return;                                     // its last moment: the server says what is next
		}
		if (state != 1 && state != 3) {
			if (!begun && !refused && !hasFilm && state == -1 && !SmpFullscreen.touchOnly()) {
				return;                                    // no film yet: it starts by itself with the first of it, asking again changes nothing
			}
			// (-1, 2, 5: not started, or paused by its own button: everybody watches the same; 0: it ran out here a little early)
			if (now - playAt > 1500) {
				playAt = now;
				if (!begun) {
					fails++;
				}
				if (!silent && (refused || !begun && fails >= 3)) {   // the browser lets nothing sound yet: without sound it may start
					silent = true;
					asked = !askedOnce;
					pressedAt = presses;
					saidVolume = 0;
					muted = true;
					say("mute", 0);
				}
				say("play", 0);
				needsTap = !begun && fails >= 5;
			}
			return;
		}
		if (state != 1 || now - measured > 600) {
			return;                                     // it loads, or an ad runs: it catches up when it plays again
		}
		needsTap = false;
		double is = time + (now - measured) / 1000.0 * rate, should = t.position() / 1000.0, d = is - should;
		apart = d;
		if (now - seekAt < 2500) {
			return;                                     // the last jump still settles
		}
		if (settle) {
			settle = false;
			if (Math.abs(d) < 3) {
				lead = Math.max(0, Math.min(3, lead - d));   // what a jump costs on this connection
				fails = 0;
			} else {
				fails++;
			}
		}
		if (Math.abs(d) > 1.5) {
			// a live stream or an ad doesn't go where it is told: ask less and less often
			if (now - seekAt > 2500L * Math.min(12, 1 + fails * 2)) {
				seeks++;
				seekAt = now;
				settle = true;
				speed(1);
				say("seek", should + lead);
			}
		} else if (rate == 1 && Math.abs(d) > 0.15) {
			nudges++;
			speed(d > 0 ? 0.75 : 1.25);
		} else if (rate != 1 && (Math.abs(d) < 0.05 || d > 0 != rate < 1)) {
			speed(1);
		}
	}

	private static void speed(final double r) {
		if (r != rate) {
			rate = r;
			say("rate", r);
		}
	}

	// ------------------------------------------------------------------ sound
	/** 1 = free sight to the screen, 0 = solid all the way: five points of it, so a door left ajar lets some through. */
	private static double free(final Minecraft mc, final Tv t, final Vec3 eye) {
		double free = 0;
		for (int i = 0; i < 5; i++) {
			double u = i == 0 ? 0 : (i & 1) == 0 ? 0.36 : -0.36, v = i == 0 ? 0 : i < 3 ? 0.36 : -0.36;
			Vec3 to = new Vec3(t.midX() + t.rx * t.w * u + t.nx * 0.3, t.midY() + t.h * v, t.midZ() + t.rz * t.w * u + t.nz * 0.3);
			HitResult hit = mc.level.clip(new ClipContext(eye, to, ClipContext.Block.COLLIDER, ClipContext.Fluid.NONE, mc.player));
			if (hit.getType() != HitResult.Type.BLOCK || hit.getLocation().distanceToSqr(to) < 0.1) {
				free += 0.2;
			}
		}
		return free;
	}

	private static double gain;

	/** Nothing solid between you and the picture that plays (the same measure that cuts its sound). */
	static boolean inItsRoom() {
		return begun && wall > 0.5;
	}

	private static void loudness(final Minecraft mc, final Tv t, final Vec3 eye) {
		if (!ready) {
			return;
		}
		double far = Math.max(0, 1 - Math.max(0, t.distance(eye) - 2) / Math.max(1, t.range - 2));
		far *= far;                                     // a room away it is a murmur
		gain = far * (0.06 + 0.94 * wall);
		int say = silent || mc.player.isDeadOrDying() ? 0
			: (int) Math.round(gain * volume * mc.options.getFinalSoundSourceVolume(SoundSource.MASTER) * 100);
		if (say == saidVolume) {
			return;
		}
		if (say == 0 != muted || saidVolume < 0) {
			muted = say == 0;
			say(muted ? "mute" : "unmute", 0);
		}
		if (say > 0) {
			say("volume", say);
		}
		saidVolume = say;
	}

	/** You pressed something of ours: browsers let sound start from here on. */
	static void pressed() {
		if (silent) {
			silent = false;
			saidVolume = -1;
			fails = 0;
		}
	}

	// ------------------------------------------------------------------ the page's player (client/smp-tv-player.js)
	private static void say(final String what, final double n) {
		jsSay(what, n);
	}

	@JSBody(params = {"id", "at"}, script = "try { return !!window.__smpTvPlayer && window.__smpTvPlayer.open(id, at); } catch (e) { console.error('[smp] tv: ' + e); return false; }")
	private static native boolean jsOpen(String id, int at);

	@JSBody(script = "if (window.__smpTvPlayer) { window.__smpTvPlayer.close(); }")
	private static native void jsClose();

	@JSBody(params = {"what", "n"}, script = "window.__smpTvPlayer.say(what, n);")
	private static native void jsSay(String what, double n);

	/** (the time it was measured comes back as its age in ms) */
	@JSBody(script = "var s = window.__smpTvPlayer ? window.__smpTvPlayer.read() : ''; if (!s) { return ''; } var v = s.split('|');"
		+ "v[4] = +v[4] > 0 ? performance.now() - v[4] : 1e6; return v.join('|');")
	private static native String jsRead();

	/** Test probe. */
	static String state() {
		StringBuilder b = new StringBuilder("{\"on\":").append(on()).append(",\"consent\":").append(consent).append(",\"volume\":").append(volume)
			.append(",\"clocks\":").append(clocks).append(",\"trip\":").append(best == Long.MAX_VALUE ? -1 : best).append(",\"offset\":").append(offset)
			.append(",\"news\":").append(SmpHud.json(news)).append(",\"reply\":").append(SmpHud.json(reply)).append(",\"why\":").append(SmpHud.json(why()))
			.append(",\"full\":").append(SmpTv.full()).append(",\"house\":").append(SmpTv.houseLights()).append(",\"clicked\":").append(clicked)
			.append(",\"card\":").append(SmpHud.json(SmpTv.drawn)).append(",\"over\":").append(SmpHud.json(playing != null || !SmpTv.full() ? "" : overWhy())).append(",\"gaveUp\":").append(gaveUp()).append(",\"tries\":").append(tries).append(",\"lost\":").append(lost).append(",\"errors\":").append(SmpHud.json(errors)).append(",\"player\":");
		if (playing == null) {
			b.append("null");
		} else {
			b.append("{\"tv\":").append(playing.n).append(",\"video\":").append(SmpHud.json(video)).append(",\"entry\":").append(entry)
				.append(",\"ready\":").append(ready).append(",\"begun\":").append(begun).append(",\"state\":").append(state).append(",\"error\":").append(error)
				.append(",\"time\":").append(time).append(",\"should\":").append(playing.position() / 1000.0)
				.append(",\"apart\":").append(Double.isNaN(apart) ? "null" : Double.toString(apart)).append(",\"rate\":").append(rate)
				.append(",\"seeks\":").append(seeks).append(",\"nudges\":").append(nudges).append(",\"lead\":").append(lead)
				.append(",\"gain\":").append(gain).append(",\"wall\":").append(wall).append(",\"said\":").append(saidVolume)
				.append(",\"seen\":").append(playing.seen).append(",\"needsTap\":").append(needsTap).append('}');
		}
		b.append(",\"tvs\":[");
		boolean first = true;
		for (Tv t : tvs.values()) {
			b.append(first ? "" : ",").append("{\"n\":").append(t.n).append(",\"x\":").append(t.x).append(",\"y\":").append(t.y).append(",\"z\":").append(t.z)
				.append(",\"w\":").append(t.w).append(",\"h\":").append(t.h).append(",\"power\":").append(t.power).append(",\"playing\":").append(t.playing)
				.append(",\"entry\":").append(t.entry).append(",\"input\":").append(t.input).append(",\"title\":").append(SmpHud.json(t.title))
				.append(",\"by\":").append(SmpHud.json(t.by)).append(",\"choose\":").append(t.choose).append(",\"yours\":").append(t.yours)
				.append(",\"locked\":").append(t.locked).append(",\"noVotes\":").append(t.noVotes).append(",\"votes\":").append(t.votes).append(",\"waiting\":").append(t.waiting)
				.append(",\"shows\":").append(shows(t)).append(",\"on\":").append(t.on).append('}');
			first = false;
		}
		return b.append("]}").toString();
	}
}
