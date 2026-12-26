// SMP: small icons beside other players' name tags, from several features, in the game's name-tag pass. Smp overlay.

package net.minecraft.client.web.smp;

import java.util.ArrayList;
import java.util.List;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.entity.EntityRenderer;
import net.minecraft.client.renderer.entity.state.AvatarRenderState;
import net.minecraft.client.renderer.entity.state.EntityRenderState;
import net.minecraft.network.chat.Component;
import net.minecraft.world.entity.Entity;
import net.minecraft.world.entity.player.Player;

/**
 * The one owner of EntityRenderer.webNameMark (PATCH_EDITS in client/apply_smp.py): every feature that wants an icon
 * beside another player's name tag registers a {@link Provider}; the marks are joined left to right in registration
 * order (what they're busy with, SmpActivity, then the voice mic, SmpVoiceTags) and drawn as one text one box right of the tag, with the tag's own plane, scale,
 * light and see-through rules (SubmitNodeCollection.webSubmitNameMark).
 * <p>
 * The hook is only asked while vanilla draws that tag (state.nameTag != null), so a mark is hidden whenever the name
 * tag is: sneaking (drawn dimmed and depth-tested like the tag, so hidden behind walls), invisibility, a team's
 * name-tag visibility, F1, spectators, the 64-block tag distance, and never over your own head. Providers need no
 * checks of their own for that. Keep marks one line high: a font glyph about 8 px tall (see make_voice_tags.py).
 */
public final class SmpNameMarks {
	/** A mark for this player right now, or null. Called during the world render, per visible tag: keep it cheap. */
	public interface Provider {
		Component mark(Player player, EntityRenderState state);
	}

	private static final List<Provider> PROVIDERS = new ArrayList<>();
	private static boolean installed;

	private SmpNameMarks() {
	}

	/** Register once at boot (e.g. from SmpHud.install), in the order the marks should read left to right. */
	public static void register(final Provider p) {
		PROVIDERS.add(p);
		if (!installed) {
			installed = true;
			EntityRenderer.webNameMark = SmpNameMarks::mark;
		}
	}

	static Component mark(final EntityRenderState state) {
		if (PROVIDERS.isEmpty() || !(state instanceof AvatarRenderState a)) {
			return null;
		}
		Minecraft mc = Minecraft.getInstance();
		// F1: vanilla's shouldShowName checks it too, but the name-tag pass can still hand us a state extracted before
		// the toggle (e2e 12-23: the mark stayed up under F1); one explicit check here covers every provider
		if (mc.level == null || mc.gui.hud.isHidden()) {
			return null;
		}
		Entity e = mc.level.getEntity(a.id);
		if (!(e instanceof Player p) || p == mc.player) {
			return null;
		}
		net.minecraft.network.chat.MutableComponent out = null;
		for (Provider pr : PROVIDERS) {
			Component m;
			try {
				m = pr.mark(p, state);
			} catch (RuntimeException ex) {   // one feature's bug must not take the world render down
				m = null;
			}
			if (m != null) {
				// siblings of an empty root: a mark's own font has no space, a child of it would show a missing-glyph box
				out = out == null ? Component.empty().append(m) : out.append(Component.literal(" ")).append(m);
			}
		}
		return out;
	}
}
