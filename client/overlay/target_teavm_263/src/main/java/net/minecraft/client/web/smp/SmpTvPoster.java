// SMP: a video's still picture, for TVs that aren't playing here and for the TV's page. Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.platform.NativeImage;
import java.util.LinkedHashMap;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.DynamicTexture;
import net.minecraft.resources.Identifier;
import org.teavm.jso.JSBody;
import org.teavm.jso.typedarrays.Int8Array;

/** YouTube's own thumbnail (i.ytimg.com, no cookies sent), asked for only after the player said yes to YouTube. */
final class SmpTvPoster {
	/** Its texture, and its average colour (the glow around the TV). */
	record Poster(Identifier id, int color) {}

	static final int W = 320, H = 180;
	private static final int SLOTS = 12;
	private static final DynamicTexture[] textures = new DynamicTexture[SLOTS];
	private static final Map<String, Poster> have = new LinkedHashMap<>(16, 0.75f, true);

	private SmpTvPoster() {}

	/** The picture, or null while it is on its way (which this call starts) or when there is none. */
	static Poster get(final String video) {
		Poster p = have.get(video);
		if (p != null || !video.matches("[A-Za-z0-9_-]{11}")) {
			return p;
		}
		Int8Array px = ask(video);
		if (px == null || px.getLength() != W * H * 4) {
			return null;
		}
		int slot = have.size();
		if (slot >= SLOTS) {
			String oldest = have.keySet().iterator().next();
			slot = Integer.parseInt(have.remove(oldest).id.getPath().substring("tv/still_".length()));
		}
		NativeImage img = new NativeImage(W, H, false);
		long r = 0, g = 0, b = 0;
		for (int i = 0; i < W * H; i++) {
			int cr = px.get(i * 4) & 255, cg = px.get(i * 4 + 1) & 255, cb = px.get(i * 4 + 2) & 255;
			img.setPixel(i % W, i / W, 0xFF000000 | cr << 16 | cg << 8 | cb);
			r += cr;
			g += cg;
			b += cb;
		}
		Identifier id = Identifier.fromNamespaceAndPath("smp", "tv/still_" + slot);
		if (textures[slot] == null) {
			textures[slot] = new DynamicTexture(() -> "smp tv still", img);
			Minecraft.getInstance().getTextureManager().register(id, textures[slot]);
		} else {
			textures[slot].setPixels(img);
			textures[slot].upload();
		}
		// the average of a picture is a muddy grey: lift it so its strongest colour is full
		double k = 255.0 * W * H / Math.max(1, Math.max(r, Math.max(g, b)));
		int n = W * H;
		p = new Poster(id, 0xFF000000 | (int) (r / n * k) << 16 | (int) (g / n * k) << 8 | (int) (b / n * k));
		have.put(video, p);
		return p;
	}

	@JSBody(params = "id", script = "var T = window.__smpTvStills || (window.__smpTvStills = {}), t = T[id];"
		+ "if (!t) { t = T[id] = {}; var i = new Image(); i.crossOrigin = 'anonymous'; i.referrerPolicy = 'no-referrer';"
		+ "  i.onload = function () { try { var c = document.createElement('canvas'); c.width = 320; c.height = 180; var x = c.getContext('2d');"
		+ "    x.drawImage(i, 0, 0, 320, 180); var d = x.getImageData(0, 0, 320, 180).data; t.px = new Int8Array(d.buffer, d.byteOffset, d.byteLength); } catch (e) {} };"
		+ "  i.src = 'https://i.ytimg.com/vi/' + id + '/mqdefault.jpg'; }"
		+ "var p = t.px || null; if (p) { delete T[id]; } return p;")
	private static native Int8Array ask(String id);
}
