// Teaser Worker logic, kept pure so tests can drive it with a fake clock and fake assets.
// Invariant: nothing about an entry (name, nicknames, media) leaves the Worker before its revealAt.

const SECURITY_HEADERS = {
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

export async function handle(request, env, data, now = Date.now()) {
  const url = new URL(request.url);
  if (url.hostname.startsWith("www.")) {
    url.hostname = url.hostname.slice(4);
    return Response.redirect(url.toString(), 301);
  }
  if (request.method !== "GET" && request.method !== "HEAD") {
    return withHeaders(new Response("method not allowed\n", { status: 405 }));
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
    return withHeaders(res, { "Cache-Control": "public, max-age=31536000, immutable" });
  }
  // launch: from the countdown target on, the front page sends people to the game (login first). Cloudflare's clock,
  // deployed beforehand: launch day needs no deploy. API + revealed media keep working.
  if (now >= Date.parse(data.target) && (url.pathname === "/" || url.pathname === "/index.html")) {
    return withHeaders(Response.redirect(GAME_URL, 302), { "Cache-Control": "no-store" });
  }
  const res = await env.ASSETS.fetch(request);
  return withHeaders(res, res.headers.get("Content-Type")?.startsWith("text/html")
    ? { "Cache-Control": "no-cache" } : {});
}
