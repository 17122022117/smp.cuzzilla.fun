// SMP: the pictures and skins of the Browse screens (docs/BROWSE-PLAN.md). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import com.mojang.blaze3d.platform.NativeImage;
import com.mojang.renderpearl.api.textures.FilterMode;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.Iterator;
import java.util.List;
import java.util.Map;
import net.minecraft.client.Minecraft;
import net.minecraft.client.renderer.texture.SkinTextureDownloader;
import net.minecraft.resources.Identifier;
import org.teavm.jso.JSBody;
import org.teavm.jso.JSFunctor;
import org.teavm.jso.JSObject;
import org.teavm.jso.typedarrays.Int8Array;

/**
 * PNGs of our gateway as textures, only while somebody asks for them: a screen owns one of these, calls {@link #begin} at the start of a
 * frame, {@link #get} for everything it shows, {@link #end} at the end of it and {@link #free} when it closes. What wasn't asked for in a
 * frame goes, so scrolling far never fills a phone's memory; coming back takes it from the browser's own cache.
 */
final class SmpBrowsePictures {
	private static final int AT_ONCE = 4;
	private static final long AGAIN_MS = 8_000;

	private static final class Tex {
		Identifier id;
		boolean failed;
		long seen, bytes;
		/** When to ask once more, 0 = not at all. */
		long again;
	}

	private record Arrived(String url, Tex tex, byte[] png, boolean skin) {
	}

	private static int serial;
	/** Of all screens together, for the tests. */
	static int live;
	static long liveBytes;

	private final Map<String, Tex> all = new HashMap<>();
	private final List<Arrived> arrived = new ArrayList<>();
	private int fetching;
	private long frame;

	/** The texture of this PNG, null while it is on its way (or there is none: {@link #failed}). Skins stay sharp, pictures are smoothed. */
	Identifier get(final String url, final boolean skin) {
		Tex t = this.all.get(url);
		if (t == null || t.again != 0 && System.currentTimeMillis() >= t.again) {
			if (this.fetching >= AT_ONCE) {
				return null;
			}
			Tex mine = t = new Tex();
			this.all.put(url, t);
			this.fetching++;
			bytes(url, (code, data) -> {
				this.fetching--;
				if (this.all.get(url) != mine) {
					return;                                         // out of sight again, or the screen closed
				}
				if (code == 200 && data != null) {
					this.arrived.add(new Arrived(url, mine, data.copyToJavaArray(), skin));
				} else if (code == 429 || code == 503 || code == 0) {
					mine.again = System.currentTimeMillis() + AGAIN_MS;     // too many at once, or it's down: not a "no"
				} else {
					mine.failed = true;
				}
			});
		}
		t.seen = this.frame;
		return t.id;
	}

	boolean failed(final String url) {
		Tex t = this.all.get(url);
		return t != null && t.failed;
	}

	/** Two that arrived become textures: never all at once, so opening doesn't stall. */
	void begin() {
		this.frame++;
		for (int n = 0; n < 2 && !this.arrived.isEmpty(); n++) {
			Arrived a = this.arrived.remove(0);
			if (this.all.get(a.url) == a.tex) {
				unpack(a);
			}
		}
	}

	private static void unpack(final Arrived a) {
		NativeImage img = null;
		try {
			img = NativeImage.read(a.png);
			if (img.getWidth() > 640 || img.getHeight() > 360) {
				throw new IllegalStateException(img.getWidth() + " x " + img.getHeight());
			}
			if (a.skin) {
				img = SkinTextureDownloader.processLegacySkin(img, "browse");
			}
			long size = 4L * img.getWidth() * img.getHeight() * 4 / 3;   // (with its smaller levels)
			Identifier id = Identifier.fromNamespaceAndPath("smp", "browse/" + ++serial);
			SmpCarTexture tex = new SmpCarTexture("smp browse", img, a.skin ? FilterMode.NEAREST : FilterMode.LINEAR);
			img = null;                                             // (it closed it)
			Minecraft.getInstance().getTextureManager().register(id, tex);
			a.tex.id = id;
			a.tex.bytes = size;
			live++;
			liveBytes += size;
		} catch (Throwable e) {
			a.tex.failed = true;
			if (img != null) {
				img.close();
			}
			System.out.println("[smp] browse: " + a.url + ": " + e);
		}
	}

	void end() {
		this.sweep(false);
	}

	void free() {
		this.sweep(true);
		this.arrived.clear();
	}

	private void sweep(final boolean everything) {
		for (Iterator<Tex> it = this.all.values().iterator(); it.hasNext();) {
			Tex t = it.next();
			if (everything || t.seen < this.frame) {
				it.remove();
				if (t.id != null) {
					Minecraft.getInstance().getTextureManager().release(t.id);
					live--;
					liveBytes -= t.bytes;
				}
			}
		}
	}

	@JSFunctor
	interface BytesAnswer extends JSObject {
		void done(int code, Int8Array data);
	}

	/** A file of our gateway ({@code code} 0 = no connection). The browser keeps those that may be kept: the gateway says which. */
	@JSBody(params = {"url", "cb"}, script = "fetch(url, { credentials: 'same-origin' })"
		+ ".then(function (r) { return r.arrayBuffer().then(function (b) { return [r.status, new Int8Array(b)]; }); })"
		+ ".catch(function () { return [0, null]; }).then(function (a) { cb(a[0], a[1]); });")
	static native void bytes(String url, BytesAnswer cb);
}
