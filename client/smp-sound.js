// smp.cuzzilla.fun sound with only a controller (inlined into index.html by client/apply_smp.py after smp-menu.js).
// The game, the guns and the voice start their sound at the first key, click or touch; a controller sends the page no
// event at all, so whoever only used one heard nothing. Overlay SmpGamepad calls button() while a button is down.
// May sound start then? Chromium and Firefox count a controller button as "the user did something" (page visible and in
// front); the HTML standard doesn't list it, so other browsers may refuse. navigator.userActivation tells before we try:
// a sound output made too early would stand still and play everything at once later. Refused = one short note.
(function () {
	"use strict";
	if (window.__smpSound) { return; }
	var WAIT = 1000, SHOWN = 12000, last = -1e9, first = 0, told = false, done = false, note = null, timer = 0;
	function state() {
		try { return window.__minecraftAudio ? window.__minecraftAudio().state : "none"; } catch (e) { return "none"; }
	}
	function away() { if (note) { note.remove(); note = null; } }
	function finish() { done = true; clearInterval(timer); away(); }
	function tell() {
		told = true;
		note = document.createElement("div");
		note.id = "smp-sound-note";
		note.textContent = "press any key or click once for sound";
		note.style.cssText = "position:fixed;left:50%;top:24%;transform:translateX(-50%);z-index:3550;" +
			"max-width:86vw;background:rgba(5,6,7,.88);border:1px solid #8fd19e;color:#e8ece9;padding:8px 12px;" +
			"font:14px/1.4 system-ui,sans-serif;pointer-events:none;text-align:center";
		document.body.appendChild(note);
		setTimeout(function () { away(); clearInterval(timer); }, SHOWN);
	}
	function look() {
		if (state() === "running") { finish(); }
		else if (!told && performance.now() - first > WAIT) { tell(); }
	}
	var api = {
		// true = sound runs, no need to call again. wanted: false when the player turned the volume off (no note then)
		button: function (wanted) {
			var now = performance.now();
			if (done) { return true; }
			if (now - last < 200) { return false; }
			last = now;
			var s = state();
			if (s === "none") { return false; }              // not started yet, or this site has no sounds
			if (s !== "running") {
				var a = navigator.userActivation;
				if (!a || a.hasBeenActive) { document.dispatchEvent(new Event("smpsound")); s = state(); }
			}
			if (s === "running") { finish(); return true; }
			if (wanted && !first) { first = now; timer = setInterval(look, 250); }
			return false;
		}
	};
	try { Object.defineProperty(window, "__smpSound", { value: Object.freeze(api), writable: false, configurable: false }); }
	catch (e) { window.__smpSound = api; }
})();
