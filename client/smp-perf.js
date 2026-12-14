// smp.cuzzilla.fun browser settings check (owner, 2026-12-09: a friend's lag was his browser's settings). Inlined into
// index.html by client/apply_smp.py after the voice + touch scripts. Runs while the game downloads; if this browser is
// set up in a way that makes the game slow, a small card says what and how to fix it (a page can't open chrome://
// addresses, so the card shows the address with a Copy button). Never blocks playing; "don't show again" per issue.
// Checks (each only fires when it's sure, never a false alarm):
//   gpu-off   hardware acceleration off: WebGL renders in software (SwiftShader / llvmpipe / Basic Render Driver)
// Not checked: WebGPU. Our build runs on WebGL2 only (no WebGPU shaders compiled), so its flags change nothing.
//   fps-cap   Energy Saver / Battery Saver: frames come exactly every 33.3 ms (a 30 fps cap)
(function () {
	"use strict";
	if (window.__smpPerf) { return; }
	// automated browsers (the e2e suite renders in software on purpose) only get the check when a test asks for it
	if (navigator.webdriver && !window.__smpPerfTest) { window.__smpPerf = { found: function () { return []; }, shown: function () { return false; }, hide: function () {} }; return; }
	var KEY = "smp.perf.dismissed", found = [], card = null;
	var ua = navigator.userAgent || "";
	var brave = !!(navigator.brave && navigator.brave.isBrave);
	var edge = /Edg\//.test(ua), opera = /OPR\//.test(ua), firefox = /Firefox\//.test(ua);
	var chromium = !firefox && /Chrome\//.test(ua);
	// phones and tablets (review CIN-20): Android Chrome has neither of the settings pages below, Samsung Internet can't
	// open chrome:// at all, and battery saving is the phone's own setting: plain advice, no address
	var samsung = /SamsungBrowser\//.test(ua), vivaldi = /Vivaldi\//.test(ua);
	var mobile = /Android|iPhone|iPad|Mobile/.test(ua) || (function () {
		try { return matchMedia("(pointer: coarse)").matches && !matchMedia("(any-pointer: fine)").matches; } catch (e) { return false; }
	})();
	var touch = (function () { try { return matchMedia("(pointer: coarse)").matches; } catch (e) { return false; } })();
	if (samsung || vivaldi) { chromium = chromium && !mobile; }
	var scheme = brave ? "brave" : edge ? "edge" : opera ? "opera" : vivaldi ? "vivaldi" : "chrome";
	var name = brave ? "Brave" : edge ? "Edge" : opera ? "Opera" : vivaldi ? "Vivaldi" : "Chrome";

	function dismissed() { try { return JSON.parse(localStorage.getItem(KEY) || "[]"); } catch (e) { return []; } }
	function dismiss(ids) {
		try { localStorage.setItem(KEY, JSON.stringify(dismissed().concat(ids))); } catch (e) {}
	}

	// ---------------------------------------------------------------- the checks
	function renderer() {
		try {
			var c = document.createElement("canvas");
			var gl = c.getContext("webgl2") || c.getContext("webgl");
			if (!gl) { return null; }
			var ext = gl.getExtension("WEBGL_debug_renderer_info");
			var r = ext ? gl.getParameter(ext.UNMASKED_RENDERER_WEBGL) : gl.getParameter(gl.RENDERER);
			var lose = gl.getExtension("WEBGL_lose_context");
			if (lose) { lose.loseContext(); }
			return String(r || "");
		} catch (e) { return null; }
	}

	function checkGpu() {
		var r = renderer();
		// Brave Shields can mask the string: only a positive software match counts
		if (r && /swiftshader|llvmpipe|softpipe|basic render|software rasterizer/i.test(r)) {
			var cpu = r.replace(/\s*\(.*$/, "").slice(0, 40);
			if (mobile) {                        // a phone's browser decided its GPU can't be used: nothing to switch on
				found.push({ id: "gpu-off", title: "This browser can't use the phone's graphics chip",
					why: "the game is drawn by the CPU (" + cpu + "), so it will crawl",
					how: ["Try another browser on this phone (Chrome, Firefox or Safari), or play on a computer"], addr: "" });
				return;
			}
			found.push({ id: "gpu-off", title: "Hardware acceleration is off",
				why: "the game is drawn by the CPU (" + cpu + "), so it will crawl",
				how: firefox ? ["Settings → General → Performance: tick “Use hardware acceleration when available”, restart Firefox"]
					: ["Open this address and turn on “Use graphics acceleration when available”, then relaunch " + name],
				addr: firefox ? "" : scheme + "://settings/system" });
		}
	}

	function checkFpsCap() {
		// 2 s of frames while the page waits on the download: a power-saving cap shows as intervals of exactly 33.3 ms
		// (a busy main thread gives ragged ones instead, so this doesn't fire just because the machine is loading)
		return new Promise(function (done) {
			if (document.hidden) { done(); return; }
			var t = [], start = performance.now();
			function frame(now) {
				t.push(now);
				if (now - start < 2000) { requestAnimationFrame(frame); return; }
				var d = [];
				for (var i = 1; i < t.length; i++) { d.push(t[i] - t[i - 1]); }
				var capped = d.filter(function (x) { return x > 31.5 && x < 35.5; }).length;
				if (d.length >= 30 && capped / d.length > 0.85) {
					var desk = chromium && !mobile;
					found.push({ id: "fps-cap", title: "Power saving caps the game at 30 fps",
						why: (desk ? name + "'s Energy Saver" : "battery saver") + " halves the frame rate",
						how: desk ? ["Open this address and turn Energy Saver off (or set it to only when unplugged and plug in)"]
							: mobile ? ["turn off the phone's Battery Saver / Low Power Mode, or plug it in"]
							: ["turn off the battery / power saving mode, or plug in"],
						addr: desk ? scheme + "://settings/performance" : "" });
				}
				done();
			}
			requestAnimationFrame(frame);
		});
	}

	// ---------------------------------------------------------------- the card
	function el(tag, css, text) {
		var e = document.createElement(tag);
		if (css) { e.style.cssText = css + (tag === "button" && touch ? ";min-height:40px;padding-left:14px;padding-right:14px" : ""); }
		if (text) { e.textContent = text; }
		return e;
	}

	function show(items) {
		card = el("div", "position:fixed;left:50%;bottom:24px;transform:translateX(-50%);z-index:1002;max-width:min(560px,calc(100vw - 32px));" +
			"box-sizing:border-box;background:rgba(5,6,7,0.92);border:1px solid #4f7a52;border-radius:6px;padding:14px 16px;" +
			"font:14px/1.45 system-ui,sans-serif;color:#e9ecef;pointer-events:auto");
		card.id = "smp-perf";
		card.setAttribute("role", "status");
		card.appendChild(el("div", "color:#8fd19e;font-weight:600;margin-bottom:6px", "▚ this browser could run the game faster"));
		items.forEach(function (it) {
			var box = el("div", "margin:8px 0");
			box.setAttribute("data-issue", it.id);
			box.appendChild(el("div", "font-weight:600", it.title));
			box.appendChild(el("div", "color:#9aa3a8", it.why));
			it.how.forEach(function (h) { box.appendChild(el("div", "", h)); });
			if (it.addr) {
				var row = el("div", "display:flex;gap:8px;align-items:center;margin-top:4px;flex-wrap:wrap");
				var code = el("code", "background:#11161a;border-radius:4px;padding:3px 6px;user-select:all;word-break:break-all", it.addr);
				var copy = el("button", "background:#4f7a52;color:#e9ecef;border:0;border-radius:4px;padding:4px 10px;cursor:pointer", "Copy");
				copy.type = "button";
				copy.addEventListener("click", function () {
					var ok = function () { copy.textContent = "Copied: paste it in the address bar"; };
					try { navigator.clipboard.writeText(it.addr).then(ok, function () { copy.textContent = "select it and copy"; }); }
					catch (e) { copy.textContent = "select it and copy"; }
				});
				row.appendChild(code); row.appendChild(copy);
				box.appendChild(row);
			}
			card.appendChild(box);
		});
		var bar = el("div", "display:flex;gap:8px;justify-content:flex-end;margin-top:8px");
		var later = el("button", "background:none;color:#9aa3a8;border:1px solid #9aa3a8;border-radius:4px;padding:4px 10px;cursor:pointer", "Not now");
		var never = el("button", "background:none;color:#9aa3a8;border:0;padding:4px 10px;cursor:pointer;text-decoration:underline", "Don't show again");
		later.type = never.type = "button";
		later.addEventListener("click", hide);
		never.addEventListener("click", function () { dismiss(items.map(function (i) { return i.id; })); hide(); });
		bar.appendChild(never); bar.appendChild(later);
		card.appendChild(bar);
		document.body.appendChild(card);
		// in the world the mouse belongs to the game: the card goes once the game grabs it
		document.addEventListener("pointerlockchange", function () { if (document.pointerLockElement) { hide(); } });
	}

	function hide() {
		if (card && card.parentNode) { card.parentNode.removeChild(card); }
		card = null;
	}

	function run() {
		checkGpu();
		checkFpsCap().then(function () {
			var skip = dismissed();
			var todo = found.filter(function (f) { return skip.indexOf(f.id) < 0; });
			// software rendering explains everything else: say only that
			if (todo.some(function (f) { return f.id === "gpu-off"; })) { todo = todo.filter(function (f) { return f.id === "gpu-off"; }); }
			if (todo.length && !document.pointerLockElement) { show(todo); }
		});
	}

	window.__smpPerf = { found: function () { return found.slice(); }, shown: function () { return !!card; }, hide: hide,
		mobile: function () { return mobile; } };
	if (document.readyState === "loading") { document.addEventListener("DOMContentLoaded", run); } else { run(); }
})();
