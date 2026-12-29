// SMP menu background (smp overlay, not upstream): which of our pictures is behind the reconnect screen this time, and fetching it.
// The game itself has only a plain dark one; one set (six faces, ~2 MB) is fetched from objects/menu/<set>-<hash>/, which
// nginx lets the browser keep forever, and decoded off the main thread. SmpMenu (Java) polls once a frame while that screen
// wants a picture. All six faces or nothing: a missing file, a login page or a dead line leaves the dark one.
(function () {
	"use strict";
	var KEY = "smp.menu-set", AGAIN = 60000;
	// client/post_stage.py puts the names here; untouched (a build without pictures) nothing matches
	var SETS = "@@SMP_MENU_SETS@@".split(" ").filter(function (s) { return /^[a-z]+-[0-9a-f]{12}$/.test(s); });
	var FACES = [1, 3, 5, 4, 0, 2];                  // the order the game's cube texture takes them in
	var last = null, choice = null, failed = [], failedAt = 0, job = null, taken = null;
	try { last = localStorage.getItem(KEY); } catch (e) {}
	var name = function (s) { return s.split("-")[0]; };

	// never the one seen last (known by name: a set that was drawn again is still the same picture)
	var pick = function () {
		var left = SETS.filter(function (s) { return failed.indexOf(s) < 0 && (SETS.length < 2 || name(s) !== last); });
		return left.length ? left[Math.floor(Math.random() * left.length)] : null;
	};
	var close = function (bitmaps) {
		bitmaps.forEach(function (b) { try { b.close(); } catch (e) {} });
	};
	var start = function (px) {
		choice = choice || pick();
		if (!choice) { failedAt = performance.now(); return; }
		var j = job = { set: choice, bitmaps: [], size: 0, dropped: false }, stop = new AbortController();
		var how = { imageOrientation: "flipY", premultiplyAlpha: "none", colorSpaceConversion: "none" };
		if (px > 0) { how.resizeWidth = how.resizeHeight = px; how.resizeQuality = "high"; }
		// (/game/ also from the other game pages: the same files, so the browser keeps them once)
		Promise.all(FACES.map(function (f, i) {
			return fetch("/game/objects/menu/" + j.set + "/" + f + ".webp",
				{ credentials: "same-origin", redirect: "error", priority: "low", signal: stop.signal }).then(function (r) {
				if (!r.ok) { throw new Error(f + ".webp: " + r.status); }
				return r.blob();                     // read to the end even when dropped: then it is in the cache next time
			}).then(function (b) {
				return j.dropped ? null : createImageBitmap(b, how);
			}).then(function (b) {
				if (!b) { return; }
				if (j.dropped) { b.close(); } else { j.bitmaps[i] = b; }
			});
		})).then(function () {
			if (j.dropped) { return; }
			var w = j.bitmaps[0].width;
			if (!j.bitmaps.every(function (b) { return b.width === w && b.height === w; })) { throw new Error("faces differ"); }
			j.size = w;
		}).catch(function (e) {
			console.warn("[smp] menu background " + j.set + ": " + e);
			stop.abort();
			failed.push(j.set);
			if (choice === j.set) { choice = null; }
			if (job === j) { api.drop(); }
			j.dropped = true;
		});
	};

	var api = {
		// a menu wants a picture (px > 0: this many pixels a side, for devices with little memory): its size once it's ready
		poll: function (px) {
			if (!SETS.length) { return 0; }
			if (!job) {
				if (failedAt) {
					if (performance.now() - failedAt < AGAIN) { return 0; }
					failed = []; failedAt = 0;
				}
				start(px);
			}
			return job ? job.size : 0;
		},
		// hands the bitmaps to CubeMapTexture's own upload, which closes them
		take: function () {
			var j = job;
			job = null;
			if (!j || !j.size) { return; }
			taken = j.set;
			window.__minecraftPanoramaBitmaps = { promise: null, bitmaps: j.bitmaps, width: j.size, height: j.size, ready: true, consumed: false };
		},
		// it is on the screen
		shown: function () {
			last = name(taken);
			choice = null;
			failed = [];
			try { localStorage.setItem(KEY, last); } catch (e) {}
		},
		// no menu any more: nothing stays in memory (the choice stays: nobody has seen it yet)
		drop: function () {
			var j = job;
			job = null;
			if (j) { j.dropped = true; close(j.bitmaps.filter(Boolean)); j.bitmaps = []; }
		}
	};
	try { Object.defineProperty(window, "__smpMenu", { value: Object.freeze(api) }); } catch (e) {}
})();
