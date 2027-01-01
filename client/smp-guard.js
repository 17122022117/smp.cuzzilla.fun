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
		// /season0/, /kitpvp/, /fps/, /race/, /plots/ and /brawl/ are the same client pointed at a side server (its own Paper; the gateway routes it)
		var side = /^\/(season0|kitpvp|fps|race|plots|brawl)\//.exec(location.pathname);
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

	// 5. File pickers: any <input type=file> that appears is removed, except the PNG skin picker and the .litematic one.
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
						// the only allowed pickers: our PNG skin picker (SmpSkins.pickPng) and the schematic one
						// (SmpSchematics.pickFile), each with exactly its own file types, directly under <body> (a page
						// element can't simply copy the marker attribute elsewhere)
						var accept = String(el.accept);
						var skinPicker = el.getAttribute("data-smp-skin") === "1" && accept === ".png,image/png";
						var schemPicker = el.getAttribute("data-smp-schem") === "1"
							&& (accept === ".litematic" || accept === ".litematic,application/octet-stream");
						if (el.parentNode !== document.body || !(skinPicker || schemPicker)) { el.remove(); console.warn("[smp] removed a file input"); }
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
	//    The same for a tap on one of the game's own text boxes in a menu (the screenshot caption, a waypoint name, …):
	//    SmpTouch publishes where they are (window.__smpFields, CSS px from the canvas corner); a tap elsewhere in that
	//    menu puts the keyboard away again.
	try {
		var inField = function (e) {
			var s = window.__smpFields, c = document.getElementById("game_frame"), p = e.changedTouches && e.changedTouches[0];
			if (!s || !c || !p) { return null; }
			var r = c.getBoundingClientRect(), x = p.clientX - r.left, y = p.clientY - r.top;
			return s.split(";").some(function (q) {
				var b = q.split(",").map(Number);
				return b.length === 4 && x >= b[0] && x < b[0] + b[2] && y >= b[1] && y < b[1] + b[3];
			});
		};
		document.addEventListener("touchend", function (e) {
			var t = e.target && e.target.closest ? e.target.closest(".tc-kb, .tc-t[aria-label='Chat']") : null;
			var f = document.querySelector(".tc-field");
			if (!f) { return; }
			var menu = !t && e.target && e.target.closest && e.target.closest(".st-screen") ? inField(e) : null;
			if (t || menu === true) {
				if (document.activeElement === f) { f.blur(); }   // focused earlier outside a tap = focused without a keyboard
				f.value = "";
				// a menu's text box: the field shows as the bar at the top, like chat (iOS ignored the invisible 2 px
				// field there, owner 2026-12-14; and the box itself is often under the keyboard)
				if (menu === true) { f.smpMenuBar = true; f.classList.add("smp-chatbar"); }
				f.focus();
			} else if (menu === false && document.activeElement === f) {
				f.blur();
			}
		}, { capture: true, passive: true });
	} catch (e) {}

	// 8. While chat is open on a touch screen, the hidden field becomes a visible bar at the top of what's visible: tapping
	//    a real text field always brings up the iOS keyboard, and the typed text shows above the keyboard instead of
	//    under it (the game's own chat line is at the bottom, behind the keyboard).
	try {
		var syncBar = function () {
			var f = document.querySelector(".tc-field"), T = window.MinecraftWeb;
			if (!f || !T) { return; }
			if (!f.smpBar) {
				f.smpBar = true;
				f.setAttribute("autocorrect", "off");      // upstream mirrors typing by length: replacements would garble it
				f.setAttribute("spellcheck", "false");
				f.setAttribute("enterkeyhint", "send");
				f.setAttribute("placeholder", "tap here to type");
				// text-editing keys typed in the field stay in it: the game's document handler would cancel Space and
				// Backspace (no page scroll) and send letters a second time; the field's input handler already forwards
				// the text. Everything else (Escape, Tab = command completion, arrows = chat history) still reaches the
				// game, or a hardware keyboard (iPad) couldn't close chat or complete a command. Enter is upstream's.
				["keydown", "keyup", "keypress"].forEach(function (t) {
					f.addEventListener(t, function (e) {
						var k = e.key || "";
						if (k.length === 1 || k === "Backspace" || k === "Delete" || k === "Enter" || k === "Unidentified") {
							e.stopPropagation();
						}
					});
				});
			}
			if (f.smpMenuBar && document.activeElement !== f) { f.smpMenuBar = false; }
			var on = T.screen === "ChatScreen" || !!f.smpMenuBar;
			f.classList.toggle("smp-chatbar", on);
			if (on) {
				var vv = window.visualViewport;
				f.style.setProperty("top", ((vv ? vv.offsetTop : 0) + 8) + "px", "important");
			} else {
				f.style.removeProperty("top");
			}
		};
		setInterval(syncBar, 150);
		if (window.visualViewport) {
			window.visualViewport.addEventListener("resize", syncBar);
			window.visualViewport.addEventListener("scroll", syncBar);
		}
	} catch (e) {}

	var noteFull = function () {};              // section 14

	// 9. Opening links (Server Links, chat links). The game opens them from its loop, a moment after the tap: desktop
	//    browsers allow that, iOS Safari blocks it silently (the game then only copies the URL). The game's own pages
	//    (the smp at / or /game/, kitpvp, the deathmatch, racing, brawl, season 0) switch in THIS tab on every device: a second game tab
	//    kicked the first one ("newest tab wins") and piled tabs up (owner 12-22, "back to the smp" from the deathmatch);
	//    on a phone it would also blow the memory. Anything else: a new tab on a PC, a "tap to open" button on a touch
	//    screen (a real tap may open a tab).
	try {
		var coarse = function () { try { return matchMedia("(pointer: coarse)").matches; } catch (e) { return false; } };
		var prompt = function (url) {
			var old = document.getElementById("smp-open");
			if (old) { old.remove(); }
			var box = document.createElement("div");
			box.id = "smp-open";
			var a = document.createElement("a");
			a.href = url; a.target = "_blank"; a.rel = "noopener noreferrer";
			a.className = "smp-open-go";
			a.textContent = "open";
			var u = document.createElement("div");
			u.className = "smp-open-url";
			u.textContent = url.replace(/^https?:\/\//, "");
			var x = document.createElement("button");
			x.type = "button"; x.className = "smp-open-x"; x.setAttribute("aria-label", "Close"); x.textContent = "×";
			var close = function () { box.remove(); };
			a.addEventListener("click", function () { setTimeout(close, 0); });
			x.addEventListener("click", close);
			box.appendChild(u); box.appendChild(a); box.appendChild(x);
			document.body.appendChild(box);
			setTimeout(close, 20000);
		};
		// A phone switching game pages (smp <-> kitpvp <-> brawl <-> season 0) in this tab: the old game must be gone first. iOS
		// reloaded the new page by itself (owner, iPhone: "joins, then the page reloads"): two engines + a loaded world
		// in one page process is over its memory limit, and location.assign also kept the old page for "back". So:
		// the game disconnects (SmpHop: the world is freed, the server logs us out at once), voice and the GPU let go,
		// then location.replace (no history entry, nothing cached).
		// Fullscreen ends with every page: section 14 leaves the next one a note and brings it back there.
		var hopping = false, hopGone = false;
		var hopGo = function () {
			if (hopGone) { return; }
			hopGone = true;
			try { if (window.__smpVoice && window.__smpVoice.shutdown) { window.__smpVoice.shutdown(); } } catch (e) {}
			try {
				var c = document.getElementById("game_frame");
				var gl = c && (c.getContext("webgl2") || c.getContext("webgl"));
				var lose = gl && gl.getExtension("WEBGL_lose_context");
				if (lose) { lose.loseContext(); }
			} catch (e) {}
			noteFull();
			location.replace(window.__smpHopTo);
		};
		var hop = function (href) {
			if (hopping) { return; }
			hopping = true;
			Object.defineProperty(window, "__smpHopTo", { configurable: false, writable: false, value: href });
			Object.defineProperty(window, "__smpHopGo", { configurable: false, writable: false, value: hopGo });
			setTimeout(hopGo, 4000);                 // the game didn't get to it (stuck, no world): go anyway
		};
		Object.defineProperty(window, "__smpOpen", { configurable: false, writable: false, value: function (url) {
			var u;
			try { u = new URL(url, location.href); } catch (e) { return false; }
			if (u.protocol !== "https:" && u.protocol !== "http:") { return false; }
			if (u.origin === location.origin && /^\/(?:$|(?:game|kitpvp|fps|race|plots|brawl|season0)\/)/.test(u.pathname)) {
				hop(u.href);
				return true;
			}
			if (coarse()) {
				// phones/tablets: window.open from the game loop is blocked or lost (and the home-screen app has no back
				// button, so loading the page in place of the game would strand the player): a real tap on the
				// button opens it reliably, as a tab or, in the home-screen app, in Safari's view with a Done button
				prompt(u.href);
				return true;
			}
			// a PC: a plain new tab, never the phone button. window.open returning null is NOT "blocked" here: the
			// auth vault adds noopener to every popup, and a noopener window.open returns null even though the tab
			// opened (that showed the button on top of every new tab, owner 12-22). A real block gets the browser's
			// own popup-blocked notice in the address bar.
			var w;
			try { w = window.open(u.href, "_blank"); } catch (e) { return false; }   // the game copies the URL then
			if (w) { try { w.opener = null; } catch (e) {} }
			return true;
		} });
	} catch (e) {}

	// 10. Ghost clicks (touch screens): iOS still sends a mouse click after a tap. The touch layer already clicked, so
	//     the second one hit whatever button the first tap's screen put in the same spot. Real mouse events right
	//     after a touch are dropped before the game sees them (a real mouse, e.g. an iPad trackpad, is unaffected).
	try {
		var lastTouch = -1e9;
		var touched = function (e) { if (!e.pointerType || e.pointerType === "touch") { lastTouch = performance.now(); } };
		["pointerdown", "pointerup", "touchstart", "touchend"].forEach(function (t) {
			window.addEventListener(t, touched, { capture: true, passive: true });
		});
		["mousedown", "mouseup"].forEach(function (t) {
			window.addEventListener(t, function (e) {
				// left button only: iOS's faked click after a tap is a left click, while a two-finger touch is a REAL
				// right button (owner: holding two fingers draws a bow), which must reach the game
				if (e.isTrusted && e.button === 0 && performance.now() - lastTouch < 800) { e.stopImmediatePropagation(); }
			}, true);
		});
	} catch (e) {}

	// 11. Input badges (owner, 2026-12-07): tell the gateway what this player plays with (keyboard + mouse, controller,
	//     touch), for the icon beside their name in chat and tab. The last input used wins once it has held for 3 s;
	//     at most one report per 5 s. Phone typing (the chat bar) and the mouse events a tap fakes don't count as PC.
	try {
		var cur = null, since = 0, sent = null, sentAt = -1e9, touchAt = -1e9;
		var use = function (m) { if (m !== cur) { cur = m; since = performance.now(); } };
		Object.defineProperty(window, "__smpInputUsed", { configurable: false, writable: false,
			value: function (m) { if (m === "pad" || m === "kbm" || m === "touch") { use(m); } return cur; } });   // (no argument: just asks, SmpInput)
		window.addEventListener("pointerdown", function (e) {
			if (e.pointerType === "touch" || e.pointerType === "pen") { touchAt = performance.now(); use("touch"); }
			else if (e.pointerType === "mouse" && e.isTrusted && performance.now() - touchAt > 1500) { use("kbm"); }
		}, { capture: true, passive: true });
		window.addEventListener("keydown", function (e) {
			if (!e.isTrusted || performance.now() - touchAt < 3000) { return; }
			if (e.target && e.target.classList && e.target.classList.contains("tc-field")) { return; }
			use("kbm");
		}, { capture: true, passive: true });
		// + "handlight": this player's shader pack lights their own held torch (SmpClouds.handLightFrame), so the server's
		//   dynamic lights skip their own fake light (no doubled glow).
		setInterval(function () {
			var now = performance.now();
			var hand = window.__smpHandLightTest != null ? !!window.__smpHandLightTest : !!window.__smpHandLight;   // tests override
			var key = cur + "|" + hand;
			if (!cur || key === sent || now - since < 3000 || now - sentAt < 5000 || document.hidden) { return; }
			sentAt = now;
			var m = cur, hl = hand;
			fetch("/input", { method: "POST", credentials: "same-origin", headers: { "Content-Type": "application/json" },
				body: JSON.stringify({ mode: m, handlight: hl }) }).then(function (r) { if (r.ok) { sent = m + "|" + hl; } }, function () {});
		}, 1000);
	} catch (e) {}

	// 12. Ctrl is the sprint key (owner 12-26). Fullscreen needs nothing here: its keyboard lock gives the game every key.
	//     In a window, with the mouse in the game, a Ctrl shortcut the page may stop never reaches the
	//     browser: sprinting with S or D held doesn't open "save page" or a bookmark. In a tab the browser keeps
	//     Ctrl+W/T/N for itself; the installed app gives the game Ctrl+T/N but closes on Ctrl+W all the same (tried 12-26).
	//     The first real Ctrl press in a window asks SmpFullscreen for a tip that names the fullscreen key: before W, once per
	//     visit, three times ever, never again after fullscreen was used once. Not on a Mac (Cmd+W closes tabs there,
	//     Ctrl+W does nothing).
	try {
		var TIP = "smp.ctrl-tip", ctrlSeen = false, tipped = false;
		var mac = /Mac|iPhone|iPad/.test(navigator.platform || navigator.userAgent);
		window.addEventListener("keydown", function (e) {
			if (!e.isTrusted) { return; }
			if (e.ctrlKey && !e.altKey && !e.metaKey && !e.shiftKey && document.pointerLockElement && !document.fullscreenElement) { e.preventDefault(); }
			if ((e.code === "ControlLeft" || e.code === "ControlRight") && !e.repeat && cur === "kbm") { ctrlSeen = true; }
		}, true);
		document.addEventListener("fullscreenchange", function () {
			if (document.fullscreenElement) { try { localStorage.setItem(TIP, "done"); } catch (e) {} }
		});
		Object.defineProperty(window, "__smpTip", { value: Object.freeze({
			pressed: function () { var s = ctrlSeen; ctrlSeen = false; return s; },
			take: function () {
				if (tipped || mac || document.fullscreenElement) { return ""; }
				var n;
				try { n = localStorage.getItem(TIP) || "0"; } catch (e) { return ""; }
				if (n === "done" || (n | 0) >= 3) { return ""; }
				tipped = true;
				try { localStorage.setItem(TIP, String((n | 0) + 1)); } catch (e) {}
				return navigator.keyboard && navigator.keyboard.lock ? "lock" : "nolock";
			}
		}) });
	} catch (e) {}

	// 13. "Install app" in SMP Settings (SmpFullscreen): the browser says when it may be installed, and that offer works once.
	//     Nothing is prevented, so the browser's own install button in the address bar stays. No service worker: Chromium
	//     asks for none, and a cached client would get past the login and go stale.
	try {
		var offer = null;
		window.addEventListener("beforeinstallprompt", function (e) { offer = e; });
		window.addEventListener("appinstalled", function () { offer = null; });
		Object.defineProperty(window, "__smpInstall", { value: Object.freeze({
			ready: function () { return !!offer; },
			ask: function () {
				var e = offer; offer = null;
				if (e) { try { var p = e.prompt(); if (p && p.catch) { p.catch(function () { offer = e; }); } } catch (x) { offer = e; } }
			}
		}) });
	} catch (e) {}

	// 14. F11 (owner, 2026-12-31). A page that lets F11 through gets the BROWSER's fullscreen: from then on the browser keeps F11 for
	//     itself, the page never hears of it, and there is no keyboard lock (Ctrl+W closes the tab). Two ways led there:
	//     a) F11 while the game loads. Until the game names its key (window.__smpF11, SmpFullscreen, every frame) F11 is ours, and
	//        nobody else hears of it; from then on it is the game's, with whatever key is set. The whole page goes fullscreen, not
	//        the canvas: that would hide the loading screen.
	//     b) F11 with the focus outside the page (address bar): nothing can stop that. The next click or key in the page makes it the
	//        page's own fullscreen, once each time the browser went there. It waits a moment first: a click may want its right to
	//        open something (a file dialog, a link, the mouse) for itself, and then the next one is taken.
	//     Leaving after b) needs F11 twice, the browser goes back to where it was. Not on touch devices.
	//     c) Switching servers in fullscreen (owner, 2027-01-01). The browser ends fullscreen with the page and gives it to the next one
	//        only for a click, a key or a controller's button (Chromium counts that one too, while somebody asks for the controllers). The old page leaves a note in this tab (noteFull, from hopGo), the next game page takes it, and
	//        its first press brings fullscreen back. The note counts once, for 15 minutes, and only on a page that one of ours led to
	//        (the referrer): the waiting pages in between pass it on that way, a typed address or a bookmark doesn't.
	//        While the game loads the press is taken as soon as its click is done; later the game goes first, as in b), and a button
	//        still held waits for its release, unless the mouse is in the game: the page changes its size under it.
	try {
		var root = document.documentElement;
		var ownFull = function () {
			try {
				var p = root.requestFullscreen();
				if (p && p.catch) { p.catch(function () {}); }
			} catch (e) {}
		};
		window.addEventListener("keydown", function (e) {
			if (e.code !== "F11" || e.ctrlKey || e.altKey || e.metaKey || e.shiftKey || window.__smpF11 || !root.requestFullscreen) { return; }
			e.preventDefault();
			e.stopImmediatePropagation();
			if (e.repeat) { return; }
			if (document.fullscreenElement) { document.exitFullscreen().catch(function () {}); } else { ownFull(); }
		}, true);
		var wide = window.matchMedia("(display-mode: fullscreen)"), taken = false, waits = false;
		var browserFull = function () { return wide.matches && !document.fullscreenElement; };
		var typing = function () {
			var a = document.activeElement;
			return !!a && (a.tagName === "INPUT" || a.tagName === "TEXTAREA" || a.tagName === "IFRAME" || a.isContentEditable);
		};
		var still = function () { return document.hasFocus() && !typing() && navigator.userActivation.isActive; };
		var take = function (e) {
			if (!e.isTrusted || e.repeat || taken || waits || !browserFull() || !root.requestFullscreen || !navigator.userActivation) { return; }
			if (matchMedia("(pointer: coarse)").matches || e.key === "Escape" || e.code === "F11") { return; }
			waits = true;
			setTimeout(function () {
				waits = false;
				if (taken || wish || !browserFull() || !still()) { return; }
				ownFull();
			}, 300);
		};
		window.addEventListener("mousedown", take, true);
		window.addEventListener("keydown", take, true);
		document.addEventListener("fullscreenchange", function () { if (document.fullscreenElement) { taken = true; } });
		wide.addEventListener("change", function () { if (!wide.matches) { taken = false; } });

		var NOTE = "smp.hop-full", wish = false, timer = 0, down = false, line = null;
		noteFull = function () {
			try {
				if (document.fullscreenElement || wish) { sessionStorage.setItem(NOTE, String(Date.now())); } else { sessionStorage.removeItem(NOTE); }
			} catch (e) {}
		};
		try {
			var age = Date.now() - (sessionStorage.getItem(NOTE) || 0);
			sessionStorage.removeItem(NOTE);
			wish = age >= 0 && age < 900000 && !!document.referrer && new URL(document.referrer).origin === location.origin
				&& !!root.requestFullscreen && !!navigator.userActivation && !matchMedia("(pointer: coarse)").matches;
		} catch (e) {}
		if (wish) {
			var back = function () {
				timer = 0;
				if (!wish || document.fullscreenElement || down && !document.pointerLockElement || !still()) { return; }
				ownFull();                                   // refused: the note stays for the next press
			};
			var soon = function () { if (!timer) { timer = setTimeout(back, window.__smpF11 ? 300 : 0); } };
			var stop = function () { clearTimeout(timer); timer = 0; };
			window.addEventListener("mousedown", function (e) { if (wish && e.isTrusted) { down = true; soon(); } }, true);
			window.addEventListener("mouseup", function (e) { if (wish && e.isTrusted) { down = e.buttons > 0; soon(); } }, true);
			window.addEventListener("keydown", function (e) {
				if (!wish || !e.isTrusted || e.repeat) { return; }
				if (e.key === "Escape" || e.code === "F11") { stop(); return; }       // they mean something else
				if (e.ctrlKey || e.altKey || e.metaKey) { return; }                                 // the browser's or the system's (Alt+Tab)
				soon();
			}, true);
			var held = true, pads = setInterval(function () {
				var on = false, all = [];
				try { all = navigator.getGamepads(); } catch (e) {}
				for (var i = 0; i < all.length; i++) {
					for (var b = 0; all[i] && b < all[i].buttons.length; b++) { on = on || all[i].buttons[b].pressed; }
				}
				if (on && !held) { soon(); }
				held = on;
			}, 50);
			document.addEventListener("fullscreenchange", function () {
				if (!document.fullscreenElement) { return; }
				wish = false;                                // however they got there: the note is used up
				stop();
				clearInterval(pads);
				if (line) { line.remove(); line = null; }
			});
			document.addEventListener("DOMContentLoaded", function () {
				var boot = document.getElementById("boot");
				if (!boot || !wish) { return; }
				line = document.createElement("div");
				line.id = "smp-full";
				line.textContent = "Click or press any button to go back to fullscreen";
				boot.appendChild(line);
			});
		}
	} catch (e) {}

	// Pointer lock released by the page itself (the game opening a screen, SmpLock, touch controls) is stamped, so the
	// SDLBrowser "lock lost = the user's Esc" rule (apply_smp.py, port of upstream #8) never mistakes it for an Esc: a
	// screen that opens and closes again before the browser's unlock event arrives would otherwise pop the pause menu.
	try {
		var nativeExit = Document.prototype.exitPointerLock;
		if (nativeExit) {
			Object.defineProperty(Document.prototype, "exitPointerLock", { configurable: true, writable: true,
				value: function () { window.__smpOwnExitAt = performance.now(); return nativeExit.apply(this, arguments); } });
			// tests: a release that looks like the browser's own (the user's Esc), unstamped
			Object.defineProperty(document, "__smpBrowserExit", { value: function () { return nativeExit.call(document); } });
		}
	} catch (e) {}

	// (Leave-page prompt while in a world and the fullscreen keyboard lock are upstream webcraft features;
	//  client/test/test_client_qol.py + test_server_flows.py keep them from silently disappearing.)
})();
