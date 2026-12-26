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
		gas: 0, brake: 0, hb: 0, horn: 0 };
	var queue = [];
	var playing = false, container = false, flags = "", shiftMode = false, cssPerGui = 2, ready = false;
	function flag(name) { return (" " + flags + " ").indexOf(" " + name + " ") >= 0; }
	function ev(s) { queue.push(s); }

	// ---- the bridge SmpTouch.java polls -----------------------------------------------------------------------------
	window.__smpTouch = {
		/** [mx, my, lookDx, lookDy, jump, sneak, use, attack, sprint, list, gas, brake, steer (right positive), handbrake,
		 *  horn] (look in CSS px since the last read; the last four only while driving a car, when mx steers) */
		state: function () {
			var a = new Float32Array(15);
			a[0] = st.mx; a[1] = st.my; a[2] = st.ldx * S.look; a[3] = st.ldy * S.look; st.ldx = 0; st.ldy = 0;
			a[4] = st.jump; a[5] = st.sneak; a[6] = st.use || st.useP; a[7] = st.attack || st.attackP;
			a[8] = st.sprint; a[9] = st.list;
			a[10] = st.gas; a[11] = st.brake; a[12] = st.mx; a[13] = st.hb; a[14] = st.horn;
			st.useP = st.attackP = 0;                  // a tap shorter than a frame still clicks once
			return a;
		},
		events: function () { if (!queue.length) { return ""; } var s = queue.join("\n"); queue.length = 0; return s; },
		/** in the world or in a menu; container = a slot screen (shows "move stacks"); f = CSS px per GUI px; fl = space-
		 *  separated flags: "chat" (chat open), "fly" (flying), "spec" (spectator), "gun" (a gun in hand), "ads" (aiming), "car" (driving a car: pedals and steering instead of the walking controls), "eat" (at the wheel with food or a drink in a hand: the Use button is back, beside the brake) */
		mode: function (p, c, f, fl) {
			cssPerGui = f > 0 ? f : cssPerGui;
			fl = fl || "";
			syncTalk();
			if (p === playing && c === container && fl === flags) { layoutHotbar(); return; }
			var wasFlying = flag("fly"), wasChat = flag("chat"), wasCar = flag("car"), wasEat = flag("eat");
			playing = p; container = c; flags = fl;
			if (!p) { releaseWorld(); } else { guardBack(); if (shown) { portraitTip(); } }
			if (!c) { setShift(false); }
			if (flag("fly") !== wasFlying) { setSneak(0); }          // a latched sneak would fly down forever
			if (flag("car") !== wasCar) { releaseWorld(); setSneak(0); }   // nothing held carries over between walking and driving
			if (wasEat && !flag("eat")) { st.use = 0; }             // the food is gone and the button with it: nothing stays held
			// chat closed some other way than Enter (Back, Esc, the game): put the phone keyboard away too
			if (wasChat && !flag("chat") && field && document.activeElement === field) { field.blur(); }
			if (root) {
				root.classList.toggle("st-playing", p);
				root.classList.toggle("st-container", c);
				root.classList.toggle("st-chat", flag("chat"));
				root.classList.toggle("st-spec", p && flag("spec"));
				root.classList.toggle("st-gun", p && flag("gun"));
				root.classList.toggle("st-ads", p && flag("ads"));
				root.classList.toggle("st-car", p && flag("car"));
				root.classList.toggle("st-eat", p && flag("car") && flag("eat"));
				layoutHotbar();
			}
		},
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
		carmenu: '<path d="M2 3.5h12v1.8H2zm0 3.6h12v1.8H2zm0 3.6h12v1.8H2z"/>'
	};
	function svg(name) { return '<svg viewBox="0 0 16 16" aria-hidden="true">' + ICON[name] + '</svg>'; }
	function button(cls, label, icon, parent) {
		var b = el("button", "st-b " + cls, parent || root, svg(icon));
		b.type = "button";
		b.setAttribute("aria-label", label);
		return b;
	}
	/** a press-and-hold button: on(true) while a finger is on it */
	function holdable(b, on) {
		b.addEventListener("pointerdown", function (e) {
			e.preventDefault();
			try { b.setPointerCapture(e.pointerId); } catch (x) {}
			b.classList.add("on");
			on(true);
		});
		var up = function () { if (b.classList.contains("on")) { b.classList.remove("on"); on(false); } };
		b.addEventListener("pointerup", up);
		b.addEventListener("pointercancel", up);
		b.addEventListener("lostpointercapture", up);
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
		st.mx = st.my = 0; st.jump = st.use = st.attack = st.sprint = 0;
		st.gas = st.brake = st.hb = st.horn = 0;
		if (root) { Array.prototype.forEach.call(root.querySelectorAll(".st-drive.on"), function (b) { b.classList.remove("on"); }); }
		joy = null; look = null;
		if (joyBase) { joyBase.style.display = "none"; }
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
	var joy = null;
	function joyRadius() { return 56 * S.size; }
	function joyDown(e) {
		if (joy) { return; }
		e.preventDefault();
		joy = { id: e.pointerId, x: e.clientX, y: e.clientY };
		joyBase.style.display = "block";
		joyBase.style.transform = "translate(" + (e.clientX - joyRadius()) + "px," + (e.clientY - joyRadius()) + "px)";
		joyKnob.style.transform = "translate(0px,0px)";
	}
	function joyMove(e) {
		if (!joy || e.pointerId !== joy.id) { return; }
		e.preventDefault();
		var R = joyRadius(), dx = e.clientX - joy.x, dy = e.clientY - joy.y, d = Math.hypot(dx, dy);
		var k = d > R ? R / d : 1;
		st.mx = dx * k / R; st.my = dy * k / R;
		st.sprint = d > R * 0.92 && st.my < -0.5 ? 1 : 0;      // pushed all the way forward
		joyKnob.style.transform = "translate(" + (dx * k) + "px," + (dy * k) + "px)";
	}
	function joyUp(e) {
		if (!joy || e.pointerId !== joy.id) { return; }
		joy = null;
		st.mx = st.my = 0; st.sprint = 0;
		joyBase.style.display = "none";
	}

	// ---- world: look / tap / hold ---------------------------------------------------------------------------------------
	var look = null;
	function lookDown(e) {
		if (look) { return; }
		e.preventDefault();
		look = { id: e.pointerId, x: e.clientX, y: e.clientY, sx: e.clientX, sy: e.clientY, t: performance.now(), moved: false };
		if (!S.taps) { return; }
		look.timer = setTimeout(function () {
			if (look && !look.moved) { st.attack = 1; look.held = true; }       // hold = break / attack
		}, HOLD_MS);
	}
	function lookMove(e) {
		if (!look || e.pointerId !== look.id) { return; }
		e.preventDefault();
		st.ldx += e.clientX - look.x; st.ldy += e.clientY - look.y;
		look.x = e.clientX; look.y = e.clientY;
		if (Math.abs(e.clientX - look.sx) + Math.abs(e.clientY - look.sy) > HOLD_SLOP) { look.moved = true; }
	}
	function lookUp(e) {
		if (!look || e.pointerId !== look.id) { return; }
		clearTimeout(look.timer);
		if (look.held) { st.attack = 0; }
		else if (S.taps && !look.moved && e.type === "pointerup") { ev("use"); }        // tap = use / place; on a mob the game hits instead
		look = null;
	}

	// ---- menus: tap / long-press / drag / two-finger scroll -------------------------------------------------------------
	var press = null, scroll = null;
	function canvasXY(e) {
		var c = document.getElementById("game_frame"), r = c ? c.getBoundingClientRect() : { left: 0, top: 0 };
		return Math.round(e.clientX - r.left) + ":" + Math.round(e.clientY - r.top);
	}
	function screenDown(e) {
		e.preventDefault();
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
	function hotbarSlot(e) {
		var r = hotbar.getBoundingClientRect();
		return Math.max(0, Math.min(8, Math.floor((e.clientX - r.left) / (r.width / 9))));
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
		lookZone.addEventListener("pointerdown", lookDown);
		lookZone.addEventListener("pointermove", lookMove);
		["pointerup", "pointercancel"].forEach(function (t) { lookZone.addEventListener(t, lookUp); });
		var joyZone = el("div", "st-zone st-joyzone", root);
		joyZone.addEventListener("pointerdown", joyDown);
		joyZone.addEventListener("pointermove", joyMove);
		["pointerup", "pointercancel"].forEach(function (t) { joyZone.addEventListener(t, joyUp); });
		joyBase = el("div", "st-joy", root);
		joyKnob = el("div", "st-knob", joyBase);

		// menus: one layer catching taps on the game picture
		var screenZone = el("div", "st-zone st-screen", root);
		screenZone.addEventListener("pointerdown", screenDown);
		screenZone.addEventListener("pointermove", screenMove);
		["pointerup", "pointercancel"].forEach(function (t) { screenZone.addEventListener(t, screenUp); });

		// world buttons (right side; left-handed mirrors them)
		var jump = button("st-jump st-w", "Jump", "jump");
		holdable(jump, function (on) { st.jump = on ? 1 : 0; });
		sneakBtn = button("st-sneak st-w", "Sneak", "sneak");
		// walking: tap toggles (hands free for veinmining, crouch-walking); flying: held = fly down
		sneakBtn.addEventListener("pointerdown", function (e) {
			e.preventDefault();
			try { sneakBtn.setPointerCapture(e.pointerId); } catch (x) {}
			sneakBtn.classList.add("on");
			if (flag("fly")) { setSneak(1); } else { setSneak(st.sneak ? 0 : 1); }
		});
		var sneakUp = function () {
			if (!sneakBtn.classList.contains("on")) { return; }
			sneakBtn.classList.remove("on");
			if (flag("fly")) { setSneak(0); }
		};
		["pointerup", "pointercancel", "lostpointercapture"].forEach(function (t) { sneakBtn.addEventListener(t, sneakUp); });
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
		tappable(button("st-drive st-lights", "Headlights", "lights"), function () { ev("carlights"); });
		tappable(button("st-drive st-carmenu", "Car menu", "carmenu"), function () { ev("carmenu"); });

		hotbar = el("div", "st-hotbar st-w", root);
		hotbar.setAttribute("aria-label", "Hotbar");
		hotbar.addEventListener("pointerdown", function (e) {
			e.preventDefault();
			var slot = hotbarSlot(e), id = e.pointerId;
			ev("slot:" + slot);
			try { hotbar.setPointerCapture(id); } catch (x) {}
			var timer = setTimeout(function () { ev("drop"); }, LONG_MS);
			// slide along the bar to pick a slot; a finger that slid is choosing, so no long-press drop (CIN-26)
			var move = function (m) {
				if (m.pointerId !== id) { return; }
				var s2 = hotbarSlot(m);
				if (s2 !== slot) { slot = s2; clearTimeout(timer); ev("slot:" + slot); }
			};
			var up = function (u) {
				if (u.pointerId !== id) { return; }
				clearTimeout(timer);
				hotbar.removeEventListener("pointermove", move);
				hotbar.removeEventListener("pointerup", up);
				hotbar.removeEventListener("pointercancel", up);
			};
			hotbar.addEventListener("pointermove", move);
			hotbar.addEventListener("pointerup", up);
			hotbar.addEventListener("pointercancel", up);
		});

		// top bar (world): pause · chat · inventory · screenshot · talk · more
		var top = el("div", "st-top st-w", root);
		tappable(button("st-t", "Pause", "pause", top), function () { ev("pause"); });
		var chat = button("st-t tc-t", "Chat", "chat", top);                 // tc-t + "Chat": the guard focuses the field
		tappable(chat, function () { ev("chat"); });
		tappable(button("st-t", "Inventory", "inv", top), function () { ev("inv"); });
		tappable(button("st-t", "Screenshot", "shot", top), function () { ev("shot"); });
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
		var more = button("st-t", "More", "more", top);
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

		makeField();
		makeSuggest();
		setInterval(drawSuggest, 150);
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
		window.addEventListener("blur", function () { releaseWorld(); releaseMenu(); });
		document.addEventListener("visibilitychange", function () { if (document.hidden) { releaseWorld(); releaseMenu(); } });
	}
	if (document.body) { build(); } else { document.addEventListener("DOMContentLoaded", build); }
})();
