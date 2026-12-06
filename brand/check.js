// smp.cuzzilla.fun gate pages: the game needs WebAssembly GC (Chrome/Edge 119+, Firefox 120+, Safari 18.2+). Some
// in-app browsers (link previews, old phones) don't have it: say so before anyone logs in and waits for nothing.
(function () {
  var gc = new Uint8Array([0, 97, 115, 109, 1, 0, 0, 0, 1, 3, 1, 95, 0]); // (module (type (struct)))
  var ok = false;
  try { ok = typeof WebAssembly === "object" && WebAssembly.validate(gc); } catch (e) { ok = false; }
  if (ok) return;
  var main = document.querySelector("main");
  if (!main) return;
  var p = document.createElement("p");
  p.className = "lead browser-warn";
  p.textContent = "This browser can't run the game. Open play.smp.cuzzilla.fun in Chrome, Edge, Firefox or an " +
    "up-to-date Safari (not an app's built-in browser).";
  main.insertBefore(p, main.querySelector(".btn") || null);
})();
