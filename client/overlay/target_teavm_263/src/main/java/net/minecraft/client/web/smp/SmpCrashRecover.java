// SMP: a memory kill after a heavy settings change is undone at the next boot (owner 12-24). Part of the smp overlay.

package net.minecraft.client.web.smp;

import java.util.Arrays;
import java.util.HashMap;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import java.util.Objects;

import com.google.gson.JsonObject;
import com.google.gson.JsonParser;

import net.minecraft.client.GraphicsPreset;
import net.minecraft.client.Minecraft;
import net.minecraft.client.OptionInstance;
import net.minecraft.client.Options;
import net.minecraft.client.web.WebSaves;
import net.minecraft.client.web.shaderpack.ShaderPacks;
import net.minecraft.network.chat.Component;
import org.teavm.jso.JSBody;

/**
 * SmpRecover's other half. When a browser runs out of memory it kills the tab: no frame fails, so the frame-loop safety
 * net never sees it, the heavy choice stays saved and comes back after the reload (owner's iPhone, 12-24: maxed graphics
 * plus a heavy shader pack, Safari reloaded the page). smp-crash.js already tells a page that died from one closed
 * normally; here, at the next boot (after the resources loaded, before the world is drawn), when the page died soon
 * after the video settings or the shader pack got heavier, the same steps as SmpRecover run, one per crash:
 * <ol>
 *   <li>what got heavier goes back to the last <i>proven</i> state (nothing is ever made heavier);</li>
 *   <li>crashed again: the shader pack is switched off;</li>
 *   <li>crashed again: the Low preset.</li>
 * </ol>
 * Proven = drew in a world for {@link #STABLE_MS} without a change. A memory kill usually comes a while after the
 * change (chunks and the pack's buffers fill memory), so SmpRecover's 90 good frames would already have called the
 * heavy state good; ten minutes would not. Proven also ends a run of steps (back to step 0). A crash with nothing heavier
 * than the proven state and no step in progress (or every step already taken) leaves the settings alone: unrelated to
 * settings, never punished. Heavier again after a step (the player turned it back on): that is undone again, no
 * escalation by itself. No proven state yet (the very first boot is a crash): compared with Low, steps 2 and 3 only. Each step is saved at once and says one calm line, inside the crash card when it's still up
 * (smp-crash.js), else in chat when the world opens. Re-enabling is a normal settings change.
 * State: localStorage {@code smp.recover} ({"stable": {"pack": file or "", "o": {name: value}}, "step": n}).
 */
public final class SmpCrashRecover {
	static final long STABLE_MS = 10 * 60_000L;
	private static final int LAST_STEP = 3;
	private static final String KEY = "smp.recover";

	/** The video options that cost memory or GPU time, by options.txt name; the label is kept to restore it. */
	static final List<String> HEAVY = Arrays.asList("renderDistance", "simulationDistance", "entityDistanceScaling", "mipmapLevels",
		"maxAnisotropyBit", "biomeBlendRadius", "cloudRange", "weatherRadius", "menuBackgroundBlurriness", "ao", "entityShadows",
		"cutoutLeaves", "improvedTransparency", "renderClouds", "particles", "textureFiltering");
	private static final String LABEL = "graphicsPreset";
	/** Lower value = heavier. */
	private static final List<String> REVERSED = Arrays.asList("particles");
	/** No record yet and the first boot is a crash: compared with what every new player starts on (SmpPresets' Low). */
	private static final State LOW = new State(map("renderDistance", "4", "simulationDistance", "5", "ao", "false",
		"renderClouds", "OFF", "cloudRange", "64", "particles", "MINIMAL", "mipmapLevels", "1", "entityShadows", "false",
		"entityDistanceScaling", "0.5", "menuBackgroundBlurriness", "0", "cutoutLeaves", "false", "improvedTransparency", "false",
		"weatherRadius", "5", "maxAnisotropyBit", "1", "textureFiltering", "RGSS", "biomeBlendRadius", "0", LABEL, "FAST"), "");

	private static final Map<String, OptionInstance<?>> handles = new HashMap<>();
	private static boolean decided;
	private static String chatLine;          // said in chat when the world opens (the card was already gone)
	private static long inWorldSince;
	private static State lastSeen;
	private static long provenMs, lastAt;
	private static boolean provenSaved;
	private static int frames;

	private SmpCrashRecover() {
	}

	/** SmpRecover.frameOk: every presented frame. Never throws. */
	static void frame() {
		try {
			Minecraft mc = Minecraft.getInstance();
			if (mc == null || mc.options == null) {
				return;
			}
			SmpHeavy.frame(mc);
			if (!decided) {
				if (mc.gui.overlay() != null) {
					return;                       // resources still loading: textures can't be reloaded yet
				}
				int verdict = crashVerdict();
				if (verdict < 0) {
					return;                       // smp-crash.js still asking the other tabs
				}
				decided = true;
				lastAt = System.currentTimeMillis();
				decide(mc, verdict > 0);
				return;
			}
			if (chatLine != null && (mc.level == null || mc.player == null)) {
				inWorldSince = 0;
			} else if (chatLine != null && inWorldSince == 0) {
				inWorldSince = System.currentTimeMillis();
			} else if (chatLine != null && System.currentTimeMillis() - inWorldSince > 3000) {   // after the join's own lines
				mc.gui.hud.getChat().addClientSystemMessage(Component.literal("▚ the game closed by itself last time · " + chatLine)
					.withColor(0x9AA3A8));
				chatLine = null;
			}
			if (++frames % 60 == 0) {
				prove(mc);
			}
		} catch (Throwable t) {
			System.out.println("[smp] crash recover: " + t);
		}
	}

	// ---------------------------------------------------------------- the boot decision

	private static void decide(final Minecraft mc, final boolean died) {
		Record r = Record.load();
		State now = State.of(mc.options);
		lastSeen = now;
		System.out.println("[smp] crash recover: boot check (" + (died ? "the last page died" : "clean") + ")");
		if (!died) {
			if (r == null) {                      // first boot with this: what they play with is what they had
				new Record(now, 0).save();
				provenSaved = true;
			}
			return;
		}
		State base = r != null && r.stable != null ? r.stable : LOW;
		int step = r == null ? 0 : r.step;
		boolean heavier = now.heavierThan(base);
		System.out.println("[smp] crash recover: the last page died; heavier than proven: " + heavier + ", step " + step
			+ (r == null ? ", no record" : ""));
		if (!heavier && (step == 0 || step >= LAST_STEP)) {
			if (r == null) {
				new Record(now, 0).save();
			}
			System.out.println("[smp] crash recover: " + (step == 0 ? "nothing to do with settings" : "nothing left to try"));
			return;
		}
		// heavier again: undo that first (never an escalation by itself); no proven state to go back to: the next step.
		// Not heavier but a step in progress: what was undone didn't help, so the next one.
		boolean proven = r != null && r.stable != null;
		int from = heavier && proven ? 1 : heavier && step >= LAST_STEP ? 2 : step + 1;
		String said = null;
		int s = from;
		for (; s <= LAST_STEP && said == null; s++) {
			said = switch (s) {
				case 1 -> proven ? rollBack(mc, now, r.stable) : null;
				case 2 -> packOff();
				default -> low(mc);
			};
		}
		int taken = said != null ? s - 1 : LAST_STEP;
		new Record(r == null ? null : r.stable, taken).save();
		if (said == null) {
			System.out.println("[smp] crash recover: nothing left to change");
			return;
		}
		SmpLock.forced(mc.options);               // V-Sync stays on, whatever was restored
		mc.options.save();
		WebSaves.flush();                         // the pack choice lives in the browser file system: now, not in 2 s
		lastSeen = State.of(mc.options);
		System.out.println("[smp] crash recover step " + taken + ": " + said);
		if (!cardSays(said)) {
			chatLine = said;
		}
	}

	/** Step 1: every heavy option that is heavier than the proven state gets the proven value; a pack that isn't the
	 *  proven one goes back to it (or off). Null when nothing is heavier. */
	private static String rollBack(final Minecraft mc, final State now, final State stable) {
		Options o = mc.options;
		visit(o);
		List<String> undone = new java.util.ArrayList<>();
		boolean textures = false;
		for (String k : HEAVY) {
			String want = stable.o.get(k);
			if (want != null && heavier(k, now.o.get(k), want) && set(handles.get(k), want)) {
				undone.add(k);
				textures |= k.equals("mipmapLevels") || k.equals("maxAnisotropyBit") || k.equals("textureFiltering");
			}
		}
		String pack = ShaderPacks.selected();
		boolean packBack = pack != null && !pack.equals(stable.pack);
		if (packBack) {
			String to = stable.pack.isEmpty() ? null : stable.pack;
			SmpHeavy.quietly(() -> ShaderPacks.select(to));
			if (Objects.equals(ShaderPacks.selected(), pack)) {
				SmpHeavy.quietly(() -> ShaderPacks.select(null));   // the proven pack isn't there any more
			}
		}
		if (undone.isEmpty() && !packBack) {
			return null;
		}
		// the label: the proven one when every heavy value is the proven one again (setting it applies the same values),
		// else the values just set already made it Custom
		State after = State.of(o);
		String label = stable.o.get(LABEL);
		boolean same = true;
		for (String k : HEAVY) {
			same &= stable.o.get(k) == null || Objects.equals(stable.o.get(k), after.o.get(k));
		}
		if (same && label != null && !label.equals(after.o.get(LABEL))) {
			set(handles.get(LABEL), label);
		}
		if (textures) {
			mc.updateMaxMipLevel(o.mipmapLevels().get());
			mc.delayTextureReload();
		}
		System.out.println("[smp] crash recover: rolled back " + undone + (packBack ? " pack " + pack : ""));
		if (!undone.isEmpty()) {
			return "your last video change was undone, it was likely too much for this device · you can change it back in"
				+ " Options → Video Settings";
		}
		return "the shader pack " + SmpRecover.stripZip(pack) + " was switched off, it was likely too much for this device · it's"
			+ " still there in Options → Video Settings → Shader Packs";
	}

	/** Step 2. */
	private static String packOff() {
		String pack = ShaderPacks.selected();
		if (pack == null) {
			return null;
		}
		SmpHeavy.quietly(() -> ShaderPacks.select(null));
		return "the shader pack " + SmpRecover.stripZip(pack) + " was switched off so it doesn't happen again · it's still there"
			+ " in Options → Video Settings → Shader Packs";
	}

	/** Step 3. */
	private static String low(final Minecraft mc) {
		Options o = mc.options;
		if (o.graphicsPreset().get() == GraphicsPreset.FAST && !o.improvedTransparency().get()) {
			return null;
		}
		boolean textures = o.mipmapLevels().get() != 1;
		SmpPresets.put(o.graphicsPreset(), GraphicsPreset.FAST);   // applies Low (and the forced values)
		if (textures) {
			mc.updateMaxMipLevel(o.mipmapLevels().get());
			mc.delayTextureReload();
		}
		return "video settings went back to Low so it doesn't happen again · you can raise them in Options → Video Settings";
	}

	// ---------------------------------------------------------------- proving a state

	private static void prove(final Minecraft mc) {
		long t = System.currentTimeMillis();
		long dt = Math.max(0, Math.min(5000, t - lastAt));   // a hidden tab draws nothing: never more than 5 s at once
		lastAt = t;
		State now = State.of(mc.options);
		if (!now.equals(lastSeen)) {
			lastSeen = now;
			provenMs = 0;
			provenSaved = false;
			return;
		}
		if (mc.level == null || mc.player == null || provenSaved) {
			return;                               // only time in a world counts
		}
		provenMs += dt;
		if (provenMs >= stableMs()) {
			provenSaved = true;
			Record r = Record.load();
			if (r == null || r.step != 0 || !now.equals(r.stable)) {
				new Record(now, 0).save();
				System.out.println("[smp] crash recover: settings proven (" + now.pack + ")");
			}
		}
	}

	private static long stableMs() {
		int test = testStableMs();
		return test > 0 ? test : STABLE_MS;
	}

	// ---------------------------------------------------------------- values

	private static void visit(final Options o) {
		if (handles.isEmpty()) {
			o.webVisitVideo(handles::put);
		}
	}

	/** Boolean false < true, numbers by value, enums by their order (reversed for particles: All is the heaviest). */
	static double rank(final String key, final String v) {
		if (v == null) {
			return Double.NaN;
		}
		if (v.equals("true") || v.equals("false")) {
			return v.equals("true") ? 1 : 0;
		}
		double r = Double.NaN;
		try {
			r = Double.parseDouble(v);
		} catch (NumberFormatException e) {
			OptionInstance<?> h = handles.get(key);
			if (h != null && h.get() instanceof Enum<?> cur) {
				for (Object c : cur.getDeclaringClass().getEnumConstants()) {
					if (((Enum<?>) c).name().equals(v)) {
						r = ((Enum<?>) c).ordinal();
					}
				}
			}
		}
		return REVERSED.contains(key) ? -r : r;
	}

	static boolean heavier(final String key, final String a, final String b) {
		double x = rank(key, a), y = rank(key, b);
		return !Double.isNaN(x) && !Double.isNaN(y) && x > y;
	}

	static String encode(final Object v) {
		return v instanceof Enum<?> e ? e.name() : String.valueOf(v);
	}

	@SuppressWarnings({"unchecked", "rawtypes"})
	private static boolean set(final OptionInstance option, final String v) {
		if (option == null) {
			return false;
		}
		Object cur = option.get();
		Object val = null;
		try {
			if (cur instanceof Integer) {
				val = Integer.valueOf(v);
			} else if (cur instanceof Double) {
				val = Double.valueOf(v);
			} else if (cur instanceof Boolean) {
				val = Boolean.valueOf(v);
			} else if (cur instanceof Enum<?> e) {
				for (Object c : e.getDeclaringClass().getEnumConstants()) {
					if (((Enum<?>) c).name().equals(v)) {
						val = c;
					}
				}
			}
		} catch (NumberFormatException e) {
			return false;
		}
		if (val == null || val.equals(cur)) {
			return false;
		}
		SmpPresets.put(option, val);              // an open options screen's widget follows; never asks (SmpHeavy)
		return true;
	}

	private static Map<String, String> map(final String... kv) {
		Map<String, String> m = new LinkedHashMap<>();
		for (int i = 0; i + 1 < kv.length; i += 2) {
			m.put(kv[i], kv[i + 1]);
		}
		return m;
	}

	/** The heavy video options, the label and the shader pack ("" = off). */
	static final class State {
		final Map<String, String> o;
		final String pack;

		State(final Map<String, String> o, final String pack) {
			this.o = o;
			this.pack = pack == null ? "" : pack;
		}

		static State of(final Options options) {
			visit(options);
			Map<String, String> m = new LinkedHashMap<>();
			for (String k : HEAVY) {
				OptionInstance<?> h = handles.get(k);
				if (h != null) {
					m.put(k, encode(h.get()));
				}
			}
			OptionInstance<?> label = handles.get(LABEL);
			if (label != null) {
				m.put(LABEL, encode(label.get()));
			}
			return new State(m, ShaderPacks.selected());
		}

		/** Something costs more than in `base`: a heavy option went up, or a pack is on that isn't base's. */
		boolean heavierThan(final State base) {
			if (!pack.isEmpty() && !pack.equals(base.pack)) {
				return true;
			}
			for (String k : HEAVY) {
				if (heavier(k, o.get(k), base.o.get(k))) {
					return true;
				}
			}
			return false;
		}

		@Override
		public boolean equals(final Object x) {
			return x instanceof State s && s.o.equals(o) && s.pack.equals(pack);
		}

		@Override
		public int hashCode() {
			return o.hashCode() * 31 + pack.hashCode();
		}

		JsonObject json() {
			JsonObject j = new JsonObject();
			j.addProperty("pack", pack);
			JsonObject m = new JsonObject();
			for (Map.Entry<String, String> e : o.entrySet()) {
				m.addProperty(e.getKey(), e.getValue());
			}
			j.add("o", m);
			return j;
		}

		static State from(final JsonObject j) {
			Map<String, String> m = new LinkedHashMap<>();
			JsonObject o = j.getAsJsonObject("o");
			if (o != null) {
				for (Map.Entry<String, com.google.gson.JsonElement> e : o.entrySet()) {
					m.put(e.getKey(), e.getValue().getAsString());
				}
			}
			return new State(m, j.has("pack") ? j.get("pack").getAsString() : "");
		}
	}

	/** localStorage {@code smp.recover}: the proven state and the step reached since. */
	static final class Record {
		final State stable;
		final int step;

		Record(final State stable, final int step) {
			this.stable = stable;
			this.step = step;
		}

		static Record load() {
			String raw = lsGet(KEY);
			if (raw == null || raw.isEmpty()) {
				return null;
			}
			try {
				JsonObject j = JsonParser.parseString(raw).getAsJsonObject();
				State s = j.has("stable") && j.get("stable").isJsonObject() ? State.from(j.getAsJsonObject("stable")) : null;
				return new Record(s, j.has("step") ? j.get("step").getAsInt() : 0);
			} catch (Throwable t) {
				System.out.println("[smp] crash recover: unreadable record, starting over: " + t);
				return null;
			}
		}

		void save() {
			JsonObject j = new JsonObject();
			if (stable != null) {
				j.add("stable", stable.json());
			}
			j.addProperty("step", step);
			lsSet(KEY, j.toString());
		}
	}

	// ---------------------------------------------------------------- the page

	/** smp-crash.js: -1 still deciding, 0 the last page closed normally, n = it died (n times in 15 min). */
	@JSBody(script = "try { var c = window.__smpCrash; return c && c.verdict ? c.verdict() : 0; } catch (e) { return 0; }")
	private static native int crashVerdict();

	/** smp-crash.js: the line joins the crash card when it's still up (one message, not two). */
	@JSBody(params = "line", script = "try { var c = window.__smpCrash; return !!(c && c.recovered && c.recovered(line)); } catch (e) { return false; }")
	private static native boolean cardSays(String line);

	/** Tests only (an automated browser): a shorter "proven". */
	@JSBody(script = "try { return navigator.webdriver ? (window.__smpRecoverStableMs | 0) : 0; } catch (e) { return 0; }")
	private static native int testStableMs();

	@JSBody(params = "k", script = "try { return window.localStorage.getItem(k); } catch (e) { return null; }")
	private static native String lsGet(String k);

	@JSBody(params = {"k", "v"}, script = "try { window.localStorage.setItem(k, v); } catch (e) {}")
	private static native void lsSet(String k, String v);
}
