// Phone memory check (qol/test_zz_memory.py): count what the page asks the GPU to hold, and the wasm linear memories.
(() => {
  if (window.__smpMem) { return; }
  const G = WebGL2RenderingContext.prototype, C = WebGL2RenderingContext;
  const M = window.__smpMem = {tex: new Map(), buf: new Map(), rb: new Map(), mems: [], kinds: {}, canvas: null,
    texBytes: 0, bufBytes: 0, rbBytes: 0, peak: {tex: 0, buf: 0, rb: 0}, uploads: 0, uploadBytes: 0};
  const BPP = {[C.RGBA8]: 4, [C.RGB8]: 4, [C.SRGB8_ALPHA8]: 4, [C.RGBA16F]: 8, [C.RGBA32F]: 16, [C.RGB16F]: 8, [C.RGB32F]: 16,
    [C.R8]: 1, [C.RG8]: 2, [C.R16F]: 2, [C.R32F]: 4, [C.RG16F]: 4, [C.RG32F]: 8, [C.R11F_G11F_B10F]: 4, [C.RGB10_A2]: 4,
    [C.RGBA8UI]: 4, [C.RGBA16UI]: 8, [C.RGBA32UI]: 16, [C.RGBA32I]: 16, [C.R32UI]: 4, [C.R32I]: 4, [C.R16UI]: 2, [C.RG32UI]: 8,
    [C.R8UI]: 1, [C.RG16UI]: 4, [C.DEPTH_COMPONENT16]: 2, [C.DEPTH_COMPONENT24]: 4, [C.DEPTH_COMPONENT32F]: 4,
    [C.DEPTH24_STENCIL8]: 4, [C.DEPTH32F_STENCIL8]: 8, [C.RGBA4]: 2, [C.RGB565]: 2, [C.RGB5_A1]: 2, [C.STENCIL_INDEX8]: 1,
    [C.RGBA]: 4, [C.RGB]: 4, [C.LUMINANCE]: 1, [C.ALPHA]: 1, [C.LUMINANCE_ALPHA]: 2, [C.DEPTH_COMPONENT]: 4, [C.DEPTH_STENCIL]: 4};
  const unsized = (f, type) => (f === C.RGBA || f === C.RGB) && (type === C.FLOAT) ? 16 : (type === C.HALF_FLOAT ? 8 : null);
  const binding = {[C.TEXTURE_2D]: C.TEXTURE_BINDING_2D, [C.TEXTURE_3D]: C.TEXTURE_BINDING_3D, [C.TEXTURE_2D_ARRAY]: C.TEXTURE_BINDING_2D_ARRAY,
    [C.TEXTURE_CUBE_MAP]: C.TEXTURE_BINDING_CUBE_MAP};
  const faceTarget = t => (t >= C.TEXTURE_CUBE_MAP_POSITIVE_X && t <= C.TEXTURE_CUBE_MAP_NEGATIVE_Z) ? C.TEXTURE_CUBE_MAP : t;
  const sum = (m) => { let s = 0; m.forEach(v => { s += v.total; }); return s; };
  const bump = () => { M.texBytes = sum(M.tex); M.bufBytes = 0; M.buf.forEach(v => { M.bufBytes += v; });
    M.rbBytes = 0; M.rb.forEach(v => { M.rbBytes += v; });
    M.peak.tex = Math.max(M.peak.tex, M.texBytes); M.peak.buf = Math.max(M.peak.buf, M.bufBytes); M.peak.rb = Math.max(M.peak.rb, M.rbBytes); };
  function texSet(gl, target, level, bytes, label, layer) {
    const t = gl.getParameter(binding[faceTarget(target)]); if (!t) { return; }
    let e = M.tex.get(t); if (!e) { e = {levels: {}, total: 0, label: label}; M.tex.set(t, e); }
    e.levels[(layer || 0) + ':' + target + ':' + level] = bytes; e.label = label;
    e.total = 0; for (const k in e.levels) { e.total += e.levels[k]; } bump();
  }
  const w = (name, f) => { const o = G[name]; G[name] = function () { try { f.call(this, arguments); } catch (e) {} return o.apply(this, arguments); }; };
  w('texImage2D', function (a) {
    let target = a[0], level = a[1], ifmt = a[2], wd, ht, type;
    if (a.length >= 8) { wd = a[3]; ht = a[4]; type = a[7]; } else { const src = a[5]; wd = src.width || src.videoWidth || src.displayWidth; ht = src.height || src.videoHeight || src.displayHeight; type = a[4]; }
    const b = unsized(ifmt, type) || BPP[ifmt] || 4; texSet(this, target, level, wd * ht * b, 'img' + ifmt + ' ' + wd + 'x' + ht + ' l' + level);
    M.uploads++; M.uploadBytes += wd * ht * b;
  });
  w('texStorage2D', function (a) {
    const [target, levels, ifmt, wd, ht] = a; let s = 0, x = wd, y = ht; for (let i = 0; i < levels; i++) { s += x * y * (BPP[ifmt] || 4); x = Math.max(1, x >> 1); y = Math.max(1, y >> 1); }
    texSet(this, target, 'S', s * (target === C.TEXTURE_CUBE_MAP ? 6 : 1), 'st' + ifmt + ' ' + wd + 'x' + ht);
  });
  w('texImage3D', function (a) { const [target, level, ifmt, wd, ht, d] = a; texSet(this, target, level, wd * ht * d * (BPP[ifmt] || 4), 'img3d' + ifmt); });
  w('texStorage3D', function (a) { const [target, levels, ifmt, wd, ht, d] = a; let s = 0, x = wd, y = ht;
    for (let i = 0; i < levels; i++) { s += x * y * d * (BPP[ifmt] || 4); x = Math.max(1, x >> 1); y = Math.max(1, y >> 1); }
    texSet(this, target, 'S', s, 'st3d' + ifmt + ' ' + wd + 'x' + ht + 'x' + d); });
  w('compressedTexImage2D', function (a) { const d = a[6]; texSet(this, a[0], a[1], d ? d.byteLength : 0, 'cmp'); });
  w('copyTexImage2D', function (a) { texSet(this, a[0], a[1], a[5] * a[6] * (BPP[a[2]] || 4), 'copy'); });
  w('deleteTexture', function (a) { M.tex.delete(a[0]); bump(); });
  const bufBinding = {[C.ARRAY_BUFFER]: C.ARRAY_BUFFER_BINDING, [C.ELEMENT_ARRAY_BUFFER]: C.ELEMENT_ARRAY_BUFFER_BINDING,
    [C.UNIFORM_BUFFER]: C.UNIFORM_BUFFER_BINDING, [C.COPY_READ_BUFFER]: C.COPY_READ_BUFFER_BINDING, [C.COPY_WRITE_BUFFER]: C.COPY_WRITE_BUFFER_BINDING,
    [C.PIXEL_PACK_BUFFER]: C.PIXEL_PACK_BUFFER_BINDING, [C.PIXEL_UNPACK_BUFFER]: C.PIXEL_UNPACK_BUFFER_BINDING,
    [C.TRANSFORM_FEEDBACK_BUFFER]: C.TRANSFORM_FEEDBACK_BUFFER_BINDING};
  w('bufferData', function (a) { const b = this.getParameter(bufBinding[a[0]]); if (!b) { return; }
    const s = typeof a[1] === 'number' ? a[1] : (a.length >= 5 && a[4] ? a[4] * (a[1].BYTES_PER_ELEMENT || 1) : (a.length >= 4 ? a[1].byteLength - (a[3] || 0) * (a[1].BYTES_PER_ELEMENT || 1) : a[1].byteLength));
    M.buf.set(b, s); bump(); });
  w('deleteBuffer', function (a) { M.buf.delete(a[0]); bump(); });
  w('renderbufferStorage', function (a) { const r = this.getParameter(C.RENDERBUFFER_BINDING); if (r) { M.rb.set(r, a[2] * a[3] * (BPP[a[1]] || 4)); bump(); } });
  w('renderbufferStorageMultisample', function (a) { const r = this.getParameter(C.RENDERBUFFER_BINDING); if (r) { M.rb.set(r, a[1] * a[3] * a[4] * (BPP[a[2]] || 4)); bump(); } });
  w('deleteRenderbuffer', function (a) { M.rb.delete(a[0]); bump(); });
  // wasm linear memories (the GC heap itself is in the JS heap)
  const OM = WebAssembly.Memory; WebAssembly.Memory = function (d) { const m = new OM(d); M.mems.push(m); return m; };
  WebAssembly.Memory.prototype = OM.prototype;
  const grab = r => { try { const inst = r.instance || r; for (const k in inst.exports) { const v = inst.exports[k]; if (v instanceof OM && M.mems.indexOf(v) < 0) { M.mems.push(v); } } } catch (e) {} return r; };
  const oi = WebAssembly.instantiate, ois = WebAssembly.instantiateStreaming;
  WebAssembly.instantiate = function () { return oi.apply(this, arguments).then(grab); };
  if (ois) { WebAssembly.instantiateStreaming = function () { return ois.apply(this, arguments).then(grab); }; }
  window.__smpMemRead = () => {
    let wasm = 0; M.mems.forEach(m => { try { wasm += m.buffer.byteLength; } catch (e) {} });
    const pm = performance.memory || {}; const c = document.querySelector('canvas');
    const big = []; M.tex.forEach(v => { if (v.total >= 1 << 20) { big.push([v.label, v.total]); } }); big.sort((x, y) => y[1] - x[1]);
    return {tex: M.texBytes, buf: M.bufBytes, rb: M.rbBytes, peak: M.peak, ntex: M.tex.size, nbuf: M.buf.size, wasm: wasm, nmem: M.mems.length,
      heap: pm.usedJSHeapSize || 0, heapTotal: pm.totalJSHeapSize || 0, canvas: c ? [c.width, c.height] : null, big: big.slice(0, 25),
      uploads: M.uploads, uploadBytes: M.uploadBytes};
  };
})();
// decoded audio still alive (a FinalizationRegistry drops what the page let go of; read after a forced GC)
(() => {
  const M = window.__smpMem; M.audio = 0; M.audioN = 0; M.audioAll = 0;
  const reg = typeof FinalizationRegistry === 'function' ? new FinalizationRegistry(n => { M.audio -= n; M.audioN--; }) : null;
  const seen = b => { if (!b || !b.length) { return b; } const n = b.length * b.numberOfChannels * 4; M.audio += n; M.audioN++; M.audioAll += n; if (reg) { reg.register(b, n); } return b; };
  const P = (window.BaseAudioContext || window.AudioContext || {}).prototype;
  if (P && P.decodeAudioData) {
    const o = P.decodeAudioData;
    P.decodeAudioData = function (data, ok, fail) {
      const p = o.call(this, data, ok ? b => ok(seen(b)) : undefined, fail);
      return p && p.then ? p.then(b => (ok ? b : seen(b))) : p;
    };
  }
  const r = window.__smpMemRead;
  window.__smpMemRead = () => Object.assign(r(), {audio: M.audio, audioN: M.audioN, audioAll: M.audioAll});
})();
