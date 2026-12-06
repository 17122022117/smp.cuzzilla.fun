// Teaser Worker logic, kept pure so tests can drive it with a fake clock and fake assets.
// Invariant: nothing about an entry (name, nicknames, media) leaves the Worker before its revealAt.

const SECURITY_HEADERS = {
  // no includeSubDomains: the apex and other cuzzilla.fun hosts are the owner's other things
  "Strict-Transport-Security": "max-age=31536000",
  "X-Content-Type-Options": "nosniff",
  "Referrer-Policy": "no-referrer",
  "X-Frame-Options": "DENY",
  "Permissions-Policy": "camera=(), microphone=(), geolocation=()",
  "Content-Security-Policy":
    "default-src 'self'; img-src 'self' data:; media-src 'self'; script-src 'self'; " +
    "style-src 'self' https://fonts.googleapis.com; font-src https://fonts.gstatic.com; " +
    "connect-src 'self'; frame-ancestors 'none'; base-uri 'none'; form-action 'none'",
};

const notFound = () => withHeaders(new Response("not found\n", {
  status: 404, headers: { "Content-Type": "text/plain; charset=utf-8", "Cache-Control": "no-store" },
}));

function withHeaders(res, extra = {}) {
  const r = new Response(res.body, res);
  for (const [k, v] of Object.entries({ ...SECURITY_HEADERS, ...extra })) r.headers.set(k, v);
  return r;
}

/** Public state at time `now` (ms). Only revealed cards are included. */
export const GAME_URL = "https://play.smp.cuzzilla.fun:8443/";

export function stateAt(data, now) {
  const revealed = data.entries.filter((e) => Date.parse(e.revealAt) <= now);
  const upcoming = data.entries.filter((e) => Date.parse(e.revealAt) > now);
  const cards = revealed.map((e) => ({ ...e.card, revealAt: e.revealAt }));
  const target = Date.parse(data.target);
  return {
    now,
    target,
    finale: now >= target,
    current: cards.length ? cards[cards.length - 1] : null,
    archive: cards.slice(0, -1).reverse(), // newest first
    nextRevealAt: upcoming.length ? Date.parse(upcoming[0].revealAt) : null,
    moreComing: upcoming.length > 0, // a hint, never a count
  };
}

/** Is media file `name` (e.g. "abc123.mp4") servable at `now`? */
export function mediaVisible(data, name, now) {
  const owner = data.media[name];
  if (!owner) return false;
  const entry = data.entries.find((e) => e.card.name === owner);
  return !!entry && Date.parse(entry.revealAt) <= now;
}

/** Byte range of a full media body: [start, end] inclusive, null = whole body, "bad" = 416. */
export function parseRange(header, size) {
  if (!header) return null;
  const m = /^bytes=(\d*)-(\d*)$/.exec(header.trim());
  if (!m || (m[1] === "" && m[2] === "")) return "bad";
  let start, end;
  if (m[1] === "") {                     // suffix: the last n bytes
    const n = Number(m[2]);
    if (n === 0) return "bad";
    start = Math.max(0, size - n);
    end = size - 1;
  } else {
    start = Number(m[1]);
    end = m[2] === "" ? size - 1 : Math.min(Number(m[2]), size - 1);
  }
  if (start >= size || start > end) return "bad";
  return [start, end];
}

/** Cloudflare's asset binding ignores Range: answer it here (iOS Safari won't play or seek an mp4 without it). */
async function ranged(request, res) {
  const range = request.headers.get("Range");
  if (!range || res.status !== 200) {
    const r = new Response(res.body, res);
    r.headers.set("Accept-Ranges", "bytes");
    return r;
  }
  const body = new Uint8Array(await res.arrayBuffer());
  const pr = parseRange(range, body.length);
  if (pr === "bad") {
    return new Response(null, { status: 416, headers: { "Content-Range": `bytes */${body.length}`, "Accept-Ranges": "bytes" } });
  }
  if (pr === null) return new Response(body, res);
  const [s, e] = pr;
  const headers = new Headers(res.headers);
  headers.set("Content-Range", `bytes ${s}-${e}/${body.length}`);
  headers.set("Content-Length", String(e - s + 1));
  headers.set("Accept-Ranges", "bytes");
  return new Response(request.method === "HEAD" ? null : body.slice(s, e + 1), { status: 206, headers });
}

/** Anything that looks like media outside the gated /m/ route (encoded slashes, //m/, %6d, a bare media id). */
function looksLikeMedia(pathname) {
  let p;
  try { p = decodeURIComponent(pathname); } catch { return true; }
  p = p.replace(/\\/g, "/").replace(/\/{2,}/g, "/").toLowerCase();
  return p.startsWith("/m/") || p === "/m" || /[0-9a-f]{32}\.[a-z0-9]{2,5}/.test(p);
}

export async function handle(request, env, data, now = Date.now()) {
  const url = new URL(request.url);
  if (url.protocol === "http:") {
    url.protocol = "https:";
    return withHeaders(Response.redirect(url.toString(), 301));
  }
  if (request.method !== "GET" && request.method !== "HEAD") {
    return withHeaders(new Response("method not allowed\n", { status: 405 }),
      { "Allow": "GET, HEAD", "Cache-Control": "no-store" });
  }
  if (url.pathname === "/api/state") {
    return withHeaders(new Response(JSON.stringify(stateAt(data, now)), {
      headers: { "Content-Type": "application/json; charset=utf-8", "Cache-Control": "no-store" },
    }));
  }
  if (url.pathname.startsWith("/api/")) return notFound();
  if (url.pathname.startsWith("/m/")) {
    const name = url.pathname.slice(3);
    if (!/^[0-9a-f]{32}\.[a-z0-9]{2,5}$/.test(name) || !mediaVisible(data, name, now)) return notFound();
    const res = await env.ASSETS.fetch(new Request(new URL("/m/" + name, url), request));
    if (!res.ok && res.status !== 206 && res.status !== 304) return notFound();
    return withHeaders(await ranged(request, res), { "Cache-Control": "public, max-age=31536000, immutable" });
  }
  // media only ever through the gate above: no other spelling may reach the asset store (it would 307 to /m/<id> for a
  // file that exists and 404 otherwise: an existence oracle for unrevealed clips)
  if (looksLikeMedia(url.pathname)) return notFound();
  // launch: from the countdown target on, the front page sends people to the game (login first). Cloudflare's clock,
  // deployed beforehand: launch day needs no deploy. API + revealed media keep working.
  if (now >= Date.parse(data.target) && (url.pathname === "/" || url.pathname === "/index.html")) {
    return withHeaders(Response.redirect(GAME_URL, 302), { "Cache-Control": "no-store" });
  }
  const res = await env.ASSETS.fetch(request);
  const loc = res.headers.get("Location");
  if (res.status >= 300 && res.status < 400 && loc && looksLikeMedia(new URL(loc, url).pathname)) return notFound();
  return withHeaders(res, res.headers.get("Content-Type")?.startsWith("text/html")
    ? { "Cache-Control": "no-cache" } : {});
}
