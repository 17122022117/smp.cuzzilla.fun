// The one foreign frame this page can have: YouTube's own embedded player, behind the game canvas (docs/TV-PLAN.md).
// smp overlay, not upstream. Inlined by client/apply_smp.py as the page's very first script, because the script after it
// (upstream's account vault) takes frames away from everything that runs later. That stays so: this keeps the browser's
// own functions to itself and gives out six calls. None takes an address, none returns the frame or its window.
//   open(id, seconds)  a new player for this video (11 characters, checked); the old one goes
//   close()
//   say(what, number)  play pause seek(s) volume(0-100) mute unmute rate(0.25-2)
//   pin(css, w, h, m)  where it is: a matrix3d; its own size in px; 0 hidden, 1 behind the canvas, 2 in front, 3 in front and
//                      it takes taps (iOS starts a video only by a tap on the player itself)
//   read()             "id|ready|state|seconds|measured at (performance.now)|rate|length|volume|muted|error|refused|loaded|presses"
//                      refused: the browser wouldn't let it start with sound; loaded: some of the film is there; presses: clicks,
//                      taps and keys on this page so far (each of them lets sound start)
//   seen(n)            for the game's test probe only: messages taken and refused so far
(function () {
	"use strict";
	var HOST = "https://www.youtube-nocookie.com", call = Function.prototype.call;
	var bind = function (f) { return call.bind(f); };
	var make = bind(document.createElement), put = bind(Node.prototype.insertBefore), drop = bind(Element.prototype.remove);
	var attr = bind(Element.prototype.setAttribute), rect = bind(Element.prototype.getBoundingClientRect);
	var get = function (proto, name) { return bind(Object.getOwnPropertyDescriptor(proto, name).get); };
	var win = get(HTMLIFrameElement.prototype, "contentWindow"), style = get(HTMLElement.prototype, "style");
	var from = get(MessageEvent.prototype, "source"), data = get(MessageEvent.prototype, "data"), origin = get(MessageEvent.prototype, "origin");
	var parse = JSON.parse, text = JSON.stringify, clock = performance.now.bind(performance), warn = console.warn.bind(console), every = setInterval.bind(window);
	var FN = { play: "playVideo", pause: "pauseVideo", seek: "seekTo", volume: "setVolume", mute: "mute", unmute: "unMute", rate: "setPlaybackRate" };
	var frame = null, canvas = null, css = "", mode = -1, w = 0, h = 0, s = null, taken = 0, refused = 0, presses = 0;

	var fresh = function (id) { return { id: id, ready: 0, state: -1, t: 0, at: 0, rate: 1, length: 0, volume: 100, muted: 0, error: 0, refused: 0, loaded: 0 }; };
	var post = function (o) {
		var to = frame && win(frame);
		if (!to) { return; }
		o.id = 1; o.channel = "widget";
		to.postMessage(text(o), HOST);
	};
	var num = function (v, lo, hi, old) { return typeof v === "number" && v >= lo && v <= hi ? v : old; };

	window.addEventListener("message", function (e) {
		if (!frame || from(e) !== win(frame)) { return; }
		var d = data(e), m = null;
		if (origin(e) !== HOST || typeof d !== "string" || d.length > 65536) { refused++; return; }
		try { m = parse(d); } catch (x) { m = null; }
		if (!m || typeof m !== "object") { refused++; return; }
		taken++;
		if (m.event === "onError") {
			// 999: it gave no number of its own (never one of YouTube's: 5 is, and means something else). What it really said is in the console
			s.error = num(m.info, 1, 998, 999);
			warn("[smp] tv: YouTube error " + String(text(m.info)).slice(0, 120) + " for " + s.id);
			return;
		}
		if (m.event === "onAutoplayBlocked") { s.refused = 1; return; }
		if (m.event === "onStateChange") { s.state = num(m.info, -1, 5, s.state); return; }
		var i = m.info;
		if (!i || typeof i !== "object") { return; }
		if (m.event === "initialDelivery" || m.event === "infoDelivery") { s.ready = 1; }
		s.state = num(i.playerState, -1, 5, s.state);
		s.rate = num(i.playbackRate, 0.1, 4, s.rate);
		s.length = num(i.duration, 0, 1e6, s.length);
		s.volume = num(i.volume, 0, 100, s.volume);
		if (num(i.videoLoadedFraction, 0, 1, 0) > 0) { s.loaded = 1; }
		if (typeof i.muted === "boolean") { s.muted = i.muted ? 1 : 0; }
		if (typeof i.currentTime === "number" && i.currentTime >= 0 && i.currentTime < 1e6) { s.t = i.currentTime; s.at = clock(); }
	});

	// the player answers once it is told that somebody listens; before its own script runs that message is lost
	every(function () {
		if (!frame || s.ready) { return; }
		post({ event: "listening" });
		post({ event: "command", func: "addEventListener", args: ["onStateChange"] });
		post({ event: "command", func: "addEventListener", args: ["onError"] });
		post({ event: "command", func: "addEventListener", args: ["onAutoplayBlocked"] });
	}, 250);

	["pointerdown", "touchend", "keydown"].forEach(function (k) {
		window.addEventListener(k, function (e) { if (e.isTrusted && e.key !== "Escape" && !e.repeat) { presses++; } }, true);
	});

	// A click on the player takes the keyboard with it, and Esc, chat and voice keys would go to YouTube: take it back at
	// once. The click itself still lands there (its own keys are off, disablekb).
	var active = get(Document.prototype, "activeElement"), focus = bind(HTMLElement.prototype.focus), blur = bind(HTMLElement.prototype.blur);
	var later = setTimeout.bind(window), front = window.focus.bind(window);
	window.addEventListener("blur", function () {
		later(function () {
			if (!frame || active(document) !== frame) { return; }
			blur(frame);
			front();
			focus(canvas);
		}, 0);
	});

	var close = function () {
		if (frame) { drop(frame); }
		if (canvas) { style(canvas).background = "#000"; }
		frame = s = null; css = ""; mode = -1; w = h = 0;
	};
	Object.defineProperty(window, "__smpTvPlayer", { configurable: false, writable: false, enumerable: false, value: Object.freeze({
		open: function (id, at) {
			id = String(id); at = Math.floor(Number(at));
			if (!/^[A-Za-z0-9_-]{11}$/.test(id) || !(at >= 0 && at < 1e6)) { return false; }
			close();
			canvas = document.getElementById("game_frame");
			if (!canvas || !canvas.parentNode) { return false; }
			var f = make(document, "iframe");
			attr(f, "allow", "autoplay; encrypted-media");
			// YouTube wants to know which site plays it (error 153 without); the page's own rule (same-origin) stays for all else
			attr(f, "referrerpolicy", "strict-origin-when-cross-origin");
			attr(f, "sandbox", "allow-scripts allow-same-origin allow-popups allow-popups-to-escape-sandbox");
			attr(f, "tabindex", "-1");
			attr(f, "title", "YouTube");
			attr(f, "style", "position:fixed;left:0;top:0;border:0;margin:0;padding:0;transform-origin:0 0;pointer-events:none;background:#000;display:none;will-change:transform");
			attr(f, "src", HOST + "/embed/" + id + "?autoplay=1&enablejsapi=1&playsinline=1&rel=0&disablekb=1&fs=0&start=" + at
				+ "&origin=" + encodeURIComponent(location.origin));
			s = fresh(id);
			frame = f;
			var c = style(canvas);
			if (getComputedStyle(canvas).position === "static") { c.position = "relative"; }
			put(canvas.parentNode, f, canvas);
			return true;
		},
		close: close,
		say: function (what, n) {
			if (!frame || !Object.prototype.hasOwnProperty.call(FN, what)) { return; }
			n = Number(n);
			var a = what === "seek" ? [Math.max(0, Math.min(1e6, n)), true] : what === "volume" ? [Math.max(0, Math.min(100, Math.round(n)))]
				: what === "rate" ? [Math.max(0.25, Math.min(2, n))] : [];
			if (a.length && a[0] !== a[0]) { return; }
			if (what === "play") { s.refused = 0; }              // (it says so again if this one is refused too)
			post({ event: "command", func: FN[what], args: a });
		},
		pin: function (to, pw, ph, m) {
			if (!frame) { return false; }
			var f = style(frame), c = style(canvas);
			if (m !== mode) {
				mode = m;
				f.display = m > 0 ? "" : "none";
				f.zIndex = m > 1 ? "2" : "0";
				f.pointerEvents = m === 3 ? "auto" : "none";
				c.zIndex = "1";
				c.background = m === 1 ? "transparent" : "#000";
			}
			if (m > 0) {
				if (pw !== w || ph !== h) { w = pw; h = ph; f.width = (w | 0) + "px"; f.height = (h | 0) + "px"; }
				if (to !== css && /^matrix3d\([-+0-9.,e]+\)$/.test(to)) { css = to; f.transform = to; }
			}
			return true;
		},
		read: function () {
			return !frame ? "" : [s.id, s.ready, s.state, s.t, s.at, s.rate, s.length, s.volume, s.muted, s.error, s.refused, s.loaded, presses].join("|");
		},
		seen: function () { return taken + "," + refused + (canvas ? "," + JSON.stringify(rect(canvas)) : ""); }
	}) });
})();
