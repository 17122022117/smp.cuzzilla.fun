// SMP lockdown page guard (smp overlay, not upstream). Inlined by client/apply_smp.py as the FIRST script in
// index.html, so it runs before any webcraft code reads the URL, localStorage or attaches drop handlers.
(function () {
	"use strict";
	// 1. No URL parameters, ever: ?modprofile, ?wipe, ?updateurl, ?server, ?world, /play/<x>, /r/<x>, perf/debug
	//    flags... all gone before anything reads location.search. Built-in optimisations can't be switched off.
	try {
		var path = location.pathname.replace(/(?:play|r)\/[^\/?#]*\/?$/, "");
		if (location.search || location.hash || path !== location.pathname) {
			history.replaceState(null, "", path);
		}
	} catch (e) {}

	// 2. The only server: our own origin's /connect. Frozen so nothing can repoint it.
	try {
		// /season0/ and /kitpvp/ are the same client pointed at a side server (its own Paper; the gateway routes it)
		var side = /^\/(season0|kitpvp)\//.exec(location.pathname);
		var server = (location.protocol === "https:" ? "wss://" : "ws://") + location.host + (side ? "/connect/" + side[1] : "/connect");
		Object.defineProperty(window, "__minecraftWebServer", { value: server, writable: false, configurable: false, enumerable: true });
	} catch (e) {}

	// 3. Storage keys for features we removed: drop them before index.html reads them (mod profiles, mods, updater).
	try {
		var ls = window.localStorage, drop = [];
		for (var i = 0; i < ls.length; i++) {
			var k = ls.key(i);
			if (k === "minecraft.modprofile.selected" || k === "minecraft.webmods.hasJavaMods"
				|| k === "minecraft.modbuilder.url" || k === "minecraft_web:modrinth.installed"
				|| k.indexOf("eagler.mod.") === 0 || k.indexOf("webcraft.updater.") === 0) {
				drop.push(k);
			}
		}
		for (var j = 0; j < drop.length; j++) { ls.removeItem(drop[j]); }
	} catch (e) {}

	// 4. Dropping files on the page does nothing (no mods, packs, worlds; and the browser won't open the file).
	function block(e) {
		e.preventDefault();
		e.stopImmediatePropagation();
		if (e.dataTransfer) {
			try { e.dataTransfer.dropEffect = "none"; } catch (x) {}
		}
	}
	["dragenter", "dragover", "dragleave", "drop"].forEach(function (type) {
		window.addEventListener(type, block, true);
	});

	// 5. File pickers: any <input type=file> that appears is removed, except the PNG skin picker.
	try {
		new MutationObserver(function (records) {
			for (var r = 0; r < records.length; r++) {
				var added = records[r].addedNodes;
				for (var n = 0; n < added.length; n++) {
					var node = added[n];
					if (!node || node.nodeType !== 1) { continue; }
					// the node itself and anything inside it (a wrapper element added at once hid its input before)
					var inputs = node.tagName === "INPUT" ? [node] : node.querySelectorAll("input");
					for (var k = 0; k < inputs.length; k++) {
						var el = inputs[k];
						if (String(el.type).toLowerCase() !== "file") { continue; }
						// the only allowed picker: our PNG skin picker (SmpSkins.pickPng), image/png only, directly
						// under <body> (a page element can't simply copy the marker attribute elsewhere)
						var skinPicker = el.getAttribute("data-smp-skin") === "1" && String(el.accept) === ".png,image/png"
							&& el.parentNode === document.body;
						if (!skinPicker) { el.remove(); console.warn("[smp] removed a file input"); }
					}
				}
			}
		}).observe(document.documentElement, { childList: true, subtree: true });
	} catch (e) {}

	// 6. No page zoom on touch screens (iOS Safari): its own pinch gestures are cancelled, double-tap doesn't zoom, and
	//    a page that got zoomed anyway (e.g. before the game loaded) snaps back to 100 % by re-setting the viewport.
	try {
		var stop = function (e) { e.preventDefault(); };
		["gesturestart", "gesturechange", "gestureend"].forEach(function (t) {
			document.addEventListener(t, stop, { passive: false });
		});
		document.addEventListener("dblclick", stop, { passive: false });
		document.addEventListener("touchmove", function (e) { if (e.touches && e.touches.length > 1) { e.preventDefault(); } }, { passive: false });
		var vv = window.visualViewport;
		if (vv) {
			vv.addEventListener("resize", function () {
				if (vv.scale > 1.01) {
					var m = document.querySelector('meta[name="viewport"]');
					if (m) { var c = m.content; m.content = c + ",x=1"; m.content = c; }
				}
			});
		}
	} catch (e) {}

	// 7. Phone keyboard (iOS): Safari only opens the on-screen keyboard when a field is focused inside the tap itself.
	//    Upstream's touch layer focuses its hidden field from a timer (Chat) or on pointerup (keyboard button), so the
	//    keyboard never came up and typing did nothing. Focus it synchronously in the touchend of those buttons.
	try {
		document.addEventListener("touchend", function (e) {
			var t = e.target && e.target.closest ? e.target.closest(".tc-kb, .tc-t[aria-label='Chat']") : null;
			var f = document.querySelector(".tc-field");
			if (t && f) { f.value = ""; f.focus(); }
		}, { capture: true, passive: true });
	} catch (e) {}

	// (Leave-page prompt while in a world and the fullscreen keyboard lock are upstream webcraft features;
	//  client/test/test_client_qol.py + test_server_flows.py keep them from silently disappearing.)
})();
