// smp.cuzzilla.fun teaser. Everything the page knows comes from /api/state, which only ever contains
// what has already been revealed. There is nothing to find in here. Nice try though.
"use strict";

const $ = (s, r = document) => r.querySelector(s);
const NS = "http://www.w3.org/2000/svg";
const sleep = (ms) => new Promise((r) => setTimeout(r, ms));
const store = {
  get(k) { try { return localStorage.getItem(k); } catch { return null; } },
  set(k, v) { try { localStorage.setItem(k, v); } catch { /* private mode */ } },
};

let state = null;
let offset = 0;      // server clock - local clock
let run = 0;         // bumps on every new sequence/skip; stale sequences stop themselves
let nextPressed = null;
const now = () => Date.now() + offset;

class Cancelled extends Error {}
const check = (tok) => { if (tok !== run) throw new Cancelled(); };
const wait = async (ms, tok) => { const end = performance.now() + ms; while (performance.now() < end) { await sleep(Math.min(120, end - performance.now())); check(tok); } };

// ---------------------------------------------------------------- state
async function loadState() {
  const t0 = Date.now();
  const res = await fetch("/api/state", { cache: "no-store" });
  if (!res.ok) throw new Error("state " + res.status);
  const s = await res.json();
  offset = s.now - (t0 + Date.now()) / 2;
  state = s;
  return s;
}

// ---------------------------------------------------------------- sound (all synthesized, no samples)
const audio = { ctx: null, master: null, drone: null };
function initAudio() {
  if (audio.ctx) { audio.ctx.resume(); return; }
  const AC = window.AudioContext || window.webkitAudioContext;
  if (!AC) return;
  const ctx = new AC();
  const comp = ctx.createDynamicsCompressor();
  const master = ctx.createGain();
  master.gain.value = 0.9;
  master.connect(comp).connect(ctx.destination);
  audio.ctx = ctx; audio.master = master;
}
function noiseBuffer(ctx, secs) {
  const b = ctx.createBuffer(1, ctx.sampleRate * secs, ctx.sampleRate);
  const d = b.getChannelData(0);
  for (let i = 0; i < d.length; i++) d[i] = (Math.random() * 2 - 1) * Math.pow(1 - i / d.length, 2);
  return b;
}
function boom(power = 1) {
  const { ctx, master } = audio; if (!ctx) return;
  const t = ctx.currentTime;
  const o = ctx.createOscillator(), g = ctx.createGain();
  o.type = "sine"; o.frequency.setValueAtTime(78, t); o.frequency.exponentialRampToValueAtTime(26, t + 1.8);
  g.gain.setValueAtTime(0.0001, t); g.gain.exponentialRampToValueAtTime(0.95 * power, t + 0.03); g.gain.exponentialRampToValueAtTime(0.0001, t + 3.2);
  o.connect(g).connect(master); o.start(t); o.stop(t + 3.3);
  const n = ctx.createBufferSource(), f = ctx.createBiquadFilter(), ng = ctx.createGain();
  n.buffer = noiseBuffer(ctx, 2.2); f.type = "lowpass"; f.frequency.setValueAtTime(900, t); f.frequency.exponentialRampToValueAtTime(90, t + 1.6);
  ng.gain.value = 0.55 * power; n.connect(f).connect(ng).connect(master); n.start(t);
  shake();
}
function hit() {
  const { ctx, master } = audio; if (!ctx) return;
  const t = ctx.currentTime, o = ctx.createOscillator(), g = ctx.createGain();
  o.type = "triangle"; o.frequency.setValueAtTime(140, t); o.frequency.exponentialRampToValueAtTime(45, t + 0.25);
  g.gain.setValueAtTime(0.5, t); g.gain.exponentialRampToValueAtTime(0.0001, t + 0.4);
  o.connect(g).connect(master); o.start(t); o.stop(t + 0.45);
}
function drone(on) {
  const { ctx, master } = audio; if (!ctx) return;
  const t = ctx.currentTime;
  if (on && !audio.drone) {
    const g = ctx.createGain(), f = ctx.createBiquadFilter();
    f.type = "lowpass"; f.frequency.value = 240; f.Q.value = 4;
    g.gain.setValueAtTime(0.0001, t); g.gain.exponentialRampToValueAtTime(0.09, t + 4);
    const oscs = [55, 55.37, 82.6, 27.5].map((hz, i) => {
      const o = ctx.createOscillator(); o.type = i === 3 ? "sine" : "sawtooth"; o.frequency.value = hz; o.connect(f); o.start(t); return o;
    });
    const lfo = ctx.createOscillator(), lg = ctx.createGain();
    lfo.frequency.value = 0.07; lg.gain.value = 120; lfo.connect(lg).connect(f.frequency); lfo.start(t);
    f.connect(g).connect(master);
    audio.drone = { g, oscs: [...oscs, lfo] };
  } else if (!on && audio.drone) {
    const d = audio.drone; audio.drone = null;
    d.g.gain.cancelScheduledValues(t); d.g.gain.setValueAtTime(Math.max(d.g.gain.value, 0.0001), t);
    d.g.gain.exponentialRampToValueAtTime(0.0001, t + 2.5);
    d.oscs.forEach((o) => o.stop(t + 2.6));
  }
}
const REDUCED = matchMedia("(prefers-reduced-motion: reduce)").matches;
function shake() {
  if (REDUCED) return;
  const s = $("#stage"); s.classList.remove("shake"); void s.offsetWidth; s.classList.add("shake");
}

// ---------------------------------------------------------------- atmosphere (dust + smoke)
function startFx() {
  const c = $("#fx"), g = c.getContext("2d");
  const reduce = matchMedia("(prefers-reduced-motion: reduce)").matches;
  // phones: the canvas is a soft background, so 1x pixels and ~30 fps are plenty, and nothing is drawn while the
  // page scrolls (that frame time belongs to the scroll)
  const light = matchMedia("(pointer: coarse), (max-width: 760px)").matches;
  let w, h, dpr, dust, smoke, puff, lastScroll = 0, lastDraw = 0;
  addEventListener("scroll", () => { lastScroll = performance.now(); }, { passive: true });
  // one pre-rendered smoke blob, drawn scaled: no new radial gradient per blob per frame
  puff = document.createElement("canvas"); puff.width = puff.height = 128;
  { const pg = puff.getContext("2d"), gr = pg.createRadialGradient(64, 64, 0, 64, 64, 64);
    gr.addColorStop(0, "rgba(120,140,130,1)"); gr.addColorStop(1, "rgba(120,140,130,0)");
    pg.fillStyle = gr; pg.fillRect(0, 0, 128, 128); }
  const resize = () => {
    dpr = light ? 1 : Math.min(devicePixelRatio || 1, 2); w = innerWidth; h = innerHeight;
    c.width = w * dpr; c.height = h * dpr; g.setTransform(dpr, 0, 0, dpr, 0, 0);
    const n = Math.round(Math.min(160, (w * h) / 9000));
    dust = Array.from({ length: n }, () => ({ x: Math.random() * w, y: Math.random() * h, r: Math.random() * 1.4 + 0.3,
      vx: (Math.random() - 0.5) * 0.12, vy: -Math.random() * 0.18 - 0.02, a: Math.random() * 0.6 + 0.2, p: Math.random() * 6.28 }));
    smoke = Array.from({ length: 7 }, (_, i) => ({ x: Math.random() * w, y: h * (0.35 + Math.random() * 0.7),
      r: Math.max(w, h) * (0.25 + Math.random() * 0.25), vx: (Math.random() - 0.5) * 0.15, p: i }));
  };
  resize(); addEventListener("resize", resize);
  const frame = (t) => {
    requestAnimationFrame(frame);
    if (t - lastScroll < 250 || (light && t - lastDraw < 32)) return;
    lastDraw = t;
    g.clearRect(0, 0, w, h);
    for (const s of smoke) {
      s.x += s.vx; if (s.x < -s.r) s.x = w + s.r; if (s.x > w + s.r) s.x = -s.r;
      g.globalAlpha = 0.035 + 0.015 * Math.sin(t / 4000 + s.p);
      g.drawImage(puff, s.x - s.r, s.y - s.r, s.r * 2, s.r * 2);
    }
    g.globalAlpha = 1;
    for (const d of dust) {
      if (!reduce) { d.x += d.vx + Math.sin(t / 3000 + d.p) * 0.05; d.y += d.vy; }
      if (d.y < -5) { d.y = h + 5; d.x = Math.random() * w; }
      const inBeam = Math.abs(d.x - w / 2) < w * 0.22 ? 1 : 0.35;
      g.fillStyle = `rgba(210,230,215,${d.a * inBeam * (0.6 + 0.4 * Math.sin(t / 900 + d.p))})`;
      g.beginPath(); g.arc(d.x, d.y, d.r, 0, 6.283); g.fill();
    }
  };
  requestAnimationFrame(frame);
}

// ---------------------------------------------------------------- chairs
function svg(tag, attrs, parent) {
  const e = document.createElementNS(NS, tag);
  for (const [k, v] of Object.entries(attrs)) e.setAttribute(k, v);
  if (parent) parent.append(e);
  return e;
}
function chair(name) {
  const s = svg("svg", { viewBox: "0 0 300 380", class: "chair" + (name ? "" : " empty"), "aria-hidden": "true" });
  for (const [x1, x2] of [[80, 220], [220, 80]]) svg("line", { x1, y1: 222, x2, y2: 360, stroke: "url(#metal)", "stroke-width": 11, "stroke-linecap": "round" }, s);
  svg("rect", { x: 56, y: 354, width: 70, height: 9, rx: 3, fill: "#1d2124" }, s);
  svg("rect", { x: 174, y: 354, width: 70, height: 9, rx: 3, fill: "#1d2124" }, s);
  svg("rect", { x: 70, y: 198, width: 160, height: 22, fill: "url(#canvasG)" }, s);
  for (const x of [62, 224]) svg("rect", { x, y: 16, width: 14, height: 214, rx: 4, fill: "url(#metalV)" }, s);
  svg("rect", { x: 36, y: 150, width: 52, height: 10, rx: 4, fill: "url(#metal)" }, s);
  svg("rect", { x: 212, y: 150, width: 52, height: 10, rx: 4, fill: "url(#metal)" }, s);
  svg("rect", { x: 76, y: 36, width: 148, height: 80, fill: "url(#canvasG)" }, s);
  for (const y of [42, 110]) svg("line", { x1: 80, y1: y, x2: 220, y2: y, stroke: "rgba(255,255,255,.09)", "stroke-dasharray": "4 4" }, s);
  if (name) {
    const t = svg("text", { x: 150, y: 90, "text-anchor": "middle", class: "chair-name" }, s);
    t.textContent = name;
    if (name.length * 16 > 136) { t.setAttribute("textLength", 136); t.setAttribute("lengthAdjust", "spacingAndGlyphs"); }
  }
  return s;
}

// ---------------------------------------------------------------- countdown
function renderCountdowns() {
  if (!state) return;
  let ms = Math.max(0, state.target - now());
  const parts = [["DAYS", 86400e3], ["HOURS", 3600e3], ["MINUTES", 60e3], ["SECONDS", 1e3]].map(([l, u]) => {
    const v = Math.floor(ms / u); ms -= v * u; return [l, String(v).padStart(2, "0")];
  });
  for (const el of document.querySelectorAll("[data-countdown]")) {
    if (!el.children.length) {
      parts.forEach(([l], i) => {
        if (i) { const sep = document.createElement("span"); sep.className = "sep"; sep.textContent = ":"; el.append(sep); }
        const u = document.createElement("div"); u.className = "unit";
        u.innerHTML = '<span class="num"></span><span class="lbl"></span>';
        u.lastChild.textContent = l; el.append(u);
      });
    }
    el.querySelectorAll(".num").forEach((n, i) => { if (n.textContent !== parts[i][1]) n.textContent = parts[i][1]; });
  }
  const nx = $("#nextTx");
  if (state.nextRevealAt) {
    let d = Math.max(0, state.nextRevealAt - now());
    const dd = Math.floor(d / 86400e3); d -= dd * 86400e3;
    const hh = Math.floor(d / 3600e3); d -= hh * 3600e3;
    const mm = Math.floor(d / 60e3);
    nx.textContent = `next transmission in ${dd ? dd + "d " : ""}${String(hh).padStart(2, "0")}h ${String(mm).padStart(2, "0")}m`;
  }
  if (!state.finale && now() >= state.target && !refreshing && mayRefresh()) refresh();
  const sig = $(".signal");                        // the test plot closes 24 h before the season: hide its box then
  if (sig) sig.hidden = now() >= state.target - 24 * 3600e3;
}

// ---------------------------------------------------------------- views
let shownBefore = false;
function show(id) {
  const first = !shownBefore;
  shownBefore = true;
  const changed = document.body.dataset.view !== id;
  for (const v of ["gate", "stage", "hub", "finale"]) $("#" + v).hidden = v !== id;
  document.body.dataset.view = id;
  if (changed && !first) {                        // keyboard/screen reader users land in the new view (not on page load:
                                                   // that drew a focus box on the heading until the first tap)
    const f = $("#" + id).querySelector("button:not([hidden]), a, h1");
    if (f) { if (!f.matches("button, a")) f.tabIndex = -1; f.focus({ preventScroll: true }); }
  }
}

function headline(card, el) {
  el.replaceChildren();
  el.append("WILL ");
  if (card.notReturn) { const em = document.createElement("em"); em.textContent = "NOT"; el.append(em, " "); }
  el.append("RETURN IN ");
  const b = document.createElement("b"); b.textContent = "SMP.CUZZILLA.FUN"; el.append(b);
}

// a reveal that arrived while the hub was open: the hub keeps showing the previous card until it's been played
let unplayed = null;
function renderHub() {
  const s = state;
  if (s.finale) { show("finale"); return; }
  const hold = unplayed && s.current.key === unplayed && s.archive.length > 0;
  const c = hold ? s.archive[0] : s.current;
  const archive = hold ? s.archive.slice(1) : s.archive;
  $("#txNo").textContent = `// transmission ${String(archive.length + 1).padStart(2, "0")}`;
  $("#heroName").textContent = c.title;
  headline(c, $("#heroLine"));
  const aka = $("#heroAka"); aka.replaceChildren();
  const names = c.title.toLowerCase() === c.name.toLowerCase() ? c.nicknames : [c.name, ...c.nicknames];
  names.forEach((n, i) => { aka.append(i ? " · " : "aka "); const sp = document.createElement("span"); sp.textContent = n; aka.append(sp); });
  $("#heroChair").replaceChildren(chair(c.title));
  $("#replay").onclick = () => play(c);

  $("#more").hidden = false;
  $(".more-line").textContent = s.moreComing ? "MORE WILL RETURN." : "ALL HAVE RETURNED.";
  $("#nextTx").hidden = !s.moreComing;
  const ghosts = $(".ghosts");
  if (!ghosts.children.length) for (let i = 0; i < 3; i++) ghosts.append(chair(null));
  ghosts.hidden = !s.moreComing;

  const row = $("#archive"); row.replaceChildren();
  $("#archiveWrap").hidden = !archive.length;
  for (const a of archive) {
    const b = document.createElement("button");
    b.className = "archive-item"; b.type = "button"; b.title = `replay: ${a.title}`;
    const nm = document.createElement("span"); nm.className = "nm" + (a.notReturn ? " not" : ""); nm.textContent = a.title;
    b.append(chair(a.title), nm);
    b.onclick = () => play(a);
    row.append(b);
  }
  renderEggs();
  show("hub");
}

// hidden images some players come with. They are where they are. Go look.
const EGG_SPOTS = [["left", "bottom", 14, 44], ["right", "top", 64, 18], ["left", "top", 52, 64], ["right", "bottom", 90, 46]];
function renderEggs() {
  const box = $("#eggs"); box.replaceChildren();
  const cards = [state.current, ...state.archive].filter((c) => c && c.hidden);
  cards.forEach((c, i) => {
    const [h, v, dh, dv] = EGG_SPOTS[i % EGG_SPOTS.length];
    const img = new Image(); img.src = c.hidden; img.alt = ""; img.className = "egg";
    img.style[h] = dh + "px"; img.style[v] = dv + "px";
    img.onclick = () => { const lb = $("#lightbox"); lb.firstElementChild.src = c.hidden; lb.hidden = false; };
    box.append(img);
  });
}
$("#lightbox").addEventListener("click", (e) => { e.currentTarget.hidden = true; });
addEventListener("keydown", (e) => { if (e.key === "Escape" && !$("#lightbox").hidden) $("#lightbox").hidden = true; });

// ---------------------------------------------------------------- the sequence
async function card(el, holdMs, tok, keep = false) {
  const box = $("#cards");
  box.replaceChildren(el);
  await wait(holdMs, tok);
  if (!keep) { el.classList.add("out"); await wait(650, tok); }
}
function textCard(cls, text) { const d = document.createElement("div"); d.className = "card " + cls; d.textContent = text; return d; }

function stopMedia() {
  document.querySelectorAll("#stage video, #stage audio").forEach((m) => { m.pause(); m.removeAttribute("src"); m.load(); });
  if (audio.sfx) { audio.sfx.pause(); audio.sfx = null; }
  $("#screen").replaceChildren(); $("#extrasL").replaceChildren(); $("#extrasR").replaceChildren();
}

let playing = null;
async function play(c) {
  playing = c;
  const tok = ++run;
  initAudio(); stopMedia();
  const stage = $("#stage");
  stage.className = "view"; $("#act").hidden = true; $("#next").hidden = true; $("#cards").replaceChildren();
  $("#chairWrap").replaceChildren(chair(c.title));
  show("stage");
  try {
    drone(true);
    await wait(120, tok); stage.classList.add("lit");
    await wait(2800, tok);
    boom();
    if (c.onName) { audio.sfx = new Audio(c.onName); audio.sfx.play().catch(() => {}); }
    await card(textCard("name", c.title), 3000, tok);

    const line = document.createElement("div"); line.className = "card line";
    if (c.notReturn) {
      line.append("WILL ");
      await card(line, 900, tok, true);
      const em = document.createElement("em"); em.textContent = "NOT"; line.append(em); boom(0.7);
      await wait(1300, tok);
      line.append(" RETURN IN"); await wait(1900, tok);
      line.classList.add("out"); await wait(650, tok);
    } else {
      line.textContent = "WILL RETURN IN";
      await card(line, 2500, tok);
    }
    boom(1.2);
    const wm = document.createElement("div"); wm.className = "card wordmark"; wm.innerHTML = "<i>SMP.</i>CUZZILLA<span>.FUN</span>";
    await card(wm, 3400, tok);

    const names = c.title.toLowerCase() === c.name.toLowerCase() ? c.nicknames : [c.name, ...c.nicknames];
    if (names.length) {
      const aka = document.createElement("div"); aka.className = "card aka";
      const lab = document.createElement("span"); lab.className = "label"; lab.textContent = "A.K.A."; aka.append(lab);
      $("#cards").replaceChildren(aka);
      await wait(700, tok);
      for (const n of names) {
        const s = document.createElement("span");
        s.className = "nick" + (n.length > 40 ? " xlong" : n.length > 18 ? " long" : "");
        s.textContent = n; aka.append(s); hit(); shake();
        await wait(1100, tok);
      }
      await wait(1500, tok);
      aka.classList.add("out"); await wait(650, tok);
    }
    if (c.tagline) await card(textCard("tag", c.tagline), 2200, tok);

    if (c.act && c.act.steps.length) await act(c, tok);
    drone(false);
    played(c);
    renderHub();
  } catch (e) {
    if (!(e instanceof Cancelled)) { console.error(e); drone(false); renderHub(); }
  }
}

function mediaEl(tag, src, opts = {}) {
  const m = document.createElement(tag);
  m.src = src; m.preload = "auto"; m.playsInline = true;
  if (opts.loop) m.loop = true;
  if (opts.cls) m.className = opts.cls;
  return m;
}
async function start(m) {
  try { await m.play(); } catch {
    // the browser refused (iOS blocks sound some seconds after the last tap): one tap continues, never a silent hang
    const b = document.createElement("button");
    b.type = "button"; b.className = "btn small tap-play"; b.textContent = "▶ TAP TO PLAY";
    b.onclick = () => { m.play().catch(() => {}); b.remove(); };
    (m.closest("#screen") || $("#screen")).append(b);
    b.focus({ preventScroll: true });
  }
}
// resolves when the element ends, errors, or "next" is pressed; throws when the sequence is cancelled
function until(m, tok, maxMs = Infinity) {
  return new Promise((resolve, reject) => {
    const started = performance.now();
    const done = () => { clearInterval(iv); resolve(); };
    if (m) { m.addEventListener("ended", done, { once: true }); m.addEventListener("error", done, { once: true }); }
    nextPressed = done;
    const iv = setInterval(() => {
      if (tok !== run) { clearInterval(iv); reject(new Cancelled()); }
      else if (performance.now() - started > maxMs) done();
    }, 150);
  });
}

async function act(c, tok) {
  $("#stage").classList.add("acting");
  $("#act").hidden = false; $("#next").hidden = false;
  for (const x of c.act.extras || []) {
    const img = new Image(); img.src = x.src; img.alt = ""; if (x.place === "poster") img.className = "poster";
    (x.place === "poster" ? $("#extrasL") : $("#extrasR")).append(img);
  }
  for (const step of c.act.steps) {
    check(tok);
    const scr = $("#screen");
    scr.replaceChildren(); scr.className = "screen k-" + step.kind;
    if (step.kind === "video") {
      const v = mediaEl("video", step.src);
      v.addEventListener("loadedmetadata", () => { if (v.videoHeight > v.videoWidth) scr.classList.add("portrait"); }, { once: true });
      scr.append(v); await start(v); await until(v, tok);
    } else if (step.kind === "overlay") {
      // the second video slowly takes over the first one
      const base = mediaEl("video", step.base, { loop: true, cls: "layer" });
      const top = mediaEl("video", step.top, { cls: "layer" });
      top.style.opacity = "0"; top.volume = 0; top.muted = true;   // iOS ignores .volume: muted does work
      scr.append(base, top);
      await start(base); await start(top);
      const t0 = performance.now(), fade = (step.fade || 8) * 1000;
      const iv = setInterval(() => {
        const k = Math.min(1, (performance.now() - t0) / fade);
        top.style.opacity = String(k); top.volume = k; base.volume = Math.max(0, 1 - k);
        top.muted = k < 0.5; base.muted = k >= 0.5;
        if (k >= 1) { base.pause(); clearInterval(iv); }
      }, 80);
      try { await until(top, tok); } finally { clearInterval(iv); }
    } else if (step.kind === "image") {
      const img = new Image(); img.src = step.src; img.alt = ""; scr.append(img);
      await until(null, tok, (step.hold || 6) * 1000);
    } else if (step.kind === "imageAudio") {
      const img = new Image(); img.src = step.image; img.alt = "";
      const a = mediaEl("audio", step.audio);
      const np = document.createElement("span"); np.className = "now-playing"; np.textContent = "♪ NOW PLAYING";
      scr.append(img, a, np); await start(a); await until(a, tok);
    } else if (step.kind === "audio") {
      const a = mediaEl("audio", step.src);
      const cv = document.createElement("canvas"); cv.width = 900; cv.height = 260;
      const np = document.createElement("span"); np.className = "now-playing"; np.textContent = "♪ " + (step.label || "NOW PLAYING");
      scr.append(cv, np, a);
      let raf = 0;
      if (audio.ctx) {
        const an = audio.ctx.createAnalyser(); an.fftSize = 256;
        audio.ctx.createMediaElementSource(a).connect(an).connect(audio.ctx.destination);
        const data = new Uint8Array(an.frequencyBinCount), g = cv.getContext("2d");
        const draw = () => {
          an.getByteFrequencyData(data); g.clearRect(0, 0, cv.width, cv.height);
          const n = 64, bw = cv.width / n;
          for (let i = 0; i < n; i++) {
            const v = data[i * 2] / 255, h = Math.max(2, v * cv.height * 0.95);
            g.fillStyle = `rgba(143,209,158,${0.25 + v * 0.75})`;
            g.fillRect(i * bw + 2, (cv.height - h) / 2, bw - 4, h);
          }
          raf = requestAnimationFrame(draw);
        };
        draw();
      }
      await start(a);
      try { await until(a, tok); } finally { cancelAnimationFrame(raf); }
    }
    stopMediaIn(scr);
  }
}
function stopMediaIn(el) { el.querySelectorAll("video, audio").forEach((m) => m.pause()); }

$("#next").addEventListener("click", () => { if (nextPressed) nextPressed(); });
function played(c) {
  if (c && state.current && c.key === state.current.key) { store.set("seen", c.key); if (unplayed === c.key) unplayed = null; }
}
$("#skip").addEventListener("click", () => {
  run++; stopMedia(); drone(false); played(playing); renderHub();
});
addEventListener("keydown", (e) => { if (e.key === "Escape" && !$("#stage").hidden) $("#skip").click(); });

// ---------------------------------------------------------------- refresh + live reveals
let pending = null, refreshing = false;
async function refresh() {
  refreshing = true;
  try {
    const before = state && state.current && state.current.key;
    const wasFinale = state && state.finale;
    await loadState();
    if (state.finale && !wasFinale) { if ($("#stage").hidden) renderHub(); }
    else if (before && state.current.key !== before) {
      if (!$("#hub").hidden) { unplayed = state.current.key; renderHub(); $("#newTx").hidden = false; }
      else if (!$("#gate").hidden) setupGate();
    }
    fails = 0;
  } catch { fails++; }
  lastTry = now();
  refreshing = false;
  scheduleRefresh();
}
let fails = 0, lastTry = 0;
function mayRefresh() {          // at the target: retry with backoff + jitter, not 4 times a second from every visitor
  return now() - lastTry > Math.min(30000, 1000 * 2 ** fails) + Math.random() * 1500;
}
function scheduleRefresh() {
  clearTimeout(pending);
  let ms = 10 * 60e3;
  if (state && state.nextRevealAt) ms = Math.min(ms, Math.max(1000, state.nextRevealAt - now() + 1000 + Math.random() * 15000));
  pending = setTimeout(refresh, ms);
}
$("#newTx").addEventListener("click", () => { $("#newTx").hidden = true; play(state.current); });

// ---------------------------------------------------------------- boot
function setupGate() {
  if (state.finale || !state.current) { show(state.finale ? "finale" : "gate"); $("#receive").hidden = !state.current; return; }
  $("#receive").hidden = false;
  const seen = store.get("seen") === state.current.key;
  $("#gateKicker").textContent = seen ? "// TRANSMISSION RECEIVED" : "// INCOMING TRANSMISSION";
  $("#receive").textContent = seen ? "▶ REPLAY TRANSMISSION" : "▶ RECEIVE TRANSMISSION";
  $("#quiet").hidden = !seen;
  show("gate");
}
$("#receive").addEventListener("click", () => { initAudio(); play(state.current); });
$("#quiet").addEventListener("click", () => { initAudio(); renderHub(); });

async function boot() {
  startFx();
  const st = $("#status");
  for (let attempt = 0; ; attempt++) {
    try { await loadState(); break; } catch {
      st.hidden = false; st.textContent = "SIGNAL LOST. RETRYING…";
      await sleep(Math.min(30000, 2000 * 2 ** attempt));
    }
  }
  st.hidden = true;
  setupGate();
  renderCountdowns();
  setInterval(renderCountdowns, 250);
  scheduleRefresh();
}
boot();
