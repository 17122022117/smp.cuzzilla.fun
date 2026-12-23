// smp.cuzzilla.fun proximity voice, browser side (smp overlay, not upstream). Inlined into index.html by
// client/apply_smp.py after the page guard. docs/QOL3-PLAN.md package V.
//
// No UDP/WebRTC (the owner's ISP is strict about voice): one WebSocket on our own TLS origin (/voice). The gateway
// decides who hears whom from server-side positions; this side does capture (getUserMedia → Opus via WebCodecs, µ-law
// fallback), playback (per-speaker jitter buffer → HRTF panner at the speaker's head → volume), the talk modes, keys,
// and your own talk badge (a transparent canvas above the game). Other players' marks: their name tags (smp-polish VoiceTags).
// Hand radios (owner 2026-12-21, smp-polish Radios): the gateway sends radio frames (0x02) for channels the server says
// you carry; they play through a walkie-talkie filter with squelch clicks, at a volume that ignores distance. The
// channel shows in a small HUD pill. Who hears what is decided by the server and the gateway, never here.
(function () {
	"use strict";
	if (window.__smpVoice) { return; }
	var KEY = "smp.voice", HINT = "smp.voice.hinted";
	var DEFAULTS = { on: true, mode: "ptt", pttKey: "KeyV", muteKey: "KeyM", deafenKey: "KeyN",
		micVol: 1.0, voiceVol: 1.0, threshold: 0.02, vols: {}, acoustics: true, radioVol: 1.0 };
	var RANGE = 48, FULL = 8, GLOW = "#8fd19e", BLOOD = "#c0504d", IRON = "#9aa3a8", TEXT = "#e9ecef";

	function touchOnly() {
		try { return navigator.maxTouchPoints > 0 && matchMedia("(pointer: coarse)").matches && !matchMedia("(any-pointer: fine)").matches; }
		catch (e) { return false; }
	}
	function load() {
		var s = {};
		try { s = JSON.parse(localStorage.getItem(KEY) || "{}") || {}; } catch (e) { s = {}; }
		var o = {};
		for (var k in DEFAULTS) { o[k] = Object.prototype.hasOwnProperty.call(s, k) ? s[k] : DEFAULTS[k]; }
		// phones and tablets have no V key: voice-activated until the player picks a mode (the talk button then mutes)
		if (!Object.prototype.hasOwnProperty.call(s, "mode") && touchOnly()) { o.mode = "vad"; }
		return o;
	}
	var S = load();
	// phones: the first time, the player picks how voice works before the browser asks for the mic (owner 2026-12-13)
	var chosen = true;
	try { chosen = !touchOnly() || localStorage.getItem(KEY) !== null && Object.prototype.hasOwnProperty.call(JSON.parse(localStorage.getItem(KEY)) || {}, "mode"); } catch (e) {}
	function save() { try { localStorage.setItem(KEY, JSON.stringify(S)); } catch (e) {} }

	var pose = null, rebind = "";
	// mute / deafen survive a reload and a server hop (a muted phone must never come back with a live mic)
	var MUTE_KEY = "smp.voice.mute";
	var muted = false, deafened = false;
	try { var md = JSON.parse(localStorage.getItem(MUTE_KEY) || "{}") || {}; muted = md.m === true; deafened = md.d === true; } catch (e) {}
	function saveMute() { try { localStorage.setItem(MUTE_KEY, JSON.stringify({ m: muted, d: deafened })); } catch (e) {} }
	function setMuted(v) { muted = !!v; saveMute(); sendState(); return muted; }
	function setDeafened(v) { deafened = !!v; saveMute(); sendState(); return deafened; }
	var pttDown = false, vadOpen = false, vadUntil = 0, level = 0, transmitting = false;
	var micState = "none";           // none | asking | ok | denied
	var ws = null, backoff = 1000, me = null, sentState = "";
	var ctx = null, master = null, micGain = null, proc = null, stream = null, enc = null, codec = 0;
	var pcm = new Float32Array(0), seq = 0, ts = 0;
	var speakers = {};               // name -> {state, dec, panner, gain, next, level, lastAudio, ts}; radio: "\u0001r" + name
	var stats = { sent: 0, recv: {}, icons: [], radio: {} };
	var lastCall = null;             // the last radio voice: {who, ch, at} (the HUD pill names them)
	// voice acoustics (owner 2026-12-10): voices sound like where you are. Flags per other player come from SmpVoice.java
	// (pose.p[i][4]: 1 underwater, 2 in a cave, 4 walls between us); pose.lw / pose.lc = me underwater / in a cave.
	var AC_OPEN = 20000, AC_WATER = 700, AC_WALL = 1800, AC_BOTH = 500, AC_WET = 0.35, AC_EDGE = 36, AC_EDGE_NOISE = 0.04;
	var reverb = null, noiseBuf = null;
	var signal = 1;                  // finale: 1 = clear, 0 = lost (gateway {"t":"signal"}); static + dropouts below 1
	var radio = { tx: 0, rx: [] };   // hand radios: what the server says you hold (tx) and carry (rx), gateway {"t":"radio"}
	var RADIO_GAP = 400, RADIO_TAIL = 300;   // ms: a new transmission after this much silence; the squelch closes after this

	// ---------------------------------------------------------------- state
	function myState() {
		if (!S.on) { return "off"; }
		if (deafened) { return "deafened"; }
		if (muted) { return "muted"; }
		if (micState === "denied") { return "nomic"; }
		return transmitting ? "talking" : "idle";
	}
	function sendState(force) {
		var s = myState();
		if (!ws || ws.readyState !== 1 || (!force && s === sentState)) { return; }
		sentState = s;
		ws.send(JSON.stringify({ t: "state", s: s }));
	}
	function spk(name) {
		return speakers[name] || (speakers[name] = { state: "off", next: 0, level: 0, lastAudio: 0, ts: 0 });
	}
	function rspk(name, ch) {
		var k = "\u0001r" + name;
		return speakers[k] || (speakers[k] = { state: "radio", radio: true, who: name, ch: ch, next: 0, level: 0, lastAudio: 0, ts: 0 });
	}

	// ---------------------------------------------------------------- socket
	function wsUrl() {
		var s = window.__minecraftWebServer || ((location.protocol === "https:" ? "wss://" : "ws://") + location.host + "/connect");
		return s.replace(/\/connect(\/season0|\/kitpvp|\/fps|\/race)?$/, "/voice");
	}
	function wantSocket() { return S.on && pose !== null; }
	function connect() {
		if (ws || !wantSocket()) { return; }
		try { ws = new WebSocket(wsUrl()); } catch (e) { ws = null; return; }
		ws.binaryType = "arraybuffer";
		var me_ws = ws;
		ws.onopen = function () { sentState = ""; sendState(true); setTimeout(function () { if (ws === me_ws) { backoff = 1000; } }, 10000); };
		ws.onmessage = function (m) {
			if (typeof m.data === "string") {
				var d; try { d = JSON.parse(m.data); } catch (e) { return; }
				if (d.t === "hello") { me = d.you; if (d.range) { RANGE = d.range; } }
				else if (d.t === "state" && d.name) { spk(d.name).state = d.s; }
				else if (d.t === "signal" && typeof d.v === "number") { signal = Math.max(0, Math.min(1, d.v)); }
				else if (d.t === "radio") { radio = { tx: d.tx | 0, rx: Array.isArray(d.rx) ? d.rx.map(function (c) { return c | 0; }) : [] }; }
			} else { onAudio(new Uint8Array(m.data)); }
		};
		ws.onclose = function (ev) {
			if (ws !== me_ws) { return; }                  // an old socket closing: not ours to act on
			ws = null; me = null; radio = { tx: 0, rx: [] };   // no relay, no radio (the next connection's sync says it again)
			if (ev && ev.code === 4000) { return; }         // voice opened in another tab: that tab has it now
			setTimeout(function () { if (wantSocket()) { connect(); } }, backoff);
			backoff = Math.min(backoff * 2, 30000);
		};
	}
	function disconnect() { if (ws) { try { ws.close(); } catch (e) {} ws = null; } }
	function stopMic() {                                // voice off: let go of the microphone (the browser's mic icon goes away)
		if (proc) { proc.onaudioprocess = null; try { proc.disconnect(); } catch (e) {} proc = null; }
		if (stream) { stream.getTracks().forEach(function (t) { t.stop(); }); stream = null; }
		if (micState === "ok") { micState = ""; }
	}

	// ---------------------------------------------------------------- audio graph
	function audio() {
		if (!ctx) {
			var AC = window.AudioContext || window.webkitAudioContext;
			if (!AC) { return null; }
			try { ctx = new AC({ sampleRate: 48000 }); } catch (e) { ctx = new AC(); }
			master = ctx.createGain(); master.gain.value = S.voiceVol;
			// a limiter on everything received: nobody can blast the others' ears (any client can send any level)
			var lim = ctx.createDynamicsCompressor();
			lim.threshold.value = -6; lim.knee.value = 0; lim.ratio.value = 20; lim.attack.value = 0.002; lim.release.value = 0.15;
			master.connect(lim); lim.connect(ctx.destination);
			// iOS: a call, Siri or the lock screen "interrupts" the context; it only comes back from a user gesture
			ctx.onstatechange = function () {
				if (ctx.state !== "running") { for (var n in speakers) { speakers[n].next = 0; } }
			};
		}
		if (ctx.state !== "running" && ctx.state !== "closed") { ctx.resume().catch(function () {}); }
		return ctx;
	}
	// Safari (iOS) only lets audio start inside a user gesture: every tap / key wakes a suspended or interrupted context
	function wake() { if (ctx && ctx.state !== "running" && ctx.state !== "closed") { ctx.resume().catch(function () {}); } }
	["touchend", "pointerup", "keydown"].forEach(function (t) {
		try { document.addEventListener(t, wake, { capture: true, passive: true }); } catch (e) {}
	});
	// back to this tab: audio wakes, and voice comes back if another tab had taken it (close 4000) or it dropped
	function back() { wake(); if (wantSocket() && !ws) { connect(); } }
	// hidden (a phone going to the home screen, another tab): let go of push-to-talk. The key-up / finger-up may never
	// arrive and not every browser sends a blur, so a held talk key would come back as an open mic.
	try { document.addEventListener("visibilitychange", function () { if (document.hidden) { pttDown = false; } else { back(); } }); } catch (e) {}
	try { window.addEventListener("pagehide", function () { pttDown = false; }); } catch (e) {}
	try { window.addEventListener("focus", back); } catch (e) {}

	function askMic() {
		if (micState === "ok" || micState === "asking" || !S.on) { return; }
		if (!navigator.mediaDevices || !navigator.mediaDevices.getUserMedia || !audio()) { micDenied(); return; }
		micState = "asking";
		navigator.mediaDevices.getUserMedia({ audio: { echoCancellation: true, noiseSuppression: true, autoGainControl: true, channelCount: 1 } })
			.then(function (s) { stream = s; micState = "ok"; startCapture(); sendState(); },
				micDenied);
	}
	// The browser said no (the prompt was dismissed, or the site is blocked): say so in words. It used to be only the
	// small struck-out mic, and a friend holding V wondered why nobody heard them. At most once a minute.
	var deniedUntil = 0, deniedShown = 0;
	function micDenied() {
		micState = "denied"; sendState();
		var now = performance.now();
		if (!deniedShown || now - deniedShown > 60000) { deniedShown = now; deniedUntil = now + 8000; }
	}

	function startCapture() {
		var c = audio();
		var src = c.createMediaStreamSource(stream);
		micGain = c.createGain(); micGain.gain.value = S.micVol;
		proc = c.createScriptProcessor(1024, 1, 1);
		var sink = c.createGain(); sink.gain.value = 0;          // keeps the processor running, outputs silence
		src.connect(micGain); micGain.connect(proc); proc.connect(sink); sink.connect(c.destination);
		setupEncoder();
		proc.onaudioprocess = function (e) {
			var input = e.inputBuffer.getChannelData(0), sum = 0;
			for (var i = 0; i < input.length; i++) { sum += input[i] * input[i]; }
			level = Math.sqrt(sum / input.length);
			var now = performance.now();
			if (level >= S.threshold) { vadUntil = now + 350; }
			vadOpen = now < vadUntil;
			var want = S.on && !muted && !deafened && pose !== null && !pose.dead
				&& (S.mode === "always" || (S.mode === "vad" && vadOpen) || (S.mode !== "vad" && S.mode !== "always" && pttDown));
			if (want !== transmitting) {
				transmitting = want; sendState(); if (!want) { pcm = new Float32Array(0); }
				if (radio.tx) {                               // your own radio clicks as you key it (you hear yourself go on air)
					squelch(c.destination, c.currentTime, want ? "open" : "close", 0.35 * (S.radioVol === undefined ? 1 : S.radioVol));
					stats.selfClicks = (stats.selfClicks || 0) + 1;
				}
			}
			if (!want) { return; }
			var merged = new Float32Array(pcm.length + input.length);
			merged.set(pcm); merged.set(input, pcm.length);
			var off = 0, n = c.sampleRate === 48000 ? 960 : Math.round(c.sampleRate / 50);
			while (merged.length - off >= n) { encodeFrame(merged.subarray(off, off + n), c.sampleRate); off += n; }
			pcm = merged.slice(off);
		};
	}

	function setupEncoder() {
		codec = 2;
		if (!window.AudioEncoder || !window.AudioData) { return; }
		var cfg = { codec: "opus", sampleRate: 48000, numberOfChannels: 1, bitrate: 24000 };
		window.AudioEncoder.isConfigSupported(cfg).then(function (r) {
			if (!r.supported || (ctx && ctx.sampleRate !== 48000)) { return; }
			enc = new window.AudioEncoder({
				output: function (chunk) { var b = new Uint8Array(chunk.byteLength); chunk.copyTo(b); sendFrame(1, b); },
				error: function () { enc = null; codec = 2; }
			});
			enc.configure(cfg);
			codec = 1;
		}).catch(function () {});
	}

	function encodeFrame(samples, rate) {
		if (codec === 1 && enc && enc.state === "configured") {
			var ad = new window.AudioData({ format: "f32", sampleRate: 48000, numberOfFrames: samples.length,
				numberOfChannels: 1, timestamp: ts, data: new Float32Array(samples) });
			ts += 20000;
			enc.encode(ad); ad.close();
			return;
		}
		// µ-law fallback: 16 kHz (average groups of samples), 8 bits each
		var step = rate / 16000, outLen = Math.floor(samples.length / step), out = new Uint8Array(outLen);
		for (var i = 0; i < outLen; i++) {
			var a = 0, from = Math.floor(i * step), to = Math.floor((i + 1) * step);
			for (var j = from; j < to; j++) { a += samples[j]; }
			out[i] = ulawEncode(a / Math.max(1, to - from));
		}
		sendFrame(2, out);
	}

	function sendFrame(c, payload) {
		if (!ws || ws.readyState !== 1 || payload.length > 1200) { return; }
		var b = new Uint8Array(4 + payload.length);
		b[0] = 1; b[1] = c; b[2] = (seq >> 8) & 255; b[3] = seq & 255; seq = (seq + 1) & 65535;
		b.set(payload, 4);
		ws.send(b);
		stats.sent++;
	}

	function ulawEncode(x) {
		var s = Math.max(-1, Math.min(1, x)) * 32635, sign = s < 0 ? 0x80 : 0;
		if (sign) { s = -s; }
		s += 132;
		var exp = 7;
		for (var m = 0x4000; (s & m) === 0 && exp > 0; m >>= 1) { exp--; }
		var mant = (s >> (exp + 3)) & 0x0f;
		return ~(sign | (exp << 4) | mant) & 0xff;
	}
	function ulawDecode(u) {
		u = ~u & 0xff;
		var sign = u & 0x80, exp = (u >> 4) & 7, mant = u & 0x0f;
		var s = (((mant << 3) + 132) << exp) - 132;
		return (sign ? -s : s) / 32768;
	}

	/** This browser can't play Opus (older iOS Safari): say so once instead of silently missing every PC player. */
	var toldNoOpus = false;
	function noOpus() {
		if (toldNoOpus) { return; }
		toldNoOpus = true;
		var t = document.createElement("div");
		t.id = "smp-voice-note";
		t.textContent = "voice: this browser can't play some players' voices. updating iOS / Safari fixes it.";
		t.style.cssText = "position:fixed;left:50%;top:max(10px,env(safe-area-inset-top));transform:translateX(-50%);z-index:3550;" +
			"max-width:86vw;background:rgba(5,6,7,.88);border:1px solid " + BLOOD + ";color:" + TEXT + ";padding:8px 12px;" +
			"font:13px/1.4 system-ui,sans-serif;pointer-events:none;text-align:center";
		document.body.appendChild(t);
		setTimeout(function () { t.remove(); }, 10000);
	}

	// ---------------------------------------------------------------- playback
	function onAudio(b) {
		if (deafened || !S.on || b.length < 5) { return; }
		var isRadio = b[0] === 2, ch = 0;
		if (isRadio) { ch = b[1]; b = b.subarray(1); if (b.length < 5) { return; } }   // 0x02 ch name...: same layout after ch
		var n = b[1], name = new TextDecoder().decode(b.subarray(2, 2 + n)), c = b[2 + n], data = b.slice(5 + n);
		// a radio voice is its own "speaker" (own decoder + filter chain): the same person can also walk into earshot
		var s = isRadio ? rspk(name, ch) : spk(name), a = audio();
		if (!a) { return; }
		var t0 = performance.now();
		if (isRadio && t0 - s.lastAudio > RADIO_GAP) { s.fresh = true; stats.radioCalls = (stats.radioCalls || 0) + 1; }
		s.lastAudio = t0;
		if (isRadio) { s.ch = ch; stats.radio[name] = (stats.radio[name] || 0) + 1; lastCall = { who: name, ch: ch, at: t0 }; }
		else { stats.recv[name] = (stats.recv[name] || 0) + 1; }
		if (c === 1) {
			if (!window.AudioDecoder) { noOpus(); return; }
			if (!s.dec) {
				s.dec = new window.AudioDecoder({
					output: function (ad) {
						var f = new Float32Array(ad.numberOfFrames);
						ad.copyTo(f, { planeIndex: 0, format: "f32-planar" });
						var sr = ad.sampleRate; ad.close(); play(s, f, sr);
					},
					error: function () { s.dec = null; }
				});
				s.dec.configure({ codec: "opus", sampleRate: 48000, numberOfChannels: 1 });
			}
			s.dec.decode(new window.EncodedAudioChunk({ type: "key", timestamp: (s.ts += 20000), data: data }));
		} else if (c === 2) {
			var f = new Float32Array(data.length);
			for (var i = 0; i < data.length; i++) { f[i] = ulawDecode(data[i]); }
			play(s, f, 16000);
		}
	}

	// one shared echo for everyone (a convolver per speaker would cost too much); phones skip it
	function reverbBus() {
		if (reverb || touchOnly()) { return reverb; }
		var len = Math.round(ctx.sampleRate * 1.2), ir = ctx.createBuffer(2, len, ctx.sampleRate), seed = 7;
		for (var ch = 0; ch < 2; ch++) {
			var d = ir.getChannelData(ch);
			for (var i = 0; i < len; i++) {
				seed = (seed * 1103515245 + 12345) & 0x7fffffff;              // deterministic noise: reproducible tests
				d[i] = (seed / 0x7fffffff * 2 - 1) * Math.pow(1 - i / len, 2.6);
			}
		}
		reverb = ctx.createConvolver(); reverb.buffer = ir; reverb.connect(master);
		return reverb;
	}

	function staticNoise() {
		if (noiseBuf) { return noiseBuf; }
		var len = ctx.sampleRate * 2, seed = 11;
		noiseBuf = ctx.createBuffer(1, len, ctx.sampleRate);
		var d = noiseBuf.getChannelData(0);
		for (var i = 0; i < len; i++) { seed = (seed * 1103515245 + 12345) & 0x7fffffff; d[i] = seed / 0x7fffffff * 2 - 1; }
		return noiseBuf;
	}

	// panner -> lowpass (water, walls) -> gain -> master, gain -> wet -> shared echo; a looping static source enters
	// the speaker's own panner, so the crackle comes from where they stand
	function chain(s) {
		if (s.panner) { return; }
		s.panner = ctx.createPanner();
		s.panner.panningModel = touchOnly() ? "equalpower" : "HRTF"; s.panner.distanceModel = "linear";
		s.panner.refDistance = FULL; s.panner.maxDistance = RANGE; s.panner.rolloffFactor = 1;
		s.lp = ctx.createBiquadFilter(); s.lp.type = "lowpass"; s.lp.frequency.value = AC_OPEN; s.lp.Q.value = 0.7;
		s.gain = ctx.createGain();
		s.panner.connect(s.lp); s.lp.connect(s.gain); s.gain.connect(master);
		s.wet = ctx.createGain(); s.wet.gain.value = 0;
		var bus = reverbBus();
		if (bus) { s.gain.connect(s.wet); s.wet.connect(bus); }
		s.ngain = ctx.createGain(); s.ngain.gain.value = 0;
		var bp = ctx.createBiquadFilter(); bp.type = "bandpass"; bp.frequency.value = 2600; bp.Q.value = 0.8;
		s.noise = ctx.createBufferSource(); s.noise.buffer = staticNoise(); s.noise.loop = true;
		s.noise.connect(bp); bp.connect(s.ngain); s.ngain.connect(s.panner);
		s.noise.start();
		s.ac = { lowpass: AC_OPEN, wet: 0, noise: 0, los: true };
	}

	// ---------------------------------------------------------------- hand radio sound
	// voice → band-pass (a small speaker: ~350 Hz - 3.2 kHz) → presence bump → soft clipping (an overdriven little amp)
	// → gain (radio volume × that person's volume, no distance) → master; a faint hiss rides under every call.
	var clipCurve = null;
	function radioChain(s) {
		if (s.rin) { return; }
		s.rin = ctx.createGain();
		var hp = ctx.createBiquadFilter(); hp.type = "highpass"; hp.frequency.value = 350; hp.Q.value = 0.7;
		var lp = ctx.createBiquadFilter(); lp.type = "lowpass"; lp.frequency.value = 3200; lp.Q.value = 0.9;
		var pk = ctx.createBiquadFilter(); pk.type = "peaking"; pk.frequency.value = 1800; pk.gain.value = 6; pk.Q.value = 1.1;
		if (!clipCurve) {
			clipCurve = new Float32Array(1024);
			for (var i = 0; i < 1024; i++) { var x = i / 511.5 - 1; clipCurve[i] = Math.tanh(3.2 * x) / Math.tanh(3.2); }
		}
		var ws2 = ctx.createWaveShaper(); ws2.curve = clipCurve; ws2.oversample = "2x";
		s.gain = ctx.createGain();
		s.rin.connect(hp); hp.connect(lp); lp.connect(pk); pk.connect(ws2); ws2.connect(s.gain); s.gain.connect(master);
		s.ngain = ctx.createGain(); s.ngain.gain.value = 0;
		var bp = ctx.createBiquadFilter(); bp.type = "bandpass"; bp.frequency.value = 2200; bp.Q.value = 0.6;
		s.noise = ctx.createBufferSource(); s.noise.buffer = staticNoise(); s.noise.loop = true;
		s.noise.connect(bp); bp.connect(s.ngain); s.ngain.connect(s.gain);
		s.noise.start();
		s.rnodes = [s.rin, hp, lp, pk, ws2, s.gain, s.ngain, bp, s.noise];
		s.gain.gain.value = radioGain(s.who);
	}
	function radioGain(who) {
		var v = S.vols && S.vols[who] !== undefined ? S.vols[who] : 1;
		return (S.radioVol === undefined ? 1 : S.radioVol) * v;
	}
	/** The squelch: "open" = a short click + blip as a call starts, "close" = the "kssh" tail as it ends. */
	function squelch(dest, at, kind, vol) {
		var len = kind === "open" ? 0.035 : 0.16, sr = ctx.sampleRate, buf = ctx.createBuffer(1, Math.round(sr * len), sr);
		var d = buf.getChannelData(0), seed = kind === "open" ? 3 : 5;
		for (var i = 0; i < d.length; i++) {
			seed = (seed * 1103515245 + 12345) & 0x7fffffff;
			var t = i / d.length, env = kind === "open" ? (1 - t) : Math.pow(1 - t, 1.6);
			d[i] = (seed / 0x7fffffff * 2 - 1) * env * 0.6 + Math.sin(2 * Math.PI * (kind === "open" ? 1400 : 900) * i / sr) * env * 0.35;
		}
		var src = ctx.createBufferSource(), g = ctx.createGain(), bp = ctx.createBiquadFilter();
		bp.type = "bandpass"; bp.frequency.value = 2000; bp.Q.value = 0.5;
		g.gain.value = vol;                               // calls go through the speaker's gain (radio volume included)
		src.buffer = buf; src.connect(bp); bp.connect(g); g.connect(dest);
		src.start(Math.max(ctx.currentTime, at));
		stats.squelch = (stats.squelch || 0) + 1;
	}
	// calls that went quiet: close the squelch once, after the last words have played
	setInterval(function () {
		if (!ctx) { return; }
		var now = performance.now();
		for (var k in speakers) {
			var s = speakers[k];
			if (!s.radio || !s.live || now - s.lastAudio < RADIO_TAIL) { continue; }
			s.live = false;
			if (s.ngain) { ramp(s.ngain.gain, 0); }
			if (s.gain) { squelch(s.gain, s.next, "close", 0.7); }
		}
	}, 100);

	/** A speaker quiet for 30 s gives back their audio nodes and decoder (rebuilt on their next word). */
	function prune() {
		var now = performance.now();
		for (var n in speakers) {
			var s = speakers[n];
			if (s.radio && s.rin && now - s.lastAudio >= 30000) {
				s.rnodes.forEach(function (x) { try { if (x.stop) { x.stop(); } x.disconnect(); } catch (e) {} });
				if (s.dec) { try { s.dec.close(); } catch (e) {} }
				s.rin = s.gain = s.ngain = s.noise = s.dec = null; s.rnodes = null; s.next = 0;
				stats.pruned = (stats.pruned || 0) + 1;
				continue;
			}
			if (!s.panner || now - s.lastAudio < 30000) { continue; }
			try { s.noise.stop(); } catch (e) {}
			[s.noise, s.panner, s.lp, s.gain, s.wet, s.ngain].forEach(function (x) { try { x.disconnect(); } catch (e) {} });
			if (s.dec) { try { s.dec.close(); } catch (e) {} }
			s.panner = s.lp = s.gain = s.wet = s.ngain = s.noise = s.dec = null; s.next = 0;
			stats.pruned = (stats.pruned || 0) + 1;
		}
	}
	setInterval(prune, 10000);

	function ramp(param, v) {
		if (Math.abs(param.value - v) < 1e-4) { return; }
		try { param.setTargetAtTime(v, ctx.currentTime, 0.08); } catch (e) { param.value = v; }
	}

	/** Targets for one speaker from the flags SmpVoice sent; smoothed so nothing clicks. */
	function acoustics(s, q) {
		var on = S.acoustics !== false, f = q[4] | 0;
		var water = on && ((f & 1) || pose.lw), wall = on && (f & 4) !== 0, cave = on && ((f & 2) || pose.lc);
		var cutoff = water && wall ? AC_BOTH : water ? AC_WATER : wall ? AC_WALL : AC_OPEN;
		var d = Math.hypot(q[1] - pose.x, q[2] - pose.y, q[3] - pose.z);
		var talking = performance.now() - s.lastAudio < 300;
		var edge = on ? Math.max(0, Math.min(1, (d - AC_EDGE) / (RANGE - AC_EDGE))) * AC_EDGE_NOISE : 0;
		var noise = talking ? edge + (1 - signal) * 0.08 : 0;            // the finale's fading signal crackles for everyone
		var wet = cave && reverb ? AC_WET : 0;
		ramp(s.lp.frequency, cutoff); ramp(s.wet.gain, wet); ramp(s.ngain.gain, noise);
		s.ac = { lowpass: cutoff, wet: wet, noise: Math.round(noise * 1000) / 1000, los: !(f & 4) };
	}

	function play(s, f, rate) {
		if (ctx.state !== "running") { return; }   // suspended / interrupted: no pile-up of speech to burst out later
		var sum = 0;
		for (var i = 0; i < f.length; i++) { sum += f[i] * f[i]; }
		s.level = Math.sqrt(sum / Math.max(1, f.length));
		if (s.radio) { playRadio(s, f, rate); return; }
		chain(s);
		// a dying signal (finale) drops bits of speech: up to ~15 % of frames at signal 0
		if (signal < 0.5 && Math.random() < (0.5 - signal) * 0.3) { return; }
		var buf = ctx.createBuffer(1, f.length, rate);
		buf.copyToChannel(f, 0);
		var src = ctx.createBufferSource();
		src.buffer = buf; src.connect(s.panner);
		var now = ctx.currentTime;
		if (s.next < now + 0.02 || s.next > now + 0.5) { s.next = now + 0.08; }   // jitter buffer: start 80 ms late
		src.start(s.next);
		s.next += buf.duration;
	}

	function playRadio(s, f, rate) {
		radioChain(s);
		var buf = ctx.createBuffer(1, f.length, rate);
		buf.copyToChannel(f, 0);
		var src = ctx.createBufferSource();
		src.buffer = buf; src.connect(s.rin);
		var now = ctx.currentTime;
		if (s.next < now + 0.02 || s.next > now + 0.5) { s.next = now + 0.1; }   // jitter buffer (radio: 100 ms)
		if (s.fresh) {                                    // a new call: the squelch opens just before the first words
			s.fresh = false; s.live = true;
			squelch(s.gain, s.next - 0.04, "open", 0.6);
			ramp(s.ngain.gain, 0.02 + (1 - signal) * 0.06);
		}
		src.start(s.next);
		s.next += buf.duration;
	}

	// ---------------------------------------------------------------- radio HUD pill
	// Shows the channel while you carry a radio, brighter while you hold one ("hold V to talk"), "TX" while your voice
	// goes out, and who is talking on it. Desktop: bottom left beside your voice badge; phones: top middle (the thumbs
	// and the touch buttons own the bottom and the top corners).
	var pill = null, pillText = "";
	/** What a radio in the hand needs from you right now. Never "hold a key" when the mic is voice-activated or always
	 *  on: with those, every sound you make already goes out on the channel. */
	function howToTalk() {
		if (muted || deafened) { return "muted"; }
		if (micState === "denied") { return "no microphone"; }
		if (S.mode !== "ptt") { return "on air when you speak"; }
		return touchOnly() ? "hold talk" : "hold " + (S.pttKey || "KeyV").replace(/^Key/, "") + " to talk";
	}
	function radioHud() {
		var now = performance.now(), want = "", cls = "";
		if (pose && !pose.hidden && !pose.dead && S.on && (radio.tx || radio.rx.length)) {
			var heard = lastCall && now - lastCall.at < 1500 ? lastCall : null;
			// your own voice going out comes first, always: someone else calling must never hide that you are on the air
			if (radio.tx && transmitting) { want = "TX | CH " + radio.tx + (heard ? " | " + heard.who + (heard.ch !== radio.tx ? " on " + heard.ch : "") : ""); cls = "tx"; }
			else if (heard) { want = "CH " + heard.ch + " | " + heard.who; cls = "rx"; }
			else if (radio.tx) { want = "radio CH " + radio.tx + " | " + howToTalk(); cls = "held"; }
			else { want = "radio CH " + radio.rx.join(", "); cls = "carried"; }
		}
		var key = want + "|" + cls;
		if (key === pillText) { return; }
		pillText = key;
		if (!pill) {
			pill = document.createElement("div");
			pill.id = "smp-radio";
			pill.setAttribute("aria-live", "polite");
			document.body.appendChild(pill);
		}
		var phone = touchOnly();
		pill.style.cssText = "position:fixed;z-index:51;pointer-events:none;white-space:nowrap;padding:3px 9px;" +
			"font:12px/1.5 system-ui,sans-serif;background:rgba(5,6,7,.62);color:" + TEXT + ";border-left:3px solid " +
			(cls === "tx" ? BLOOD : cls === "carried" ? IRON : GLOW) + ";" + (phone ? "left:50%;top:max(54px,calc(env(safe-area-inset-top) + 48px));transform:translateX(-50%)"
			: "left:42px;bottom:11px") + (want ? "" : ";display:none") + (cls === "carried" ? ";opacity:.75" : "");
		pill.textContent = want;
		pill.setAttribute("data-kind", cls);
	}

	function setVec(p, x, y, z, names) {
		if (p[names[0]]) { p[names[0]].value = x; p[names[1]].value = y; p[names[2]].value = z; }
		else if (p.setPosition) { p.setPosition(x, y, z); }
	}

	function updateListener() {
		if (!ctx || !pose) { return; }
		var L = ctx.listener, yaw = pose.yaw * Math.PI / 180, pitch = pose.pitch * Math.PI / 180;
		var fx = -Math.sin(yaw) * Math.cos(pitch), fy = -Math.sin(pitch), fz = Math.cos(yaw) * Math.cos(pitch);
		setVec(L, pose.x, pose.y, pose.z, ["positionX", "positionY", "positionZ"]);
		if (L.forwardX) {
			L.forwardX.value = fx; L.forwardY.value = fy; L.forwardZ.value = fz;
			L.upX.value = 0; L.upY.value = 1; L.upZ.value = 0;
		} else if (L.setOrientation) { L.setOrientation(fx, fy, fz, 0, 1, 0); }
		master.gain.value = S.voiceVol;
		for (var k in speakers) { if (speakers[k].radio && speakers[k].gain) { speakers[k].gain.gain.value = radioGain(speakers[k].who); } }
		for (var i = 0; i < pose.p.length; i++) {
			var q = pose.p[i], s = speakers[q[0]];
			if (s && s.panner) {
				setVec(s.panner, q[1], q[2] - 0.2, q[3], ["positionX", "positionY", "positionZ"]);
				var v = S.vols && S.vols[q[0]] !== undefined ? S.vols[q[0]] : 1;
				s.gain.gain.value = v;
				acoustics(s, q);
			}
		}
	}

	// ---------------------------------------------------------------- own badge + hint
	var canvas = null, g = null, hintUntil = 0;
	function overlay() {
		if (canvas) { return; }
		canvas = document.createElement("canvas");
		canvas.id = "smp-voice-icons";
		canvas.setAttribute("aria-hidden", "true");
		canvas.style.cssText = "position:fixed;left:0;top:0;width:100vw;height:100vh;pointer-events:none;z-index:50";
		document.body.appendChild(canvas);
		g = canvas.getContext("2d");
	}

	function glyph(ctx2, kind, x, y, size, pulse) {
		var s = size / 24;
		ctx2.save();
		ctx2.translate(x - size / 2, y - size / 2);
		ctx2.scale(s, s);
		ctx2.lineWidth = 2.2; ctx2.lineCap = "round"; ctx2.lineJoin = "round";
		ctx2.fillStyle = "rgba(5,6,7,0.55)";
		ctx2.beginPath(); ctx2.arc(12, 12, 12, 0, Math.PI * 2); ctx2.fill();
		var col = kind === "talking" ? GLOW : (kind === "muted" || kind === "deafened") ? BLOOD : IRON;
		ctx2.strokeStyle = col; ctx2.fillStyle = col;
		if (kind === "deafened") {                                  // headset
			ctx2.beginPath(); ctx2.arc(12, 13, 6.5, Math.PI, 0); ctx2.stroke();
			ctx2.fillRect(4.6, 12.5, 3, 5.5); ctx2.fillRect(16.4, 12.5, 3, 5.5);
		} else if (kind === "talking") {                            // speaker + waves (pulse with the voice level)
			ctx2.beginPath(); ctx2.moveTo(5, 10); ctx2.lineTo(8, 10); ctx2.lineTo(12, 6.5); ctx2.lineTo(12, 17.5);
			ctx2.lineTo(8, 14); ctx2.lineTo(5, 14); ctx2.closePath(); ctx2.fill();
			var waves = 1 + Math.min(2, Math.round(pulse * 30));
			for (var w = 0; w < waves; w++) {
				ctx2.globalAlpha = 1 - w * 0.25;
				ctx2.beginPath(); ctx2.arc(12, 12, 3.5 + w * 3, -Math.PI / 3.2, Math.PI / 3.2); ctx2.stroke();
			}
			ctx2.globalAlpha = 1;
		} else {                                                    // microphone (muted / no mic / voice off)
			ctx2.beginPath(); ctx2.moveTo(10, 6); ctx2.lineTo(14, 6); ctx2.lineTo(14, 13); ctx2.arc(12, 13, 2, 0, Math.PI);
			ctx2.lineTo(10, 6); ctx2.fill();
			ctx2.beginPath(); ctx2.arc(12, 12.5, 5, 0.15 * Math.PI, 0.85 * Math.PI); ctx2.stroke();
			ctx2.beginPath(); ctx2.moveTo(12, 17.5); ctx2.lineTo(12, 19.5); ctx2.stroke();
		}
		if (kind !== "talking") {                                   // the strike
			ctx2.strokeStyle = kind === "off" || kind === "nomic" ? IRON : BLOOD;
			ctx2.lineWidth = 2.4;
			ctx2.beginPath(); ctx2.moveTo(5.5, 5.5); ctx2.lineTo(18.5, 18.5); ctx2.stroke();
		}
		ctx2.restore();
	}

	var drawn = "";
	function draw() {
		if (!canvas) { return; }
		var now = performance.now(), mine = myState();
		// only when what it shows changes (it used to clear a full-screen canvas every frame)
		var key = (!pose || pose.hidden ? "-" : mine + ":" + (mine === "talking" ? Math.min(2, Math.round(level * 30)) : 0))
			+ (now < hintUntil ? ":h" : "") + (now < deniedUntil ? ":d" : "") + ":" + window.innerWidth + "x" + window.innerHeight;
		if (key === drawn) { return; }
		drawn = key;
		var dpr = window.devicePixelRatio || 1, W = window.innerWidth, H = window.innerHeight;
		if (canvas.width !== Math.round(W * dpr) || canvas.height !== Math.round(H * dpr)) {
			canvas.width = Math.round(W * dpr); canvas.height = Math.round(H * dpr);
		}
		g.setTransform(dpr, 0, 0, dpr, 0, 0);
		g.clearRect(0, 0, W, H);
		stats.icons = [];
		stats.draws = (stats.draws || 0) + 1;
		if (!pose || pose.hidden) { return; }
		// other players' marks are in their name tags now (smp-polish VoiceTags, drawn by the game itself, so they
		// never lag behind the player; owner 2026-12-09). This canvas keeps only your own badge and the first hint.
		// own badge, bottom left, only when it says something (talking / muted / deafened / no mic)
		if (mine !== "idle" && mine !== "off") { glyph(g, mine, 22, H - 22, 26, level); }
		if (now < hintUntil || now < deniedUntil) {
			g.font = "13px system-ui, sans-serif"; g.fillStyle = "rgba(5,6,7,0.6)";
			var key = (S.pttKey || "KeyV").replace(/^Key/, "");
			var msg = now < deniedUntil ? "your browser blocked the microphone  ·  allow it for this site (the icon in the address bar)"
				: S.mode === "ptt" ? (touchOnly() ? "hold the mic button to talk" : "hold " + key + " to talk") + "  ·  Options → SMP Settings to change"
				: "voice chat on" + (touchOnly() ? ": the mic button mutes" : "") + "  ·  Options → SMP Settings to change";
			var w = g.measureText(msg).width + 24;
			g.fillRect(12, H - 62, w, 26);
			g.fillStyle = TEXT; g.fillText(msg, 24, H - 44);
		}
	}

	// ---------------------------------------------------------------- keys
	function inGame() { return pose !== null && !pose.screen; }
	document.addEventListener("keydown", function (e) {
		if (rebind) {                                   // Escape cancels the rebind instead of becoming the key (CIN-23)
			if (e.code !== "Escape") { S[rebind] = e.code; save(); }
			rebind = ""; e.preventDefault(); e.stopImmediatePropagation(); return;
		}
		if (!pose || e.repeat || !S.on) { return; }
		// talking works with an inventory or menu open too, just not while the keys are text
		if (e.code === S.pttKey && S.mode === "ptt" && !pose.typing) { pttDown = true; askMic(); }
		else if (!inGame()) { return; }
		else if (e.code === S.muteKey) { setMuted(!muted); }
		else if (e.code === S.deafenKey) { setDeafened(!deafened); }
	}, true);
	document.addEventListener("keyup", function (e) { if (e.code === S.pttKey) { pttDown = false; } }, true);
	window.addEventListener("blur", function () { pttDown = false; });

	// ---------------------------------------------------------------- the game's per-frame pose
	var wasIn = false;
	function onPose(json) {
		try { pose = json ? JSON.parse(json) : null; } catch (e) { pose = null; }
		if (pose && pose.typing) { pttDown = false; }
		if (pose && !wasIn) {
			wasIn = true;
			// phones: no canvas badge under the left thumb; the talk button shows the state (smp-touch syncTalk)
			if (!touchOnly()) { overlay(); }
			connect();
			if (!chosen) { chooser(); }
			else if (S.on && S.mode !== "ptt") { askMic(); }
			var hinted = false; try { hinted = localStorage.getItem(HINT) === "1"; } catch (e) {}
			if (!hinted && !touchOnly()) { hintUntil = performance.now() + 9000; try { localStorage.setItem(HINT, "1"); } catch (e) {} }
		} else if (!pose && wasIn) { wasIn = false; transmitting = false; setTimeout(function () { if (!pose) { disconnect(); } }, 10000); }
		updateListener();
		draw();
		radioHud();
	}

	/** Phones, once: how should voice work? A tap on a choice is the gesture the mic prompt (and iOS audio) needs. */
	function chooser() {
		if (document.getElementById("smp-voice-choice")) { return; }
		var box = document.createElement("div");
		box.id = "smp-voice-choice";
		box.style.cssText = "position:fixed;left:50%;top:50%;transform:translate(-50%,-50%);z-index:3600;max-width:88vw;" +
			"background:rgba(5,6,7,.92);border:2px solid " + GLOW + ";padding:14px 16px;font:15px/1.4 system-ui,sans-serif;" +
			"color:" + TEXT + ";text-align:center;pointer-events:auto";
		var t = document.createElement("div");
		t.textContent = "voice chat: people near you in the game hear you. how do you want it?";
		t.style.marginBottom = "10px";
		box.appendChild(t);
		[["vad", true, "talk when I speak"], ["ptt", true, "hold the mic button"], ["ptt", false, "voice off"]].forEach(function (c) {
			var b = document.createElement("button");
			b.type = "button";
			b.textContent = c[2];
			b.setAttribute("data-mode", c[1] ? c[0] : "off");
			b.style.cssText = "display:block;width:100%;margin:6px 0;padding:10px;font:inherit;color:" + TEXT +
				";background:rgba(143,209,158,.15);border:1px solid " + IRON + ";touch-action:manipulation";
			// pointerup / touchend as well as click: the touch layer cancels the pointer, so a click may never come.
			// Both count as the user gesture the mic prompt (and iOS audio) need.
			var pick = function (e) {
				e.preventDefault(); e.stopPropagation();
				if (chosen) { return; }
				S.mode = c[0]; S.on = c[1]; save(); chosen = true;
				box.remove();
				wake();
				if (!S.on) { stopMic(); disconnect(); sendState(); }
				else if (S.mode !== "ptt") { askMic(); }
			};
			["click", "pointerup", "touchend"].forEach(function (k) { b.addEventListener(k, pick); });
			box.appendChild(b);
		});
		["pointerdown", "touchstart", "touchend"].forEach(function (k) {   // the game's touch layer must not see these taps
			box.addEventListener(k, function (e) { e.stopPropagation(); }, { passive: true });
		});
		document.body.appendChild(box);
	}

	var pttLog = [];
	window.__smpVoice = {
		pose: onPose,
		state: function () { return myState(); },
		get: function (k) {
			if (k === "rebind") { return rebind; }
			if (k === "nearby") {                                       // players near me, nearest first (per-player volume)
				if (!pose) { return "[]"; }
				var list = pose.p.map(function (q) { return [Math.hypot(q[1] - pose.x, q[2] - pose.y, q[3] - pose.z), q[0]]; });
				list.sort(function (a, b) { return a[0] - b[0]; });
				return JSON.stringify(list.filter(function (x) { return x[0] <= RANGE + 16; }).map(function (x) { return x[1]; }));
			}
			if (k.indexOf("vol:") === 0) { var n = k.slice(4); return S.vols && S.vols[n] !== undefined ? S.vols[n] : 1; }
			return typeof S[k] === "object" ? JSON.stringify(S[k]) : S[k];
		},
		toggleMute: function () { return setMuted(!muted); },   // touch "…" menu, controller quick menu
		toggleDeafen: function () { return setDeafened(!deafened); },
		muted: function () { return muted; },
		deafened: function () { return deafened; },
		ptt: function (down) {                                         // a held talk button (controller, touch)
			pttLog.push(!!down); if (pttLog.length > 8) { pttLog.shift(); }   // e2e: debug().ptt (the bridge is frozen)
			// with an inventory or menu open too (as the key), just not while the keys are text
			if (down && S.on && S.mode === "ptt" && pose !== null && !pose.typing) { if (!pttDown) { pttDown = true; askMic(); } }
			else if (!down) { pttDown = false; }
		},
		set: function (k, v) {
			if (k === "rebind") { rebind = v || ""; return; }
			if (k.indexOf("vol:") === 0) {                              // one person's volume, only for me (0 = muted)
				var name = k.slice(4);
				if (!/^[A-Za-z0-9_]{1,16}$/.test(name)) { return; }
				S.vols = S.vols || {};
				var x = Math.max(0, Math.min(2, parseFloat(v) || 0));
				if (x === 1) { delete S.vols[name]; } else { S.vols[name] = x; }
				save();
				return;
			}
			if (!Object.prototype.hasOwnProperty.call(DEFAULTS, k)) { return; }
			var d = DEFAULTS[k];
			S[k] = typeof d === "number" ? Math.max(0, Math.min(2, parseFloat(v) || 0)) : typeof d === "boolean" ? v === "true" : String(v);
			save();
			if (k === "micVol" && micGain) { micGain.gain.value = S.micVol; }
			if (k === "on") { if (S.on) { connect(); } else { transmitting = false; sendState(true); stopMic(); } }
			sendState();
		},
		shutdown: function () {                                      // leaving the page (server hop): free audio + mic now
			disconnect(); stopMic();
			try { if (ctx) { ctx.close(); } } catch (e) {}
			ctx = null;
		},
		level: function () { return level; },
		signal: function (v) {                                       // smp-signal.js reads it; tests may set it
			if (v !== undefined && v !== null) { signal = Math.max(0, Math.min(1, +v)); }
			return signal;
		},
		state: myState,
		askMic: askMic,
		debug: function () {                                          // e2e tests
			return JSON.stringify({ state: myState(), mic: micState, notice: performance.now() < deniedUntil ? "mic-blocked" : "", codec: codec, ws: !!(ws && ws.readyState === 1),
				me: me, sent: stats.sent, recv: stats.recv, icons: stats.icons, ptt: pttLog.slice(),
				speakers: Object.keys(speakers).filter(function (n) { return !speakers[n].radio; }).map(function (n) {
					var a = speakers[n].ac || {};
					return { name: n, state: speakers[n].state, level: speakers[n].level,
						gain: speakers[n].gain ? speakers[n].gain.gain.value : null,
						lowpass: a.lowpass, wet: a.wet, noise: a.noise, los: a.los };
				}), env: pose ? { water: !!pose.lw, cave: !!pose.lc } : null, signal: signal, reverb: !!reverb,
				radio: { tx: radio.tx, rx: radio.rx, recv: stats.radio, calls: stats.radioCalls || 0, squelch: stats.squelch || 0,
					selfClicks: stats.selfClicks || 0, pill: pill && pill.style.display !== "none" ? pill.textContent : "",
					speakers: Object.keys(speakers).filter(function (k) { return speakers[k].radio; }).map(function (k) {
						var r = speakers[k]; return { who: r.who, ch: r.ch, level: r.level, gain: r.gain ? r.gain.gain.value : null }; }) } });
		}
	};
	// every frame's player positions arrive through pose(): a console must not swap the bridge (review CIN-15)
	try { Object.defineProperty(window, "__smpVoice", { value: Object.freeze(window.__smpVoice), writable: false, configurable: false }); } catch (e) {}
})();
