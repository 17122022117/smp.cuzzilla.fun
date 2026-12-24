// smp.cuzzilla.fun crash tip (owner, 2026-12-14: the iPhone home-screen app crashed on join twice, Safari said "A problem
// repeatedly occurred", and nobody would know why). Inlined into index.html by client/apply_smp.py with the others.
// How a crash is seen: each game page keeps a record in localStorage (beat every 2 s, "hidden" while in the
// background) and removes it on pagehide. A record that's still there on the next load, wasn't hidden, is recent
// (< 3 min) and whose page doesn't answer on a BroadcastChannel (other open tabs do) = that page died: the browser
// killed it, nearly always for memory. Then a card says so and what helps. A page iOS closed in the background (hidden)
// is not a crash. Never blocks playing.
// The game asks for the verdict (overlay SmpCrashRecover: a memory kill right after a heavy settings change is undone at
// the next boot) and, when it changed something, adds that one line to this card (recovered) instead of a second message.
(function () {
	"use strict";
	if (window.__smpCrash) { return; }
	// automated browsers (e2e closes pages without pagehide all the time) only get it when a test asks for it
	if (navigator.webdriver && !window.__smpCrashTest) {
		window.__smpCrash = { shown: function () { return false; }, hide: function () {},
			verdict: function () { return 0; }, recovered: function () { return false; } };
		return;
	}
	// one localStorage key per page (smp.alive:<id>): a shared map rewritten by every tab's heartbeat lost entries when a
	// tab wrote back a slightly stale copy (Chromium syncs storage between tabs asynchronously)
	var PFX = "smp.alive:", LOG = "smp.crashes", RECENT = 180000, card = null, verdict = -1, said = null;
	var id = Math.random().toString(36).slice(2) + Date.now().toString(36), start = Date.now();
	var ua = navigator.userAgent || "";
	var ios = /iPhone|iPad|iPod/.test(ua) || (/Macintosh/.test(ua) && (navigator.maxTouchPoints | 0) > 1);
	var mobile = ios || /Android|Mobile/.test(ua);
	var homeScreen = !!navigator.standalone || (function () {
		try { return matchMedia("(display-mode: standalone)").matches; } catch (e) { return false; }
	})();

	function read(k, d) { try { return JSON.parse(localStorage.getItem(k) || "null") || d; } catch (e) { return d; } }
	function write(k, v) { try { localStorage.setItem(k, JSON.stringify(v)); } catch (e) {} }
	var hidden = document.hidden, closed = false;
	function records() {
		var m = {};
		try {
			for (var i = 0; i < localStorage.length; i++) {
				var k = localStorage.key(i);
				if (k && k.indexOf(PFX) === 0) { m[k.slice(PFX.length)] = read(k, null); }
			}
		} catch (e) {}
		return m;
	}
	function drop(k) { try { localStorage.removeItem(PFX + k); } catch (e) {} }
	try { localStorage.removeItem("smp.alive"); } catch (e) {}    // the old shared map (before 2026-12-15)
	function beat() {
		if (closed) { return; }
		write(PFX + id, { t: Date.now(), s: start, h: hidden });
	}
	function gone() {
		closed = true;
		drop(id);
	}

	// ---------------------------------------------------------------- who is still alive
	var chan = null;
	try { chan = new BroadcastChannel("smp-alive"); } catch (e) {}
	if (chan) {
		chan.onmessage = function (e) {
			if (e.data && e.data.ask && !closed) { chan.postMessage({ alive: id }); }
		};
	}

	function check() {
		var m = records(), now = Date.now(), maybe = [];
		Object.keys(m).forEach(function (k) {
			var r = m[k];
			if (k === id || !r) { return; }
			if (!r.h && now - r.t < RECENT) { maybe.push(k); }
		});
		var decide = function (alive) {
			var mm = records(), dead = [];
			Object.keys(mm).forEach(function (k) {
				if (k === id || alive[k]) { return; }
				if (maybe.indexOf(k) >= 0) { dead.push(k); }
				drop(k);                               // dead, hidden or old: never looked at again
			});
			if (!dead.length) { verdict = 0; return; }
			var log = read(LOG, []).filter(function (t) { return now - t < 15 * 60000; });
			log.push(now);
			write(LOG, log);
			verdict = log.length;
			show(log.length);
		};
		if (!maybe.length) { decide({}); return; }
		if (!chan) {                                   // no BroadcastChannel (Safari < 15.4): only clearly stopped beats
			var a = {};
			maybe.forEach(function (k) { if (now - m[k].t < 5000) { a[k] = true; } });
			decide(a);
			return;
		}
		var alive = {};
		var listen = function (e) { if (e.data && e.data.alive) { alive[e.data.alive] = true; } };
		chan.addEventListener("message", listen);
		chan.postMessage({ ask: true });
		setTimeout(function () { chan.removeEventListener("message", listen); decide(alive); }, 700);
	}

	// ---------------------------------------------------------------- the card
	function el(tag, css, text) {
		var e = document.createElement(tag);
		if (css) { e.style.cssText = css; }
		if (text) { e.textContent = text; }
		return e;
	}

	function show(times) {
		if (card) { return; }
		card = el("div", "position:fixed;left:50%;top:50%;transform:translate(-50%,-50%);z-index:1003;" +
			"width:min(440px,calc(100vw - 32px));max-height:calc(100vh - 32px);overflow:auto;box-sizing:border-box;" +
			"background:rgba(5,6,7,0.94);border:1px solid #4f7a52;border-radius:6px;padding:14px 16px;" +
			"font:14px/1.45 system-ui,sans-serif;color:#e9ecef;pointer-events:auto");
		card.id = "smp-crash";
		card.setAttribute("role", "alert");
		card.appendChild(el("div", "color:#8fd19e;font-weight:600;margin-bottom:6px",
			times > 1 ? "▚ the game closed by itself again (" + times + "× in 15 min)" : "▚ the game closed by itself last time"));
		said = el("div", "color:#e9ecef;margin-bottom:6px;display:none");
		said.id = "smp-crash-fixed";
		card.appendChild(said);
		card.appendChild(el("div", "color:#9aa3a8;margin-bottom:6px", (mobile ? "your phone" : "the browser") +
			" ran out of memory for it. the game needs a lot, so give it room:"));
		var how = [];
		how.push(mobile ? "close the other tabs in this browser, and apps you aren't using" : "close other tabs, especially heavy ones");
		how.push("Options → Video Settings: lower Render Distance (" + (mobile ? "6 is plenty on a phone" : "try 8") + ")");
		if (ios && homeScreen) {
			how.push("still happening? remove the smp from your home screen and add it again (open the link, Share → Add to Home Screen)");
		} else if (mobile) {
			how.push("still happening? restart the phone, then open the link fresh");
		}
		how.forEach(function (h) { card.appendChild(el("div", "margin:4px 0;padding-left:12px;text-indent:-12px", "· " + h)); });
		var bar = el("div", "display:flex;justify-content:flex-end;margin-top:10px");
		var ok = el("button", "background:#4f7a52;color:#e9ecef;border:0;border-radius:4px;padding:6px 16px;cursor:pointer;" +
			(mobile ? "min-height:40px" : ""), "OK");
		ok.type = "button";
		ok.addEventListener("click", hide);
		bar.appendChild(ok);
		card.appendChild(bar);
		document.body.appendChild(card);
		document.addEventListener("pointerlockchange", function () { if (document.pointerLockElement) { hide(); } });
	}

	function hide() {
		if (card && card.parentNode) { card.parentNode.removeChild(card); }
		card = null;
		said = null;
	}

	// the game undid a heavy settings change: one line in this card (false = the card is gone, the game says it in chat)
	function recovered(line) {
		if (!card || !said) { return false; }
		said.textContent = "· " + line;
		said.style.display = "";
		return true;
	}

	// ---------------------------------------------------------------- wiring
	document.addEventListener("visibilitychange", function () { hidden = document.hidden; beat(); });
	window.addEventListener("pagehide", gone);
	window.addEventListener("pageshow", function (e) { if (e.persisted) { closed = false; hidden = document.hidden; beat(); } });
	setInterval(beat, 2000);
	beat();
	window.__smpCrash = { shown: function () { return !!card; }, hide: hide, id: function () { return id; },
		verdict: function () { return verdict; }, recovered: recovered };
	var run = function () { check(); };
	if (document.readyState === "loading") { document.addEventListener("DOMContentLoaded", run); } else { run(); }
})();
