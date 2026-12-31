// SMP touch controls (smp overlay, not upstream; docs/TOUCH-GAMEPAD-PLAN.md phase 3). Inlined by client/apply_smp.py
// after smp-guard.js + smp-voice.js. Replaces upstream webcraft's two touch layers (both switched off by apply_smp).
//
// This file only draws the controls and recognises gestures. Overlay SmpTouch.java reads window.__smpTouch every
// frame: the state (joystick, look movement, held buttons) drives vanilla's own key bindings and camera; the event
// queue carries one-off actions and, in menus, mouse clicks at a position (sent as real SDL mouse events).
//
// World: floating joystick (left; to the edge = sprint) · drag anywhere else to look · Attack button (hold = break) · Use
// button (place; hold: bow, food, shield) · setting "Screen taps": tap = use / place (on a mob: hit), hold = break /
// attack · jump · sneak (tap: toggle) · hotbar: tap or slide = select, long-press =
// drop · top: pause, chat, inventory, screenshot, ping, talk (hold; tap = mute when voice is voice-activated), "…" (camera
// view, pick block, swap hands, player list, hide HUD, coordinates, drop stack, people nearby, mute, settings).
// Flying: sneak is held, not toggled (fly down while the finger is on it) · spectator: fly speed − / +.
// Menus: tap = click (the cursor stays, so tooltips show) · long-press = right click · drag = drag · two fingers =
// scroll · "move stacks" toggle = shift-clicks · back · keyboard · chat: complete (Tab), older / newer (history).
(function () {
	"use strict";
	// the game polls this bridge every frame: a console must not add or swap one (review CIN-15; defence in depth)
	function seal(v) {
		try { Object.defineProperty(window, "__smpTouch", { value: v ? Object.freeze(v) : null, writable: false, configurable: false }); } catch (e) {}
	}
	if (!(navigator.maxTouchPoints > 0)) { seal(null); return; }

	var LS = "smp.touch.";
	function get(k, d) { try { var v = localStorage.getItem(LS + k); return v === null ? d : v; } catch (e) { return d; } }
	function put(k, v) { try { localStorage.setItem(LS + k, String(v)); } catch (e) {} }
	var S = {
		size: parseFloat(get("size", "1")) || 1,
		opacity: parseFloat(get("opacity", "0.8")) || 0.8,
		left: get("left", "0") === "1",
		look: parseFloat(get("look", "1")) || 1,
		taps: get("taps", "0") === "1"           // screen taps use + hold breaks; off: the Attack / Use buttons do that
	};
	var HOLD_MS = 300, LONG_MS = 450, SLOP = 10, HOLD_SLOP = 20;   // HOLD_SLOP: a thumb held to break wobbles

	// ---- on / off: phones and tablets from the start; a touchscreen laptop only once it's touched, and back off when its
	// mouse is used (the layer covers the game: a mouse must reach the canvas) --------------------------------------------
	function touchOnly() {
		try { return matchMedia("(pointer: coarse)").matches && !matchMedia("(any-pointer: fine)").matches; } catch (e) { return true; }
	}
	var shown = false;
	function show(on) {
		shown = on;
		if (root) { root.classList.toggle("st-on", on); }
		if (on) {
			releasePointerLock();
		} else {
			releaseWorld();
			setSneak(0);
		}
	}
	// No pointer lock while the touch controls are on: the camera turns from our own drag, and a locked pointer sends the
	// fingers' moves to the canvas (Android Chrome grants it after a menu closes: the joystick stopped working).
	function releasePointerLock() {
		try { if (document.pointerLockElement && document.exitPointerLock) { document.exitPointerLock(); } } catch (e) {}
	}
	try {
		var lock = Element.prototype.requestPointerLock;
		if (lock) {
			Element.prototype.requestPointerLock = function () {
				if (shown) { return Promise.resolve(); }
				return lock.apply(this, arguments);
			};
		}
	} catch (e) {}
	document.addEventListener("pointerlockchange", function () { if (shown) { releasePointerLock(); } }, true);

	var st = { mx: 0, my: 0, ldx: 0, ldy: 0, jump: 0, sneak: 0, use: 0, attack: 0, sprint: 0, list: 0, useP: 0, attackP: 0,
		gas: 0, brake: 0, hb: 0, horn: 0, up: 0, down: 0, upP: 0, downP: 0 };
	var queue = [];
	var playing = false, container = false, flags = "", shiftMode = false, cssPerGui = 2, ready = false;
	function flag(name) { return (" " + flags + " ").indexOf(" " + name + " ") >= 0; }
	function ev(s) { queue.push(s); }

	// ---- the bridge SmpTouch.java polls -----------------------------------------------------------------------------
	window.__smpTouch = {
		/** [mx, my, lookDx, lookDy, jump, sneak, use, attack, sprint, list, gas, brake, steer (right positive), handbrake,
		 *  horn, shift up, shift down] (look in CSS px since the last read; from gas on only while driving a car, when mx steers) */
		state: function () {
			var a = new Float32Array(17);
			a[0] = st.mx; a[1] = st.my; a[2] = st.ldx * S.look; a[3] = st.ldy * S.look; st.ldx = 0; st.ldy = 0;
			a[4] = st.jump; a[5] = st.sneak; a[6] = st.use || st.useP; a[7] = st.attack || st.attackP;
			a[8] = st.sprint; a[9] = st.list;
			a[10] = st.gas; a[11] = st.brake; a[12] = st.mx; a[13] = st.hb; a[14] = st.horn;
			a[15] = st.up || st.upP; a[16] = st.down || st.downP;
			st.useP = st.attackP = st.upP = st.downP = 0;                  // a tap shorter than a frame still clicks once
			return a;
		},
		events: function () { if (!queue.length) { return ""; } var s = queue.join("\n"); queue.length = 0; return s; },
		/** in the world or in a menu; container = a slot screen (shows "move stacks"); f = CSS px per GUI px; fl = space-
		 *  separated flags: "chat" (chat open), "cards" (a menu of picture cards), "fly" (flying), "spec" (spectator), "gun" (a gun in hand), "ads" (aiming), "car" (driving a car: pedals and steering instead of the walking controls), "man" (changing gear by hand: the shift buttons), "strip" (the drag strip: one big one), "eat" (at the wheel with food or a drink in a hand: the Use button is back, beside the brake) */
		mode: function (p, c, f, fl) {
			cssPerGui = f > 0 ? f : cssPerGui;
			fl = fl || "";
			syncTalk();
			if (p === playing && c === container && fl === flags) { layoutHotbar(); return; }
			var wasFlying = flag("fly"), wasChat = flag("chat"), wasCar = flag("car"), wasEat = flag("eat");
			playing = p; container = c; flags = fl;
			if (!p) { releaseWorld(); } else { guardBack(); if (shown) { portraitTip(); } }
			var sideways = document.getElementById("st-portrait");
			if (sideways) { sideways.style.display = p ? "" : "none"; }     // it would lie on a menu's top row and take its presses
			if (!c) { setShift(false); }
			if (holeAt && !flag("tv")) { hole(); }
			if (flag("fly") !== wasFlying) { setSneak(0); }          // a latched sneak would fly down forever
			if (flag("car") !== wasCar) { releaseWorld(); setSneak(0); hideNames(); }   // nothing held carries over between walking and driving
			if (wasEat && !flag("eat")) { st.use = 0; }             // the food is gone and the button with it: nothing stays held
			// chat closed some other way than Enter (Back, Esc, the game): put the phone keyboard away too
			if (wasChat && !flag("chat") && field && document.activeElement === field) { field.blur(); }
			if (root) {
				root.classList.toggle("st-playing", p);
				root.classList.toggle("st-container", c);
				root.classList.toggle("st-chat", flag("chat"));
				root.classList.toggle("st-cards", flag("cards"));
				root.classList.toggle("st-spec", p && flag("spec"));
				root.classList.toggle("st-gun", p && flag("gun"));
				root.classList.toggle("st-ads", p && flag("ads"));
				root.classList.toggle("st-car", p && flag("car"));
				root.classList.toggle("st-man", p && flag("man"));
				root.classList.toggle("st-strip", p && flag("strip"));
				root.classList.toggle("st-eat", p && flag("car") && flag("eat"));
				layoutHotbar();
			}
		},
		/** The TV's picture in full screen lies here (CSS px): its taps are YouTube's (start, an ad's "skip"), all around it stays ours. */
		hole: function (x, y, w, h) { hole([x, y, x + w, y + h].map(function (v) { return Math.round(v) + "px"; })); },
		/** a finger is on the glass now, or was since the last call (SmpPresent) */
		finger: function () { var was = tapped; tapped = false; return was || glass > 0; },
		settings: function () { return S; }
	};
	seal(window.__smpTouch);

	// ---- DOM helpers ---------------------------------------------------------------------------------------------------
	var root, joyBase, joyKnob, hotbar, menu, settings, field, shiftBtn, sneakBtn, talkBtn, muteItem, deafItem;
	/** the talk button's "muted" look and the "…" item follow the real mute state (M key, controller menu, "…") */
	function syncTalk() {
		var v = window.__smpVoice;
		if (!v || !v.muted) { return; }
		var m = !!v.muted(), ptt = v.get && v.get("mode") === "ptt";
		if (talkBtn) {                                                    // phones have no voice badge: this button is it
			talkBtn.classList.toggle("latched", m && !ptt);
			talkBtn.classList.toggle("muted", m);
			talkBtn.classList.toggle("talking", !!(v.state && v.state() === "talking"));
		}
		if (muteItem) { var t = m ? "Unmute voice" : "Mute voice"; if (muteItem.textContent !== t) { muteItem.textContent = t; } }
		if (deafItem && v.deafened) { var d = v.deafened() ? "Hear voices" : "Deafen"; if (deafItem.textContent !== d) { deafItem.textContent = d; } }
	}
	function el(tag, cls, parent, html) {
		var e = document.createElement(tag);
		if (cls) { e.className = cls; }
		if (html) { e.innerHTML = html; }
		if (parent) { parent.appendChild(e); }
		return e;
	}
	var ICON = {
		pause: '<path d="M5 3h2v10H5zM9 3h2v10H9z"/>',
		chat: '<path d="M2 3h12v8H7l-3 3v-3H2z"/>',
		inv: '<path d="M2 2h5v5H2zM9 2h5v5H9zM2 9h5v5H2zM9 9h5v5H9z"/>',
		shot: '<path d="M2 5h3l1-2h4l1 2h3v8H2zM8 6.5a2.5 2.5 0 1 0 0 5 2.5 2.5 0 0 0 0-5z"/>',
		talk: '<path d="M6 2h4v7H6zM4 7h1v2a3 3 0 0 0 6 0V7h1v2a4 4 0 0 1-3.5 4V15h-1v-2A4 4 0 0 1 4 9z"/>',
		more: '<path d="M2 7h3v3H2zM6.5 7h3v3h-3zM11 7h3v3h-3z"/>',
		ping: '<path d="M8 1a5 5 0 0 1 5 5c0 3.5-5 9-5 9S3 9.5 3 6a5 5 0 0 1 5-5zm0 3a2 2 0 1 0 0 4 2 2 0 0 0 0-4z"/>',
		jump: '<path d="M8 2l6 7h-4v5H6V9H2z"/>',
		sneak: '<path d="M4 4h8v8H4z"/>',
		use: '<path d="M3 13L13 3M9 3h4v4" stroke="#fff" stroke-width="2" fill="none"/>',
		attack: '<path d="M13 2h1v1L6 11l1 1-1 1-1-1-2 2-1-1 2-2-1-1 1-1 1 1z"/>',
		back: '<path d="M7 3L2 8l5 5V9.5h7v-3H7z"/>',
		kb: '<path d="M1 4h14v8H1zM3 6v1h1V6zm2 0v1h1V6zm2 0v1h1V6zm2 0v1h1V6zm2 0v1h1V6zM4 9v1h8V9z"/>',
		shift: '<path d="M8 2l6 7h-3v5H5V9H2z"/>',
		minus: '<path d="M3 7h10v2H3z"/>',
		plus: '<path d="M7 3h2v4h4v2H9v4H7V9H3V7h4z"/>',
		complete: '<path d="M2 4h2v8H2zM6 7h5V4l4 4-4 4V9H6z"/>',
		up: '<path d="M8 3l5 6h-3v4H6V9H3z"/>',
		down: '<path d="M8 13l5-6h-3V3H6v4H3z"/>',
		aim: '<path d="M7.25 1h1.5v3h-1.5zM7.25 12h1.5v3h-1.5zM1 7.25h3v1.5H1zM12 7.25h3v1.5h-3z"/><circle cx="8" cy="8" r="4.6" fill="none" stroke="#fff" stroke-width="1.4"/><circle cx="8" cy="8" r="1"/>',
		reload: '<path d="M8 2.5a5.5 5.5 0 1 0 5.4 6.5h-1.6A4 4 0 1 1 8 4v2l3.2-2.75L8 .5z"/>',
		// driving
		gas: '<path d="M5 1.5h6a1 1 0 0 1 1 1v11a1 1 0 0 1-1 1H5a1 1 0 0 1-1-1v-11a1 1 0 0 1 1-1zM6 4v1h4V4zm0 2.5v1h4v-1zM6 9v1h4V9zm0 2.5v1h4v-1z"/>',
		brake: '<path d="M2.5 5h11a1 1 0 0 1 1 1v4a1 1 0 0 1-1 1h-11a1 1 0 0 1-1-1V6a1 1 0 0 1 1-1zM4 6.5v3h1v-3zm2.5 0v3h1v-3zm2.5 0v3h1v-3zm2.5 0v3h1v-3z"/>',
		handbrake: '<circle cx="8" cy="8" r="6" fill="none" stroke="#e9ecef" stroke-width="1.4"/><path d="M6.2 4.5h2.4a2.2 2.2 0 0 1 0 4.4H7.6v2.6H6.2zM7.6 5.8v1.8h1a.9.9 0 0 0 0-1.8z"/>',
		horn: '<path d="M2 6h3l5-3.5v11L5 10H2zM11.5 5.5a4 4 0 0 1 0 5l-.9-.8a2.8 2.8 0 0 0 0-3.4zM13.3 3.8a6.5 6.5 0 0 1 0 8.4l-.9-.8a5.3 5.3 0 0 0 0-6.8z"/>',
		lights: '<path d="M9 3a5 5 0 0 1 0 10H7.5V3zM1.5 4.5h4.5v1.2H1.5zm0 2.9h4.5v1.2H1.5zm0 2.9h4.5v1.2H1.5z"/>',
		shiftup: '<path d="M8 2l5.5 6H10v6H6V8H2.5z"/>',
		shiftdown: '<path d="M8 14l5.5-6H10V2H6v6H2.5z"/>',
		carmenu: '<path d="M2 3.5h12v1.8H2zm0 3.6h12v1.8H2zm0 3.6h12v1.8H2z"/>'
	};
	// ---- button names (docs/EXPLAIN-AUDIT.md): an icon alone tells a new player little. The first time a group of buttons
	// is there (walking, a gun, a car) its names stand on them for 8 s; "Button names" in the "…" menu shows them again.
	var NAMES = {
		world: { "st-jump": "jump", "st-sneak": "sneak", "st-use": "use, place", "st-attack": "hit, break", "st-pause": "pause", "st-chatb": "chat",
			"st-inv": "items", "st-shot": "photo", "st-ping": "ping", "st-talk": "talk", "st-more": "more" },
		gun: { "st-aim": "aim", "st-reload": "reload", "st-attack": "fire" },
		car: { "st-gas": "gas", "st-brake": "brake", "st-handbrake": "handbrake", "st-horn": "horn", "st-lights": "lights", "st-carmenu": "car menu",
			"st-sneak": "get out", "st-use": "eat" },
		gears: { "st-shiftup": "gear up", "st-shiftdown": "gear down" }                // (only there when you change gear yourself)
	};
	var NAMES_MS = 8000, namesTimer = 0, namesQuiet = 0;
	function showNames(groups) {
		hideNames();
		groups.forEach(function (g) {
			Object.keys(NAMES[g]).forEach(function (c) {
				Array.prototype.forEach.call(root.querySelectorAll(".st-b." + c), function (b) { b.setAttribute("data-name", NAMES[g][c]); });
			});
		});
		namesTimer = setTimeout(hideNames, NAMES_MS);
	}
	function hideNames() {
		clearTimeout(namesTimer);
		namesTimer = 0;
		if (!root) { return; }
		Array.prototype.forEach.call(root.querySelectorAll("[data-name]"), function (b) { b.removeAttribute("data-name"); });
	}
	function namesNow() { return flag("car") ? (flag("man") ? ["car", "gears"] : ["car"]) : flag("gun") ? ["world", "gun"] : ["world"]; }
	/** twice a second: a group's first time, once the player really looks at the world (no card or panel over it) */
	function namesFirst() {
		var free = shown && playing && !flag("spec") && !cardOpen() && !root.querySelector(".st-panel.open") && !namesTimer;
		namesQuiet = free ? namesQuiet + 1 : 0;
		if (namesQuiet < 2) { return; }
		var fresh = namesNow().filter(function (g) { return get("names." + g, "") !== "1"; });
		if (!fresh.length) { return; }
		fresh.forEach(function (g) { put("names." + g, "1"); });
		showNames(fresh);
	}
	function svg(name) { return '<svg viewBox="0 0 16 16" aria-hidden="true">' + ICON[name] + '</svg>'; }
	function button(cls, label, icon, parent) {
		var b = el("button", "st-b " + cls, parent || root, svg(icon));
		b.type = "button";
		b.setAttribute("aria-label", label);
		return b;
	}
	// ---- fingers ---------------------------------------------------------------------------------------------------------
	// Every held control (stick, camera, jump, attack, use, sneak, pedals, talk, hotbar) is a "grip"; every finger on one is
	// tracked here, each on its own, so moving, looking and pressing work together. A finger is known by BOTH its pointer
	// events and its touch events, because neither is enough alone:
	// - Safari cancels the pointers of all fingers when it takes two of them for a pinch, although they are still on the
	//   glass (WebKit, cancelPointersForGestureRecognizer); the touch events carry the finger on.
	// - an end can get lost. Every touch event lists the fingers that are really down: one that isn't in the list is over.
	// One finger holds the stick / the camera at a time; a second one there never steals it. It gets the other of the two if
	// that is free (a thumb that landed on the wrong side of the line), else it waits and takes over when the first lifts.
	var grips = [], fingers = [];
	var ORPHAN_MS = 600;                          // pointer cancelled and not one touch event since: let go
	function grip(el, h) {
		var g = { el: el, h: h, holder: null, other: null };
		grips.push(g);
		el.addEventListener("pointerdown", function (e) { pointerDown(g, e); });
		keepGesturesOff(el);
		return g;
	}
	/** a prevented touchstart / touchmove keeps the browser from starting its own pinch, swipe or long-press with this finger */
	function keepGesturesOff(el) {
		["touchstart", "touchmove"].forEach(function (t) {
			el.addEventListener(t, function (e) { if (e.cancelable) { e.preventDefault(); } }, { passive: false });
		});
	}
	function find(test) { for (var i = 0; i < fingers.length; i++) { if (test(fingers[i])) { return fingers[i]; } } return null; }
	function byPointer(id) { return find(function (f) { return f.ptr === id; }); }
	function byTouch(id) { return find(function (f) { return f.tid === id; }); }
	/** the finger of the same press, known so far only by its other kind of event */
	function twin(g, x, y, missing) {
		return find(function (f) {
			return f.g === g && f[missing] === null && !f.cancelled && f.kind === "touch" && Math.hypot(f.x - x, f.y - y) < 4;
		});
	}
	function landed(g, ptr, tid, kind, x, y) {
		var f = { g: g, ptr: ptr, tid: tid, kind: kind, x: x, y: y, t: performance.now(), cancelled: 0 };
		fingers.push(f);
		note("down", f);
		if (g.h.shared) { if (count(g) === 1) { g.h.start(f, true); } } else if (!g.holder) { g.holder = f; g.h.start(f, true); }
		return f;
	}
	function count(g) { return fingers.filter(function (f) { return f.g === g; }).length; }
	function moved(f, x, y) {
		if (f.x === x && f.y === y) { return; }
		f.x = x; f.y = y;
		if (f.g.h.move && (f.g.h.shared || f.g.holder === f)) { f.g.h.move(f); }
	}
	/** how: "up", "cancel" (the browser took or lost it) or "release" (we let go: menu, app switch, rotation) */
	function lift(f, how) {
		var g = f.g, i = fingers.indexOf(f);
		if (i < 0) { return; }
		fingers.splice(i, 1);
		note(how, f);
		if (g.h.shared) { if (!count(g)) { g.h.end(f, how); } return; }
		if (g.holder !== f) { return; }
		g.holder = null;
		g.h.end(f, how);
		var next = find(function (n) { return n.g === g; });
		if (next) { g.holder = next; g.h.start(next, performance.now() - next.t < 60); }   // (just landed: a press like any other)
	}
	/** let go of everything; fingers still on the glass count again only after they were lifted */
	function dropFingers() {
		var held = fingers.filter(function (f) { return f.g.h.shared || f.g.holder === f; });
		fingers = [];
		grips.forEach(function (g) { g.holder = null; });
		held.forEach(function (f) { note("release", f); f.g.h.end(f, "release"); });
	}
	function pointerDown(g, e) {
		e.preventDefault();
		var old = byPointer(e.pointerId);
		if (old) { lift(old, "cancel"); }                                     // its end never came
		try { g.el.setPointerCapture(e.pointerId); } catch (x) {}
		var f = e.pointerType === "mouse" ? null : twin(g, e.clientX, e.clientY, "ptr");
		if (f) { f.ptr = e.pointerId; } else { landed(g, e.pointerId, null, e.pointerType === "mouse" ? "mouse" : "touch", e.clientX, e.clientY); }
	}
	function gripAt(node) { for (var i = 0; i < grips.length; i++) { if (grips[i].el.contains(node)) { return grips[i]; } } return null; }
	var glass = 0;                                // fingers on the screen, by the last touch event
	var tapped = false;                           // one came down since finger() was last asked
	/** the end of a touch goes to the element it began on: when that left the page meanwhile, the document never hears of it */
	function vanished(e) {
		e.target.removeEventListener("touchend", vanished);
		e.target.removeEventListener("touchcancel", vanished);
		if (!e.target.isConnected) { glass = e.touches.length; }
	}
	function touches(e) {
		var on = {}, i, t, f;
		glass = e.touches.length;
		if (e.type === "touchstart") {
			tapped = true;
			e.target.addEventListener("touchend", vanished, { passive: true });
			e.target.addEventListener("touchcancel", vanished, { passive: true });
			for (i = 0; i < e.changedTouches.length; i++) {                   // a number that is used again: the old finger is gone
				f = byTouch(e.changedTouches[i].identifier);
				if (f) { lift(f, "cancel"); }
			}
		}
		for (i = 0; i < e.touches.length; i++) { on[e.touches[i].identifier] = true; }
		if (e.type === "touchend" || e.type === "touchcancel") {
			for (i = 0; i < e.changedTouches.length; i++) {
				t = e.changedTouches[i];
				delete on[t.identifier];
				f = byTouch(t.identifier);
				if (f) { lift(f, e.type === "touchend" ? "up" : "cancel"); }
			}
		}
		fingers.filter(function (n) { return n.tid !== null && !on[n.tid]; }).forEach(function (n) { lift(n, "cancel"); });
		fingers.forEach(function (n) { if (n.tid !== null && n.cancelled) { n.cancelled = performance.now(); } });
		for (i = 0; i < e.changedTouches.length; i++) {
			t = e.changedTouches[i];
			if (e.type === "touchmove") {
				f = byTouch(t.identifier);
				if (f) { moved(f, t.clientX, t.clientY); }
			} else if (e.type === "touchstart") {
				var g = gripAt(t.target);
				if (!g) { continue; }
				f = twin(g, t.clientX, t.clientY, "tid");
				if (f) { f.tid = t.identifier; } else { f = landed(g, null, t.identifier, "touch", t.clientX, t.clientY); }
				var o = g.other;
				if (o && g.holder !== f && !o.holder && o.h.takes(f)) { f.g = o; o.holder = f; note("over", f); o.h.start(f, true); }
			}
		}
	}
	function orphans() {
		fingers.filter(function (f) { return f.cancelled && performance.now() - f.cancelled > ORPHAN_MS; })
			.forEach(function (f) { lift(f, "cancel"); });
	}
	function trackFingers() {
		["touchstart", "touchmove", "touchend", "touchcancel"].forEach(function (t) {
			document.addEventListener(t, touches, { capture: true, passive: true });
		});
		document.addEventListener("pointermove", function (e) { var f = byPointer(e.pointerId); if (f) { moved(f, e.clientX, e.clientY); } }, true);
		document.addEventListener("pointerup", function (e) { var f = byPointer(e.pointerId); if (f) { lift(f, "up"); } }, true);
		["pointercancel", "lostpointercapture"].forEach(function (t) {
			document.addEventListener(t, function (e) {
				var f = byPointer(e.pointerId);
				if (!f) { return; }
				if (f.tid === null) { lift(f, "cancel"); return; }
				f.ptr = null;                                                 // the finger is still down: its touch events go on
				f.cancelled = performance.now();
				note(t, f);
			}, true);
		});
		setInterval(orphans, 150);
	}
	/** a press-and-hold button: on(true) while a finger is on it */
	function holdable(b, on) {
		grip(b, { shared: true, name: b.getAttribute("aria-label"),
			start: function () { b.classList.add("on"); on(true); },
			end: function () { b.classList.remove("on"); on(false); } });
	}
	// A tap fires on release, unless the finger slid away or scrolled its panel (the "…" menu scrolls on small phones:
	// touch pointers stay captured by the button they started on, so a scroll used to press whatever it began on).
	function tappable(b, fn) {
		var down = null;
		var panel = function () { return b.closest(".st-panel"); };
		var drop = function () { down = null; b.classList.remove("on"); };
		b.addEventListener("pointerdown", function (e) {
			e.preventDefault(); b.classList.add("on");
			var p = panel();
			down = { id: e.pointerId, x: e.clientX, y: e.clientY, top: p ? p.scrollTop : 0 };
		});
		b.addEventListener("pointermove", function (e) {
			if (down && e.pointerId === down.id && Math.hypot(e.clientX - down.x, e.clientY - down.y) > 10) { drop(); }
		});
		b.addEventListener("pointerup", function (e) {
			e.preventDefault();
			var p = panel(), ok = down && e.pointerId === down.id && (!p || Math.abs(p.scrollTop - down.top) < 2)
				&& Math.hypot(e.clientX - down.x, e.clientY - down.y) <= 10;
			drop();
			if (ok) { fn(); }
		});
		b.addEventListener("pointercancel", drop);
	}

	function releaseWorld() {
		dropFingers();
		st.mx = st.my = 0; st.jump = st.use = st.attack = st.sprint = 0;
		st.gas = st.brake = st.hb = st.horn = st.up = st.down = st.upP = st.downP = 0;
		if (window.__smpVoice && window.__smpVoice.ptt) { window.__smpVoice.ptt(false); }
	}
	function setSneak(v) {
		st.sneak = v;
		if (sneakBtn) { sneakBtn.classList.toggle("latched", !!v && !flag("fly")); }
	}
	function setShift(on) {
		shiftMode = on;
		if (shiftBtn) { shiftBtn.classList.toggle("latched", on); }
	}

	// ---- world: joystick ------------------------------------------------------------------------------------------------
	function joyRadius() { return 56 * S.size; }
	var stick = {
		name: "stick", x: 0, y: 0,                            // where the finger landed: the middle
		/** a finger from the look side, while another one looks: only on the stick's own half of the screen */
		takes: function (f) { return !onReel(f.x, f.y) && (S.left ? f.x > window.innerWidth / 2 : f.x < window.innerWidth / 2); },
		start: function (f) {
			stick.x = f.x; stick.y = f.y;
			stick.reel = onReel(f.x, f.y);                        // on a small phone the strip reaches over the stick's side: a tap there skips too
			joyBase.style.display = "block";
			joyBase.style.transform = "translate(" + (f.x - joyRadius()) + "px," + (f.y - joyRadius()) + "px)";
			joyKnob.style.transform = "translate(0px,0px)";
		},
		move: function (f) {
			var R = joyRadius(), dx = f.x - stick.x, dy = f.y - stick.y, d = Math.hypot(dx, dy);
			if (d > HOLD_SLOP) { stick.reel = false; }
			var k = d > R ? R / d : 1;
			st.mx = dx * k / R; st.my = dy * k / R;
			st.sprint = d > R * 0.92 && st.my < -0.5 ? 1 : 0;      // pushed all the way forward
			joyKnob.style.transform = "translate(" + (dx * k) + "px," + (dy * k) + "px)";
		},
		end: function (f, how) {
			if (stick.reel && how === "up") { ev("reelskip"); }
			stick.reel = false;
			st.mx = st.my = 0; st.sprint = 0;
			joyBase.style.display = "none";
		}
	};

	// ---- world: look / tap / hold ---------------------------------------------------------------------------------------
	/** On a lucky block's strip (SmpReel publishes where, in per mille of the canvas): a tap there skips it. */
	function onReel(x, y) {
		var b = flag("reel") && playing ? String(window.__smpReelBox || "").split(",") : [], c = document.getElementById("game_frame");
		if (b.length !== 4 || !c) { return false; }
		var r = c.getBoundingClientRect(), px = (x - r.left) * 1000 / r.width, py = (y - r.top) * 1000 / r.height;
		return px >= +b[0] && px <= +b[2] && py >= +b[1] && py <= +b[3];
	}
	var look = {
		name: "look", x: 0, y: 0, sx: 0, sy: 0, moved: false, held: false, timer: 0,
		takes: function () { return true; },
		start: function (f, fresh) {
			look.x = look.sx = f.x; look.y = look.sy = f.y;
			look.moved = !fresh;                                  // it waited behind another finger: no tap, no hold
			look.held = false;
			look.reel = fresh && onReel(f.x, f.y);
			if (!S.taps || !fresh || look.reel) { return; }
			look.timer = setTimeout(function () {
				if (!look.moved) { st.attack = 1; look.held = true; }       // hold = break / attack
			}, HOLD_MS);
		},
		move: function (f) {
			st.ldx += f.x - look.x; st.ldy += f.y - look.y;
			look.x = f.x; look.y = f.y;
			if (Math.abs(f.x - look.sx) + Math.abs(f.y - look.sy) > HOLD_SLOP) { look.moved = true; }
		},
		end: function (f, how) {
			clearTimeout(look.timer);
			if (look.reel && !look.moved && how === "up") { ev("reelskip"); }
			else if (look.reel) { look.reel = false; }
			else if (look.held) { st.attack = 0; }
			else if (S.taps && !look.moved && how === "up") { ev("use"); }        // tap = use / place; on a mob the game hits instead
			look.held = false;
		}
	};

	// ---- menus: tap / long-press / drag / two-finger scroll -------------------------------------------------------------
	var press = null, scroll = null;
	function canvasXY(e) {
		var c = document.getElementById("game_frame"), r = c ? c.getBoundingClientRect() : { left: 0, top: 0 };
		return Math.round(e.clientX - r.left) + ":" + Math.round(e.clientY - r.top);
	}
	var screenZone, holeAt = "";
	function hole(r) {
		// (evenodd: the zone's own edge, then the rectangle cut out of it; what is cut away takes no taps either)
		var to = !r ? "" : "polygon(evenodd, 0 0, 100% 0, 100% 100%, 0 100%, 0 0, " + r[0] + " " + r[1] + ", " + r[2] + " " + r[1] + ", " + r[2] + " " + r[3]
			+ ", " + r[0] + " " + r[3] + ", " + r[0] + " " + r[1] + ")";
		if (screenZone && to !== holeAt) { holeAt = to; screenZone.style.clipPath = to; }
	}
	function screenDown(e) {
		e.preventDefault();
		if (press && glass === 0) { releaseMenu(); }                             // no finger was down: the last one's end got lost
		if (press && press.id !== e.pointerId) {                                 // a second finger: scroll
			clearTimeout(press.timer);
			if (press.dragging) { ev("up:" + press.xy); }
			scroll = { y: e.clientY, id: e.pointerId };
			press = null;
			return;
		}
		press = { id: e.pointerId, sx: e.clientX, sy: e.clientY, xy: canvasXY(e), dragging: false, done: false };
		press.timer = setTimeout(function () {
			if (press && !press.dragging) { ev("right:" + press.xy); press.done = true; }   // long-press = right click
		}, LONG_MS);
	}
	function screenMove(e) {
		if (scroll && e.pointerId === scroll.id) {
			var dy = e.clientY - scroll.y, step = scroll.step || 24;
			while (Math.abs(dy) >= step) {                                     // a notch per step: the list follows the finger
				ev("scroll:" + (dy > 0 ? 1 : -1) * (scroll.step ? 1 : -1));
				scroll.y += dy > 0 ? step : -step;
				dy = e.clientY - scroll.y;
			}
			return;
		}
		if (!press || e.pointerId !== press.id || press.done) { return; }
		var xy = canvasXY(e);
		if (!press.dragging && Math.abs(e.clientX - press.sx) + Math.abs(e.clientY - press.sy) > SLOP) {
			clearTimeout(press.timer);
			var vx = Math.abs(e.clientX - press.sx), vy = Math.abs(e.clientY - press.sy);
			if (!container && vy > vx * 1.2) {
				// one finger up / down in a menu scrolls it, as everywhere on a phone (owner 2026-12-14: Video Settings
				// didn't scroll). Sideways stays a drag (sliders); slot screens keep drags for spreading items.
				ev("move:" + press.xy);                                       // the list under the finger is the one that scrolls
				scroll = { y: press.sy, id: e.pointerId, step: Math.max(12, 12 * cssPerGui) };
				press = null;
				screenMove(e);
				return;
			}
			press.dragging = true;
			ev("down:" + press.xy);                                           // drag from where it started
		}
		if (press.dragging) { ev("move:" + xy); press.xy = xy; }
	}
	/** the page went away mid-gesture (app switch, notification shade): no button may stay held in the game */
	function releaseMenu() {
		if (press) { clearTimeout(press.timer); if (press.dragging) { ev("up:" + press.xy); } }
		press = scroll = null;
	}
	function screenUp(e) {
		if (scroll && e.pointerId === scroll.id) { scroll = null; return; }
		if (!press || e.pointerId !== press.id) { return; }
		clearTimeout(press.timer);
		if (press.dragging) { ev("up:" + press.xy); }
		else if (!press.done && e.type === "pointerup") { ev((shiftMode ? "shift:" : "click:") + press.xy); }
		press = null;
	}

	// ---- hotbar: tap = select, long-press = drop ----------------------------------------------------------------------
	function layoutHotbar() {
		if (!hotbar) { return; }
		var u = cssPerGui;
		hotbar.style.width = (182 * u) + "px";
		hotbar.style.height = (22 * u) + "px";
	}
	function hotbarSlot(f) {
		var r = hotbar.getBoundingClientRect();
		return Math.max(0, Math.min(8, Math.floor((f.x - r.left) / (r.width / 9))));
	}

	// ---- text: the hidden field (class tc-field: smp-guard.js shows it as the chat bar and focuses it in the tap) ----
	function makeField() {
		field = el("input", "tc-field", root);
		field.type = "text";
		field.setAttribute("autocomplete", "off");
		field.setAttribute("autocapitalize", "off");
		field.setAttribute("aria-label", "Type into the game");
		var last = "";
		field.addEventListener("input", function () {
			// diff against what the game already has: keep the common start, delete the rest, type the new tail
			// (Android keyboards replace whole words: autocorrect, suggestion chips, "teh" -> "the")
			var v = Array.from(field.value), was = Array.from(last), p = 0, i;
			while (p < v.length && p < was.length && v[p] === was[p]) { p++; }
			for (i = p; i < was.length; i++) { ev("key:259"); }
			v.slice(p).forEach(function (c) { ev("t:" + c.codePointAt(0)); });
			last = field.value;
		});
		field.addEventListener("keydown", function (e) {
			if (e.key === "Enter") { e.preventDefault(); ev("key:257"); field.value = last = ""; field.blur(); }
			// the field only mirrors what was typed into it: text the game put there (history, Tab completion) is
			// deleted with Backspace on the empty field, which fires no input event
			else if (e.key === "Backspace" && field.value === "") { e.preventDefault(); ev("key:259"); }
		});
		field.addEventListener("blur", function () { field.value = last = ""; });
		field.smpSync = function (v) { field.value = last = v; };   // a tapped suggestion: the field shows the game's line
	}

	// ---- command suggestions above the phone keyboard (the game draws its own list at the bottom, under the keyboard) --
	// SmpTouch.java publishes the game's completions for the chat line (window.__smpSuggest); a tap applies one
	var sugBox = null, sugShown = "";
	function makeSuggest() { sugBox = el("div", "st-suggest", root); }
	function drawSuggest() {
		if (!sugBox) { return; }
		var raw = flag("chat") && !playing ? (window.__smpSuggest || "") : "";
		if (raw === sugShown) { return; }
		sugShown = raw;
		sugBox.textContent = "";
		var d = null;
		try { d = raw ? JSON.parse(raw) : null; } catch (e) { d = null; }
		if (!d || !d.s || !d.s.length) { sugBox.classList.remove("on"); return; }
		d.s.forEach(function (x) {
			var b = el("button", "st-sug", sugBox);
			b.type = "button";
			b.textContent = x[2];
			tappable(b, function () { applySuggest(d.t, x); });
		});
		sugBox.classList.add("on");
	}
	function applySuggest(t, x) {
		var nt = t.slice(0, x[0]) + x[2] + t.slice(x[1]);
		var a = Array.from(t), b = Array.from(nt), p = 0, i;
		while (p < a.length && p < b.length && a[p] === b[p]) { p++; }
		for (i = p; i < a.length; i++) { ev("key:259"); }
		b.slice(p).forEach(function (c) { ev("t:" + c.codePointAt(0)); });
		if (field && field.smpSync) { field.smpSync(nt); }
	}

	// ---- the "…" menu and the settings panel ----------------------------------------------------------------------------
	function makeMenu() {
		menu = el("div", "st-panel st-menu", root);
		var items = [
			["Camera view", function () { ev("persp"); }],
			["Pick block", function () { ev("pick"); }],
			["Swap hands", function () { ev("offhand"); }],
			["Player list", function () { st.list = st.list ? 0 : 1; }],
			["Hide HUD", function () { ev("f1"); }],
			["Coordinates", function () { ev("f3"); }],
			["Drop stack", function () { ev("dropstack"); }],
			["People nearby", function () { ev("people"); }],
			["Friends", function () { window.__smpHudCmd = "friends"; }],
			// no J / B keys on a phone (review DOC-19): SmpHud runs these
			["World map", function () { window.__smpHudCmd = "worldmap"; }],
			["Waypoint here", function () { window.__smpHudCmd = "waypoint"; }],
			["Mute voice", function () { if (window.__smpVoice && window.__smpVoice.toggleMute) { window.__smpVoice.toggleMute(); } syncTalk(); }],
			["Deafen", function () { if (window.__smpVoice && window.__smpVoice.toggleDeafen) { window.__smpVoice.toggleDeafen(); } syncTalk(); }],
			["Button names", function () { showNames(namesNow()); }],
			["Touch settings", function () { settings.classList.add("open"); }]
		];
		items.forEach(function (it) {
			var b = el("button", "st-item", menu);
			b.type = "button";
			b.textContent = it[0];
			tappable(b, function () { menu.classList.remove("open"); it[1](); });
			if (it[0] === "Mute voice") { muteItem = b; }
			if (it[0] === "Deafen") { deafItem = b; }
		});
	}
	function makeSettings() {
		settings = el("div", "st-panel st-settings", root);
		var rows = [
			["Button size", "size", [[0.85, "small"], [1, "medium"], [1.2, "large"]]],
			["Opacity", "opacity", [[0.5, "50%"], [0.7, "70%"], [0.8, "80%"], [1, "100%"]]],
			["Look speed", "look", [[0.5, "50%"], [0.75, "75%"], [1, "100%"], [1.5, "150%"], [2, "200%"], [2.5, "250%"]]],
			["Controls on", "left", [[false, "right-handed"], [true, "left-handed"]]],
			["Screen taps", "taps", [[false, "look only"], [true, "tap use, hold break"]]]
		];
		rows.forEach(function (r) {
			var b = el("button", "st-item", settings);
			b.type = "button";
			var label = function () {
				var cur = S[r[1]], name = r[2][0][1];
				r[2].forEach(function (o) { if (o[0] === cur) { name = o[1]; } });
				b.textContent = r[0] + ": " + name;
			};
			label();
			tappable(b, function () {
				var opts = r[2], i = 0;
				for (var k = 0; k < opts.length; k++) { if (opts[k][0] === S[r[1]]) { i = k; } }
				S[r[1]] = opts[(i + 1) % opts.length][0];
				put(r[1], typeof S[r[1]] === "boolean" ? (S[r[1]] ? "1" : "0") : S[r[1]]);
				label();
				apply();
			});
		});
		var t = el("button", "st-item st-testrow", settings);
		t.type = "button";
		t.textContent = "Touch test: off";
		tappable(t, function () { setTest(!test); t.textContent = "Touch test: " + (test ? "on" : "off"); });
		var done = el("button", "st-item st-done", settings);
		done.type = "button";
		done.textContent = "Done";
		tappable(done, function () { settings.classList.remove("open"); });
	}
	function apply() {
		if (!root) { return; }
		root.style.setProperty("--st-u", (46 * S.size) + "px");
		root.style.setProperty("--st-o", String(S.opacity));
		root.classList.toggle("st-left", S.left);
	}

	// ---- touch test ("…" → Touch settings → Touch test): what the browser tells us about the fingers, on screen, for phones we
	// can't attach a debugger to. Off after every page load; nothing is stored or sent. ----------------------------------------
	var test = null;
	function note(what, f) {
		if (!test) { return; }
		if (test.n[what] !== undefined) { test.n[what]++; }
		test.log.push(((performance.now() - test.t0) / 1000).toFixed(1) + " " + what + (f ? " " + f.g.h.name + " p" + (f.ptr === null ? "-" : f.ptr)
			+ " t" + (f.tid === null ? "-" : f.tid) + " " + Math.round(f.x) + "," + Math.round(f.y) : ""));
		if (test.log.length > 9) { test.log.shift(); }
	}
	function setTest(on) {
		if (test) { clearInterval(test.timer); test.box.remove(); test = null; }
		if (!on) { return; }
		test = { t0: performance.now(), log: [], most: 0, both: 0, lx: 0, ly: 0, looked: -1e9, box: el("pre", "st-test", root),
			n: { pointercancel: 0, lostpointercapture: 0, cancel: 0, release: 0, blur: 0, pinch: 0 } };
		test.timer = setInterval(drawTest, 100);
		drawTest();
	}
	document.addEventListener("gesturestart", function () { note("pinch"); }, true);      // Safari's own pinch began
	function drawTest() {
		var now = performance.now(), vv = window.visualViewport, n = test.n;
		if (look.x !== test.lx || look.y !== test.ly) { test.lx = look.x; test.ly = look.y; test.looked = now; }
		if ((st.mx || st.my) && now - test.looked < 250) { test.both += 0.1; }
		test.most = Math.max(test.most, glass);
		var held = ["jump", "attack", "use", "sneak", "gas", "brake", "hb", "horn", "up", "down"].filter(function (k) { return st[k]; });
		test.box.textContent = "TOUCH TEST\nmove + look together: " + (test.both >= 1 ? "YES " : "not yet ") + test.both.toFixed(1) + " s"
			+ "\nfingers now " + glass + ", most " + test.most
			+ "\nstick " + st.mx.toFixed(2) + " " + st.my.toFixed(2) + "  held: " + (held.join(" ") || "-")
			+ "\ncancelled " + n.pointercancel + "/" + n.lostpointercapture + "/" + n.cancel + "  released " + n.release
			+ "  blur " + n.blur + "  pinch " + n.pinch
			+ "\nscreen " + window.innerWidth + "x" + window.innerHeight + "  zoom " + (vv ? vv.scale.toFixed(2) : "?")
			+ fingers.map(function (f) {
				return "\n> " + f.g.h.name + (f.g.h.shared || f.g.holder === f ? "" : " (waits)") + " p" + (f.ptr === null ? "-" : f.ptr)
					+ " t" + (f.tid === null ? "-" : f.tid) + " " + Math.round(f.x) + "," + Math.round(f.y);
			}).join("") + "\n- - -\n" + test.log.join("\n");
	}

	// ---- iPhone tip: the home-screen app has no browser bars (once, dismissible) ----------------------------------------
	// It waits for the world with none of our cards open (the crash card, the perf card, the voice choice, "open"): over a
	// card it hid the heading, and over a menu the Shader Packs search box (owner 12-24). A menu or a card opening while
	// it shows ends it for this page load (it already counted as one of the three showings).
	var TIP_BLOCKERS = ["smp-crash", "smp-perf", "smp-open", "smp-voice-choice"];
	function cardOpen() {
		for (var i = 0; i < TIP_BLOCKERS.length; i++) { if (document.getElementById(TIP_BLOCKERS[i])) { return true; } }
		return false;
	}
	function homeTip() {
		var ios = /iPhone|iPad|iPod/.test(navigator.userAgent) || (navigator.platform === "MacIntel" && navigator.maxTouchPoints > 1);
		if (!ios || navigator.standalone || get("tip", "") === "1") { return; }
		var t = null, quiet = 0;
		var wait = setInterval(function () {
			if (t) {
				if (!t.isConnected || !playing || cardOpen()) { clearInterval(wait); if (t.isConnected) { t.remove(); } }
				return;
			}
			quiet = playing && !cardOpen() ? quiet + 1 : 0;
			if (quiet < 4) { return; }                     // 2 s in the world without a card: the game is really up
			var seen = (parseInt(get("tipSeen", "0"), 10) || 0) + 1;      // three showings are enough, even without the × (CIN-26)
			put("tipSeen", seen);
			if (seen >= 3) { put("tip", "1"); }
			t = el("div", "st-tip", document.body);
			t.id = "st-home-tip";
			t.innerHTML = '<span>Tip: <b>Share</b> → <b>Add to Home Screen</b> plays full screen, without the browser bars.</span>';
			var x = el("button", "st-tip-x", t);
			x.type = "button";
			x.textContent = "×";
			x.setAttribute("aria-label", "Close");
			x.addEventListener("click", function () { put("tip", "1"); t.remove(); });
			var bar = root && root.querySelector(".st-top"), br = bar ? bar.getBoundingClientRect() : null;
			if (br && br.height > 0) { t.style.top = Math.round(br.bottom + 8) + "px"; }   // under the top buttons, not over them
			setTimeout(function () { if (t.isConnected) { t.remove(); } }, 25000);
		}, 500);
	}

	// ---- back gesture: iOS Safari's edge swipe and Android's back go "back" to the login page and lose the world; the
	// leave-page prompt never shows on iOS (review CIN-9). In a world, one extra history entry catches it.
	var backGuard = false;
	function guardBack() {
		if (backGuard) { return; }
		backGuard = true;
		try { history.pushState({ smp: 1 }, ""); } catch (e) { return; }
		window.addEventListener("popstate", function () {
			if (!playing) { return; }                      // menus: back means back
			try { history.pushState({ smp: 1 }, ""); } catch (e) {}
			toast("To leave, use Pause → Disconnect");
		});
	}
	function toast(text) {
		var old = document.getElementById("st-toast");
		if (old) { old.remove(); }
		var t = el("div", "st-tip", document.body);
		t.id = "st-toast";
		t.textContent = text;
		setTimeout(function () { if (t.isConnected) { t.remove(); } }, 3000);
	}

	// ---- portrait: the game is built for landscape; say so once, the first time a world opens upright (CIN-26) ------------
	function portraitTip() {
		if (get("portrait", "") === "1" || !playing || window.innerHeight <= window.innerWidth) { return; }
		put("portrait", "1");
		var t = el("div", "st-tip", document.body);
		t.id = "st-portrait";
		t.innerHTML = '<span>Turn your phone sideways: the game is made for landscape.</span>';
		var x = el("button", "st-tip-x", t);
		x.type = "button";
		x.textContent = "×";
		x.setAttribute("aria-label", "Close");
		x.addEventListener("click", function () { t.remove(); });
		function gone() { if (window.innerHeight <= window.innerWidth && t.isConnected) { t.remove(); } }
		window.addEventListener("resize", gone);
		setTimeout(function () { if (t.isConnected) { t.remove(); } }, 15000);
	}

	// ---- build -----------------------------------------------------------------------------------------------------------
	function build() {
		if (ready || !document.body) { return; }
		ready = true;
		root = el("div", "", document.body);
		root.id = "smp-touch";
		show(touchOnly());
		document.addEventListener("touchstart", function () { if (!shown) { show(true); } }, { capture: true, passive: true });
		// a mouse click that hides the controls still reaches the game (review CIN-22): the layer's own handlers would
		// cancel it (no mousedown follows a cancelled pointerdown), so it goes to the game from here
		document.addEventListener("pointerdown", function (e) {
			if (!shown || e.pointerType !== "mouse" || touchOnly()) { return; }
			show(false);
			var g = document.getElementById("game_frame");
			if (!g || !root || !root.contains(e.target)) { return; }
			e.stopPropagation();
			g.dispatchEvent(new MouseEvent("mousedown", { bubbles: true, cancelable: true, clientX: e.clientX, clientY: e.clientY,
				screenX: e.screenX, screenY: e.screenY, button: e.button, buttons: e.buttons, ctrlKey: e.ctrlKey,
				shiftKey: e.shiftKey, altKey: e.altKey, metaKey: e.metaKey }));
		}, true);

		// world layers: the look zone under everything, the joystick zone over the left of it
		var lookZone = el("div", "st-zone st-look", root);
		var joyZone = el("div", "st-zone st-joyzone", root);
		var lookGrip = grip(lookZone, look), stickGrip = grip(joyZone, stick);
		lookGrip.other = stickGrip; stickGrip.other = lookGrip;
		trackFingers();
		joyBase = el("div", "st-joy", root);
		joyKnob = el("div", "st-knob", joyBase);

		// menus: one layer catching taps on the game picture
		screenZone = el("div", "st-zone st-screen", root);
		screenZone.addEventListener("pointerdown", screenDown);
		screenZone.addEventListener("pointermove", screenMove);
		["pointerup", "pointercancel"].forEach(function (t) { screenZone.addEventListener(t, screenUp); });

		// world buttons (right side; left-handed mirrors them)
		var jump = button("st-jump st-w", "Jump", "jump");
		holdable(jump, function (on) { st.jump = on ? 1 : 0; });
		sneakBtn = button("st-sneak st-w", "Sneak", "sneak");
		// walking: tap toggles (hands free for veinmining, crouch-walking); flying: held = fly down
		grip(sneakBtn, { shared: true, name: "Sneak",
			start: function () {
				sneakBtn.classList.add("on");
				if (flag("fly")) { setSneak(1); } else { setSneak(st.sneak ? 0 : 1); }
			},
			end: function () {
				sneakBtn.classList.remove("on");
				if (flag("fly")) { setSneak(0); }
			} });
		var use = button("st-use st-w", "Use / place (hold: bow, food, shield)", "use");
		holdable(use, function (on) { st.use = on ? 1 : 0; if (on) { st.useP = 1; } });
		var attack = button("st-attack st-w", "Attack / break (hold)", "attack");
		holdable(attack, function (on) { st.attack = on ? 1 : 0; if (on) { st.attackP = 1; } });
		// guns (docs/GUNS-PLAN.md): shown only with a gun in hand; attack = fire (hold for full auto), these two are extra
		tappable(button("st-gun st-aim st-w", "Aim down sights (toggle)", "aim"), function () { ev("aim"); });
		tappable(button("st-gun st-reload st-w", "Reload", "reload"), function () { ev("reload"); });

		// driving a car (flag "car", docs/CARS-PLAN.md "Driving controls"): the movement stick steers (how far = how much),
		// pedals under the right thumb, handbrake, horn and headlights above them; the sneak button gets out, the camera
		// view is in "…" as always. With food or a drink in a hand the Use button comes back left of the brake (a driver
		// eats, as a keyboard driver does with a right-click; attack stays away: both hands on the wheel). Held buttons, so two can be down at once (brake and the handbrake)
		[["st-gas", "Throttle", "gas", "gas"], ["st-brake", "Brake / reverse", "brake", "brake"],
			["st-handbrake", "Handbrake", "handbrake", "hb"], ["st-horn", "Horn", "horn", "horn"]].forEach(function (d) {
			holdable(button("st-drive " + d[0], d[1], d[2]), function (on) { st[d[3]] = on ? 1 : 0; });
		});
		// changing gear by hand: two buttons above the throttle; on the drag strip, which only goes up, one big one on the left
		[["st-shiftup", "Shift up", "shiftup", "up"], ["st-shiftdown", "Shift down", "shiftdown", "down"]].forEach(function (d) {
			holdable(button("st-gear " + d[0], d[1], d[2]), function (on) { st[d[3]] = on ? 1 : 0; if (on) { st[d[3] + "P"] = 1; } });
		});
		tappable(button("st-drive st-lights", "Headlights", "lights"), function () { ev("carlights"); });
		tappable(button("st-drive st-carmenu", "Car menu", "carmenu"), function () { ev("carmenu"); });

		hotbar = el("div", "st-hotbar st-w", root);
		hotbar.setAttribute("aria-label", "Hotbar");
		// slide along the bar to pick a slot; a finger that slid is choosing, so no long-press drop (CIN-26)
		var slot = 0, dropTimer = 0;
		grip(hotbar, { name: "hotbar",
			start: function (f, fresh) {
				slot = hotbarSlot(f);
				ev("slot:" + slot);
				if (fresh) { dropTimer = setTimeout(function () { ev("drop"); }, LONG_MS); }
			},
			move: function (f) {
				var s2 = hotbarSlot(f);
				if (s2 !== slot) { slot = s2; clearTimeout(dropTimer); ev("slot:" + slot); }
			},
			end: function () { clearTimeout(dropTimer); } });

		// top bar (world): pause · chat · inventory · screenshot · talk · more
		var top = el("div", "st-top st-w", root);
		tappable(button("st-t st-pause", "Pause", "pause", top), function () { ev("pause"); });
		var chat = button("st-t tc-t st-chatb", "Chat", "chat", top);                 // tc-t + "Chat": the guard focuses the field
		tappable(chat, function () { ev("chat"); });
		tappable(button("st-t st-inv", "Inventory", "inv", top), function () { ev("inv"); });
		tappable(button("st-t st-shot", "Screenshot", "shot", top), function () { ev("shot"); });
		tappable(button("st-t st-ping", "Ping this spot", "ping", top), function () { ev("ping"); });   // QoL batch 4 #14
		// push-to-talk: hold to talk · voice-activated (touch default) or always on: tap mutes / unmutes
		var talk = talkBtn = button("st-t st-talk", "Talk (hold) / mute", "talk", top);
		var V = function () { return window.__smpVoice || null; };
		var ptt = function () { var v = V(); return !v || !v.get || v.get("mode") === "ptt"; };
		holdable(talk, function (on) {
			var v = V();
			if (!v) { return; }
			if (ptt()) { if (v.ptt) { v.ptt(on); } }
			else if (on && v.toggleMute) { v.toggleMute(); syncTalk(); }
		});
		var more = button("st-t st-more", "More", "more", top);
		// spectator (season 0 museum): fly speed, like the mouse wheel
		tappable(button("st-fly st-slower st-w", "Fly slower", "minus"), function () { ev("flyspeed:-1"); });
		tappable(button("st-fly st-faster st-w", "Fly faster", "plus"), function () { ev("flyspeed:1"); });
		tappable(more, function () { menu.classList.toggle("open"); settings.classList.remove("open"); });

		// menu buttons: back · keyboard (tc-kb: the guard focuses the field in the tap) · move stacks
		var back = button("st-back st-m", "Back", "back");
		tappable(back, function () { ev("key:256"); });
		button("st-kb st-m tc-kb", "Keyboard", "kb");
		shiftBtn = button("st-shift st-m", "Move stacks (shift-click)", "shift");
		tappable(shiftBtn, function () { setShift(!shiftMode); });
		// chat: complete a command (Tab), older / newer sent messages (arrow keys); pointerdown keeps the keyboard up
		tappable(button("st-c st-complete st-m", "Complete (Tab)", "complete"), function () { ev("key:258"); });
		tappable(button("st-c st-older st-m", "Older message", "up"), function () { ev("key:265"); });
		tappable(button("st-c st-newer st-m", "Newer message", "down"), function () { ev("key:264"); });

		// taps used while the other thumb moves or looks
		Array.prototype.forEach.call(root.querySelectorAll(".st-gun, .st-lights, .st-carmenu, .st-fly"), keepGesturesOff);

		makeField();
		makeSuggest();
		setInterval(drawSuggest, 150);
		setInterval(namesFirst, 500);
		makeMenu();
		makeSettings();
		apply();
		layoutHotbar();
		homeTip();
		var vvTop = function () {                       // the chat buttons sit under the chat bar, which follows this too
			var vv = window.visualViewport;
			root.style.setProperty("--st-vvtop", (vv ? vv.offsetTop : 0) + "px");
		};
		if (window.visualViewport) {
			window.visualViewport.addEventListener("resize", vvTop);
			window.visualViewport.addEventListener("scroll", vvTop);
		}
		vvTop();
		window.addEventListener("blur", function () { note("blur"); releaseWorld(); releaseMenu(); });
		// turned the phone: every position means something else now
		var wide = window.innerWidth > window.innerHeight;
		window.addEventListener("resize", function () {
			var w = window.innerWidth > window.innerHeight;
			if (w !== wide) { wide = w; note("rotated"); releaseWorld(); releaseMenu(); }
		});
		document.addEventListener("visibilitychange", function () { if (document.hidden) { note("hidden"); glass = 0; releaseWorld(); releaseMenu(); } });
	}
	if (document.body) { build(); } else { document.addEventListener("DOMContentLoaded", build); }
})();
