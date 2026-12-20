// SMP lockdown for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.google.gson.JsonElement;
import com.google.gson.JsonObject;
import java.util.Map;

/** SmpGunActions.Timing from the server's spec (gun-actions.yml, written by tools/guns_pack.py). */
final class SmpGunTiming {
	private SmpGunTiming() {
	}

	private static long ms(final JsonObject o, final String key, final long dflt) {
		return o.has(key) ? o.get(key).getAsLong() : dflt;
	}

	static SmpGunActions.Timing parse(final JsonObject o) {
		SmpGunActions.Timing t = new SmpGunActions.Timing();
		t.bolt = o.has("bolt") ? o.get("bolt").getAsString() : t.bolt;
		t.draw = ms(o, "draw", t.draw);
		t.putAway = ms(o, "put_away", t.putAway);
		t.aim = ms(o, "aim", t.aim);
		t.sprint = ms(o, "sprint", t.sprint);
		t.kick = ms(o, "kick", t.kick);
		t.boltMs = ms(o, "bolt_ms", t.boltMs);
		t.boltFeed = ms(o, "bolt_feed", t.boltMs);
		t.charge = ms(o, "charge", 0);
		t.exitAimOnReload = o.has("exit_aim_on_reload") && o.get("exit_aim_on_reload").getAsBoolean();
		if (o.has("reload")) {
			for (Map.Entry<String, JsonElement> e : o.getAsJsonObject("reload").entrySet()) {
				t.reload.put(e.getKey(), e.getValue().getAsDouble());
			}
		}
		return t;
	}
}
