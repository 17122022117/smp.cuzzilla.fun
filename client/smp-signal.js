// smp.cuzzilla.fun season finale on screen (owner 2026-12-10, "signal loss"): as the signal fades the picture gets static
// and flickers. The strength comes from the voice socket (gateway {"t":"signal"}, read via window.__smpVoice.signal()),
// so this file only draws. Inlined into index.html by client/apply_smp.py after smp-perf.js. Clear signal = nothing at
// all (the layer isn't even in the page). prefers-reduced-motion: a still static veil, never a flicker.
(function () {
	"use strict";
	if (window.__smpSignal) { return; }
	var layer = null, shade = null, canvas = null, g = null, strength = 1, flickers = 0, flickerUntil = 0;
	var still = false, touch = false;
	try { still = matchMedia("(prefers-reduced-motion: reduce)").matches; } catch (e) {}
	// phones: no blend mode (an extra full-screen compositing pass every frame, review EVENTS-13); plain opacity instead
	try { touch = matchMedia("(pointer: coarse)").matches; } catch (e) {}

	function game() { return document.getElementById("game_frame") || document.querySelector("canvas:not(#smp-voice-icons):not(#smp-signal)"); }

	function show() {
		if (layer) { return; }
		layer = document.createElement("div");
		layer.id = "smp-signal-layer";
		layer.setAttribute("aria-hidden", "true");
		layer.style.cssText = "position:fixed;inset:0;pointer-events:none;z-index:40;" + (touch ? "" : "mix-blend-mode:screen;") +
			"background:repeating-linear-gradient(0deg,rgba(143,209,158,.06) 0 1px,transparent 1px 3px)";
		canvas = document.createElement("canvas");
		canvas.id = "smp-signal";
		canvas.width = 160; canvas.height = 90;
		canvas.style.cssText = "width:100%;height:100%;image-rendering:pixelated;opacity:0";
		layer.appendChild(canvas);
		// the last minutes darken the picture with a black veil, not a CSS filter on the game canvas (a filter re-renders
		// the whole WebGL frame through an extra pass, right when everyone is gathered at spawn)
		shade = document.createElement("div");
		shade.id = "smp-signal-shade";
		shade.setAttribute("aria-hidden", "true");
		shade.style.cssText = "position:fixed;inset:0;pointer-events:none;z-index:39;background:#000;opacity:0";
		document.body.appendChild(shade);
		document.body.appendChild(layer);
		g = canvas.getContext("2d");
	}

	function hide() {
		if (!layer) { return; }
		layer.remove(); layer = null; canvas = null; g = null;
		if (shade) { shade.remove(); shade = null; }
		var c = game();
		if (c) { c.style.filter = ""; c.style.transform = ""; }
	}

	var drawnOnce = false;
	function noise(alpha) {
		if (still && drawnOnce && canvas.dataset.drawn) { canvas.style.opacity = String(alpha); return; }   // reduced motion: one still veil
		drawnOnce = true; canvas.dataset.drawn = "1";
		var img = g.createImageData(canvas.width, canvas.height), d = img.data;
		for (var i = 0; i < d.length; i += 4) {
			var v = Math.random() * 255;
			d[i] = v * 0.56; d[i + 1] = v * 0.82; d[i + 2] = v * 0.62; d[i + 3] = 255;
		}
		g.putImageData(img, 0, 0);
		canvas.style.opacity = String(alpha);
	}

	function frame() {
		var v = window.__smpVoice && window.__smpVoice.signal ? window.__smpVoice.signal() : 1;
		strength = v;
		if (v >= 0.999) { hide(); return; }
		show();
		var loss = 1 - v, now = performance.now(), c = game();
		shade.style.opacity = v < 0.2 ? String(Math.min(0.45, 0.45 - v)) : "0";
		noise(still ? Math.min(0.12, loss * 0.15) : Math.min(0.35, loss * loss * 0.35 + 0.02));
		if (still || !c) { return; }
		if (now > flickerUntil && Math.random() < loss * loss * 0.06) {           // a glitch: colour + jolt for ~120 ms
			flickers++;
			flickerUntil = now + 80 + Math.random() * 120;
			c.style.filter = "hue-rotate(" + Math.round(60 + Math.random() * 120) + "deg) contrast(1.5) saturate(0.5)";
			c.style.transform = "translateX(" + Math.round((Math.random() - 0.5) * 18 * loss) + "px)";
		} else if (now > flickerUntil && (c.style.filter || c.style.transform)) {   // the jolt only lasts its ~120 ms
			c.style.filter = "";
			c.style.transform = "";
		}
	}

	setInterval(frame, 125);
	window.__smpSignal = {
		state: function () {
			return JSON.stringify({ strength: strength, shown: !!layer, flickers: flickers, still: still, touch: touch,
				shade: shade ? Number(shade.style.opacity) : 0, blend: layer ? layer.style.mixBlendMode : "" });
		}
	};
})();
