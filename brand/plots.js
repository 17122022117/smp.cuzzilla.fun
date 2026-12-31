// The waiting page of a sleeping server (the plots, Brawl: gateway/smpgate/plots.py): counts the seconds and goes in as soon as it is up.
(function () {
	var box = document.getElementById("plots-wait"), began = Date.now(), late = false, full = false, usual = null;
	if (!box) return;
	var place = box.dataset.place;
	function show() {
		var s = Math.floor((Date.now() - began) / 1000);
		box.textContent = full ? box.dataset.full : late ? box.dataset.late : s + " s" + (usual ? " (last time it took " + usual + " s)" : "");
	}
	function ask() {
		fetch("/" + place + "-status", { cache: "no-store", credentials: "same-origin" }).then(function (r) {
			if (r.status === 403) { location.href = "/"; return null; }
			return r.ok ? r.json() : null;
		}).then(function (j) {
			if (!j) return;
			if (j.up) { location.replace("/" + place + "/"); return; }
			began = Date.now() - j.seconds * 1000;
			usual = j.usual;
			late = j.late;
			full = !!j.full;
			show();
		}).catch(function () { /* the site restarts: the next try counts */ }).then(function () { setTimeout(ask, 2000); });
	}
	setInterval(show, 1000);
	show();
	ask();
})();
