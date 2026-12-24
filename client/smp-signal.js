// smp.cuzzilla.fun season finale on screen (owner 2026-12-10, "signal loss"). Since 2026-12-23 the game draws it
// (overlay SmpSignal: pixel static, scanlines, the dark veil, glitches; prefers-reduced-motion = one still veil), so
// nothing sits over the game any more. This file only keeps window.__smpSignal.state() for tests and debugging: the
// game hands its state over through game(). Inlined into index.html by client/apply_smp.py after smp-perf.js.
(function () {
	"use strict";
	if (window.__smpSignal) { return; }
	var st = JSON.stringify({ strength: 1, shown: false, flickers: 0, still: false, touch: false, shade: 0, blend: "", drawnBy: "game" });
	var api = {
		state: function () { return st; },
		game: function (s) { if (typeof s === "string" && s.length < 2000) { st = s; } }
	};
	try { Object.defineProperty(window, "__smpSignal", { value: Object.freeze(api), writable: false, configurable: false }); }
	catch (e) { window.__smpSignal = api; }
})();
