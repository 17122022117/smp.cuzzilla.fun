// SMP lockdown for webcraft (https://github.com/chiikabu/webcraft). Part of the smp overlay, not upstream.

package net.minecraft.client.web.smp;

import net.minecraft.client.Minecraft;
import org.teavm.jso.JSBody;
import org.teavm.jso.JSFunctor;
import org.teavm.jso.JSObject;
import org.teavm.jso.typedarrays.Int8Array;

/**
 * Screenshot gallery (owner, 2026-12-07): F2 still saves the PNG to this device as always (WebScreenshot), and in a
 * world it also opens {@link SmpGalleryScreen}: "post this to the gallery?" with a caption. Posting sends a PNG
 * (at most 1920 wide) to the gateway's /gallery/upload with the login cookie; the gateway re-encodes it, the gallery
 * page is members-only, and the bot says "X posted a screenshot" in the Discord. Nothing is sent unless they press Post.
 */
public final class SmpGallery {
	private SmpGallery() {
	}

	/** One captured screenshot waiting for the player's answer. {@code file}: on iPhone / iPad, the PNG being prepared
	 *  for the window's "Save to Photos" (null elsewhere: there it was downloaded already). */
	record Shot(int width, int height, byte[] rgba, boolean debugShown, JSObject file) {
	}

	// ------------------------------------------------------------------ F2 itself
	// webcraft's screenshot reads the main render target on the tick after F2, but by then the frame was presented and
	// the target invalidated (GlCommandEncoder.presentTexture, glInvalidateFramebuffer: a tile-GPU saving), so every
	// F2 picture came out black (upstream bug, seen with a real GPU too). Instead F2 marks a capture as pending and the
	// next present reads the finished frame right before it's invalidated (hook in presentTexture, apply_smp.py).
	private static String pendingName;
	private static java.util.function.Consumer<net.minecraft.network.chat.Component> pendingDone;

	/** WebScreenshot.save: drop the (black) image, take the next presented frame instead.
	 *  False on WebGPU (webcraft's own path then). */
	public static boolean capture(final String name, final com.mojang.blaze3d.platform.NativeImage image,
			final java.util.function.Consumer<net.minecraft.network.chat.Component> done) {
		if (com.mojang.blaze3d.webgpu.WebGpuBackend.live()) {
			return false;                                  // the WebGL present path below isn't used on WebGPU
		}
		try {
			image.close();
		} catch (Throwable ignored) {
		}
		pendingName = name;
		pendingDone = done;
		return true;
	}

	private static long requestedAt;
	private static boolean fromButton;

	/**
	 * The touch Screenshot button (owner 2026-12-14, iPhone: "it does nothing"): starts the capture itself instead of a
	 * synthetic F2 press, says so on screen, and says so again if no frame came (so a phone that can't is never silent).
	 */
	static void request() {
		Minecraft mc = Minecraft.getInstance();
		if (pendingName != null || mc.gui == null || mc.gui.hud == null) {
			return;
		}
		if (com.mojang.blaze3d.webgpu.WebGpuBackend.live()) {
			mc.gui.hud.setOverlayMessage(net.minecraft.network.chat.Component.literal("screenshots don't work with WebGPU yet"), false);
			return;
		}
		pendingName = fileName();
		pendingDone = c -> mc.execute(() -> mc.gui.hud.getChat().addClientSystemMessage(c));
		requestedAt = System.currentTimeMillis();
		fromButton = true;
		// no "taking a screenshot…" line: it showed up in the picture (owner 2026-12-14); the window opening is the answer
	}

	/** Every frame (SmpHud.frame): a button capture that never got its frame is reported, not left hanging. */
	static void checkRequest() {
		if (pendingName == null || !fromButton || System.currentTimeMillis() - requestedAt < 2000) {
			return;
		}
		pendingName = null;
		pendingDone = null;
		fromButton = false;
		Minecraft mc = Minecraft.getInstance();
		if (mc.gui != null && mc.gui.hud != null) {
			mc.gui.hud.setOverlayMessage(net.minecraft.network.chat.Component.literal("the screenshot didn't work: no frame came (tell the owner)"), false);
		}
	}

	@JSBody(script = "var d = new Date(), p = function (n) { return (n < 10 ? '0' : '') + n; };"
		+ "return d.getFullYear() + '-' + p(d.getMonth() + 1) + '-' + p(d.getDate()) + '_' + p(d.getHours()) + '.'"
		+ " + p(d.getMinutes()) + '.' + p(d.getSeconds()) + '.png';")
	private static native String fileName();

	/** presentTexture asks every frame: is a screenshot waiting for this frame? */
	public static boolean wantsFrame() {
		return pendingName != null;
	}

	/** presentTexture, with the frame's framebuffer bound for reading: read it, save the PNG, offer the gallery. */
	public static void frame(final int width, final int height) {
		String name = pendingName;
		java.util.function.Consumer<net.minecraft.network.chat.Component> done = pendingDone;
		pendingName = null;
		pendingDone = null;
		fromButton = false;
		if (name == null || width <= 0 || height <= 0) {
			return;
		}
		byte[] rgba = new byte[width * height * 4];
		java.nio.ByteBuffer buf = org.lwjgl.system.MemoryUtil.memAlloc(rgba.length);
		try {
			com.mojang.renderpearl.backend.opengl.GlStateManager._pixelStore(3333, 4);     // PACK_ALIGNMENT
			com.mojang.renderpearl.backend.opengl.GlStateManager._pixelStore(3330, 0);     // PACK_ROW_LENGTH
			com.mojang.renderpearl.backend.opengl.GlApi.glReadPixels(0, 0, width, height, 6408, 5121, buf);
			java.nio.ByteBuffer src = buf.duplicate();
			int row = width * 4;
			for (int y = 0; y < height; y++) {                 // GL rows start at the bottom; flipped straight out of the
				src.position((height - 1 - y) * row);           // native buffer, no third full-frame copy (review COVL-14)
				src.get(rgba, y * row, row);
			}
			for (int i = 3; i < rgba.length; i += 4) {
				rgba[i] = (byte) 0xFF;                        // opaque, like vanilla screenshots
			}
		} catch (Throwable t) {
			if (done != null) {
				done.accept(net.minecraft.network.chat.Component.translatable("screenshot.failure", String.valueOf(t)));
			}
			return;
		} finally {
			org.lwjgl.system.MemoryUtil.memFree(buf);
		}
		try {
			Int8Array drawn = withControls(width, height, Int8Array.copyFromJavaArray(rgba));
			if (drawn != null) {
				rgba = drawn.copyToJavaArray();
			}
		} catch (Throwable ignored) {
			// the picture without the buttons, then
		}
		if (Minecraft.getInstance().level != null && ios()) {
			// iPhone / iPad (owner 2026-12-14, video): a download opens Safari's full-screen preview over the page and
			// the connection drops before the post window can be used. No download there while connected: the window
			// offers "Save to Photos" (the iOS share sheet, which slides over the page instead of leaving it).
			offer(width, height, rgba);
			return;
		}
		saved = error -> {                                  // held until it runs (see SmpGalleryScreen.answer)
			saved = null;
			if (done == null) {
				return;
			}
			done.accept(error.isEmpty()
				? net.minecraft.network.chat.Component.translatable("screenshot.success",
					net.minecraft.network.chat.Component.literal(name).withStyle(net.minecraft.ChatFormatting.UNDERLINE))
				: net.minecraft.network.chat.Component.translatable("screenshot.failure", error));
		};
		download(name, width, height, Int8Array.copyFromJavaArray(rgba), saved);
		offer(width, height, rgba);
	}

	private static Saved saved;

	@JSFunctor
	interface Saved extends JSObject {
		void complete(String error);
	}

	/** The local copy (what F2 always did): a PNG download, same as webcraft's WebScreenshot. */
	@JSBody(params = {"name", "width", "height", "data", "done"}, script = ""
		+ "try {"
		+ "  var c = document.createElement('canvas'); c.width = width; c.height = height;"
		+ "  c.getContext('2d').putImageData(new ImageData(new Uint8ClampedArray(data.buffer, data.byteOffset, data.byteLength), width, height), 0, 0);"
		+ "  c.toBlob(function (blob) {"
		+ "    if (!blob) { done('browser PNG encoder returned no data'); return; }"
		+ "    var url = URL.createObjectURL(blob), a = document.createElement('a');"
		+ "    a.href = url; a.download = name; a.style.display = 'none'; document.body.appendChild(a); a.click();"
		+ "    setTimeout(function () { document.body.removeChild(a); URL.revokeObjectURL(url); }, 1000);"
		+ "    done('');"
		+ "  }, 'image/png');"
		+ "} catch (e) { done(String(e && e.message ? e.message : e)); }")
	private static native void download(String name, int width, int height, Int8Array data, Saved done);

	/**
	 * The touch controls are page elements over the game, not in its frame (owner 2026-12-14: "show the mobile
	 * controls in the screenshot"). Drawn onto the picture as they look: the box (background, border, round or
	 * square, opacity) and the icon's SVG paths (Path2D: synchronous, no image loading). Null when no touch controls
	 * are showing (a PC, a touchscreen laptop with its mouse in use).
	 */
	@JSBody(params = {"width", "height", "data"}, script = ""
		+ "var root = document.getElementById('smp-touch'), game = document.getElementById('game_frame');"
		+ "if (!root || !game || !root.classList.contains('st-on')) { return null; }"
		+ "var g = game.getBoundingClientRect(); if (g.width < 1 || g.height < 1) { return null; }"
		+ "var sx = width / g.width, sy = height / g.height;"
		+ "var els = root.querySelectorAll('.st-b, .st-joy, .st-knob'), any = false;"
		+ "var c = document.createElement('canvas'); c.width = width; c.height = height;"
		+ "var x = c.getContext('2d');"
		+ "x.putImageData(new ImageData(new Uint8ClampedArray(data.buffer, data.byteOffset, data.byteLength), width, height), 0, 0);"
		+ "var alpha = function (e) { var a = 1; for (; e && e !== document.body; e = e.parentElement) {"
		+ "  var s = getComputedStyle(e); if (s.display === 'none' || s.visibility === 'hidden') { return 0; }"
		+ "  a *= parseFloat(s.opacity); } return a; };"
		+ "for (var i = 0; i < els.length; i++) {"
		+ "  var e = els[i], r = e.getBoundingClientRect(), a = alpha(e);"
		+ "  if (a <= 0.01 || r.width < 1 || r.height < 1) { continue; }"
		+ "  any = true;"
		+ "  var s = getComputedStyle(e), L = (r.left - g.left) * sx, T = (r.top - g.top) * sy, W = r.width * sx, H = r.height * sy;"
		+ "  var round = parseFloat(s.borderTopLeftRadius) >= Math.min(r.width, r.height) / 2 - 1 || /%/.test(s.borderTopLeftRadius) && parseFloat(s.borderTopLeftRadius) >= 50;"
		+ "  var shape = function (inset) { x.beginPath();"
		+ "    if (round) { x.ellipse(L + W / 2, T + H / 2, Math.max(0, W / 2 - inset), Math.max(0, H / 2 - inset), 0, 0, Math.PI * 2); }"
		+ "    else { x.rect(L + inset, T + inset, W - 2 * inset, H - 2 * inset); } };"
		+ "  x.save(); x.globalAlpha = a;"
		+ "  shape(0); x.fillStyle = s.backgroundColor; x.fill();"
		+ "  var bw = parseFloat(s.borderTopWidth) || 0;"
		+ "  if (bw > 0 && s.borderTopStyle !== 'none') { shape(bw * sx / 2); x.lineWidth = bw * sx; x.strokeStyle = s.borderTopColor; x.stroke(); }"
		+ "  var svg = e.querySelector(':scope > svg');"
		+ "  if (svg) {"
		+ "    var b = svg.getBoundingClientRect(), k = b.width * sx / 16;"
		+ "    x.translate((b.left - g.left) * sx, (b.top - g.top) * sy); x.scale(k, k);"
		+ "    var ps = svg.querySelectorAll('path');"
		+ "    for (var j = 0; j < ps.length; j++) {"
		+ "      var p = ps[j], ps2 = getComputedStyle(p), d = new Path2D(p.getAttribute('d') || '');"
		+ "      if (ps2.fill && ps2.fill !== 'none') { x.fillStyle = ps2.fill; x.fill(d); }"
		+ "      if (ps2.stroke && ps2.stroke !== 'none') { x.lineWidth = parseFloat(ps2.strokeWidth) || 1; x.strokeStyle = ps2.stroke; x.stroke(d); }"
		+ "    }"
		+ "  }"
		+ "  x.restore();"
		+ "}"
		+ "if (!any) { return null; }"
		+ "var out = x.getImageData(0, 0, width, height).data;"
		+ "return new Int8Array(out.buffer, out.byteOffset, out.byteLength);")
	static native Int8Array withControls(int width, int height, Int8Array data);

	/** iPhone, iPad (iPadOS says "Macintosh" but has a touch screen), and every iOS browser (all WebKit). Read each
	 *  time, not cached (the e2e test pretends to be an iPhone mid-session). */
	@JSBody(script = "var u = navigator.userAgent || '';"
		+ "return /iPhone|iPad|iPod/.test(u) || (/Macintosh/.test(u) && (navigator.maxTouchPoints | 0) > 1);")
	static native boolean ios();

	/** Encode the PNG ahead of time: the share sheet must open straight from the tap (a user gesture), and waiting for
	 *  toBlob there would use the gesture up. {file, failed, sharing, armed, late}. */
	@JSBody(params = {"width", "height", "data", "name"}, script = ""
		+ "var job = { file: null, failed: false, sharing: false, armed: false, late: '' };"
		+ "try {"
		+ "  var c = document.createElement('canvas'); c.width = width; c.height = height;"
		+ "  c.getContext('2d').putImageData(new ImageData(new Uint8ClampedArray(data.buffer, data.byteOffset, data.byteLength), width, height), 0, 0);"
		+ "  c.toBlob(function (blob) {"
		+ "    if (!blob) { job.failed = true; return; }"
		+ "    try { job.file = new File([blob], name, { type: 'image/png' }); } catch (e) { job.failed = true; }"
		+ "  }, 'image/png');"
		+ "} catch (e) { job.failed = true; }"
		+ "return job;")
	static native JSObject prepare(int width, int height, Int8Array data, String name);

	/**
	 * "Save to Photos": open the share sheet with the PNG. The game sees a tap a frame after the browser does; if iOS
	 * says that was too late (NotAllowedError), the next tap anywhere opens the sheet straight from the touch itself
	 * (armed for 15 s; the window asks for one more tap). Answers one of wait, saved, cancel, denied, unsupported,
	 * error, busy (a sheet is already up: that tap was the armed one). Polled: {done, result}.
	 */
	@JSBody(params = "job", script = ""
		+ "var st = { done: false, result: '' };"
		+ "var fin = function (r) { st.result = r; st.done = true; };"
		+ "try {"
		+ "  if (job.sharing) { fin('busy'); return st; }"
		+ "  if (!job.file) { fin(job.failed ? 'error' : 'wait'); return st; }"
		+ "  var data = { files: [job.file] };"
		+ "  if (!navigator.share || !navigator.canShare || !navigator.canShare(data)) { fin('unsupported'); return st; }"
		+ "  var go = function (done) {"
		+ "    job.sharing = true;"
		+ "    navigator.share(data).then(function () { job.sharing = false; done('saved'); }, function (e) {"
		+ "      job.sharing = false; var n = e && e.name;"
		+ "      done(n === 'AbortError' ? 'cancel' : n === 'NotAllowedError' ? 'denied' : 'error'); });"
		+ "  };"
		+ "  go(function (r) {"
		+ "    if (r === 'denied') {"
		+ "      job.armed = true;"
		+ "      var h = function () {"
		+ "        document.removeEventListener('pointerup', h, true);"
		+ "        if (!job.armed) { return; }"
		+ "        job.armed = false;"
		+ "        go(function (r2) { job.late = r2; });"
		+ "      };"
		+ "      document.addEventListener('pointerup', h, true);"
		+ "      setTimeout(function () { job.armed = false; document.removeEventListener('pointerup', h, true); }, 15000);"
		+ "    }"
		+ "    fin(r);"
		+ "  });"
		+ "} catch (e) { fin('error'); }"
		+ "return st;")
	static native JSObject share(JSObject job);

	/** A share opened by the armed tap: its answer ('' until then; read once). */
	@JSBody(params = "job", script = "var r = String(job.late || ''); job.late = ''; return r;")
	static native String lateShare(JSObject job);

	@JSBody(params = "job", script = "return String(job.result || '');")
	static native String result(JSObject job);

	/** The post window for a captured frame (also reachable from tests). */
	public static void offer(final int width, final int height, final byte[] rgba) {
		Minecraft mc = Minecraft.getInstance();
		if (mc == null || mc.level == null || width < 16 || height < 16 || rgba == null
			|| rgba.length < width * height * 4) {
			return;                                        // menus, the boot screen: just the download
		}
		boolean debug;
		try {
			debug = mc.getDebugOverlay().showDebugScreen();  // F3 open: coordinates are in the picture
		} catch (Throwable t) {
			debug = false;
		}
		Shot shot = new Shot(width, height, rgba, debug,
			ios() ? prepare(width, height, Int8Array.copyFromJavaArray(rgba), fileName()) : null);
		mc.execute(() -> {
			if (mc.level == null || mc.gui.screen() instanceof SmpGalleryScreen) {
				return;                                    // left the world meanwhile, or already asking
			}
			mc.gui.setScreen(new SmpGalleryScreen(mc.gui.screen(), shot));
		});
	}

	/** Which server this page plays on (the gallery shows "season 0" / "kitpvp arena" under a picture). */
	@JSBody(script = "var p = location.pathname; return p.indexOf('/season0/') === 0 ? 'season0'"
		+ " : p.indexOf('/kitpvp/') === 0 ? 'kitpvp' : p.indexOf('/fps/') === 0 ? 'fps' : p.indexOf('/race/') === 0 ? 'race' : p.indexOf('/plots/') === 0 ? 'plots' : p.indexOf('/brawl/') === 0 ? 'brawl' : 'smp';")
	static native String server();

	/** Encode the pixels as PNG (scaled to ≤ 1920 wide; the gateway stores 1920 at most) and POST them. Returns a job
	 *  object the window polls each tick ({@link #finished}): a JS→Java callback from the fetch promise never arrived
	 *  in the e2e test (the response did), polling has no such gap. */
	@JSBody(params = {"width", "height", "data", "caption", "server"}, script = ""
		+ "var job = { done: false, status: 0, text: '' };"
		+ "var cb = function (s, t) { job.status = s; job.text = t || ''; job.done = true; };"
		+ "try {"
		+ "  var bytes = new Uint8ClampedArray(data.buffer, data.byteOffset, data.byteLength);"
		+ "  var src = document.createElement('canvas'); src.width = width; src.height = height;"
		+ "  src.getContext('2d').putImageData(new ImageData(bytes, width, height), 0, 0);"
		+ "  var out = src;"
		+ "  if (width > 1920) {"
		+ "    out = document.createElement('canvas'); out.width = 1920; out.height = Math.round(height * 1920 / width);"
		+ "    var g = out.getContext('2d'); g.imageSmoothingQuality = 'high'; g.drawImage(src, 0, 0, out.width, out.height);"
		+ "  }"
		+ "  out.toBlob(function (blob) {"
		+ "    if (!blob) { cb(0, ''); return; }"
		// a half-open connection never answers: give up after 30 s so the window can't hang (review COVL-8)
		+ "    var sig = typeof AbortSignal !== 'undefined' && AbortSignal.timeout ? AbortSignal.timeout(30000) : undefined;"
		+ "    fetch('/gallery/upload', { method: 'POST', credentials: 'same-origin', body: blob, signal: sig,"
		+ "      headers: { 'Content-Type': 'image/png', 'X-Caption': encodeURIComponent(caption), 'X-Server': server } })"
		+ "    .then(function (r) { return r.text().then(function (t) { cb(r.status, t); }); }, function () { cb(0, ''); });"
		+ "  }, 'image/png');"
		+ "} catch (e) { cb(0, ''); }"
		+ "return job;")
	static native JSObject upload(int width, int height, Int8Array data, String caption, String server);

	/** An upload whose window closed (Esc while posting, a death screen, a container): its answer goes to chat. */
	static JSObject orphan;

	/** Every frame (SmpHud.frame): report an orphaned upload once it answers. */
	static void reportOrphan() {
		if (orphan == null || !finished(orphan)) {
			return;
		}
		int code = status(orphan);
		orphan = null;
		net.minecraft.client.Minecraft mc = net.minecraft.client.Minecraft.getInstance();
		if (mc.gui == null || mc.gui.hud == null) {
			return;
		}
		mc.gui.hud.getChat().addClientSystemMessage(code == 200 ? posted()
			: net.minecraft.network.chat.Component.literal("▚ ").withColor(0xe07a5f)
				.append(net.minecraft.network.chat.Component.literal("your screenshot didn't reach the gallery (F2 to try again)")
					.withColor(0xe9ecef)));
	}

	static net.minecraft.network.chat.Component posted() {
		return net.minecraft.network.chat.Component.literal("▚ ").withColor(0x8fd19e)
			.append(net.minecraft.network.chat.Component.literal("posted to the gallery").withColor(0xe9ecef))
			.append(net.minecraft.network.chat.Component.literal(" · everyone in the Discord can see it").withColor(0x9aa3a8));
	}

	@JSBody(params = "job", script = "return !!job.done;")
	static native boolean finished(JSObject job);

	@JSBody(params = "job", script = "return job.status | 0;")
	static native int status(JSObject job);

	@JSBody(params = "job", script = "return String(job.text || '');")
	static native String text(JSObject job);
}
