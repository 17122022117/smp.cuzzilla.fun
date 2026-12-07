// Leak-proofing tests for the teaser Worker. Run: npm test (or node --test test/)
// Part 1 uses a synthetic schedule (always runs, also in a fresh public checkout).
// Part 2 uses the real generated schedule + dist-assets when they exist (owner's machine / before deploy).
import { test } from "node:test";
import assert from "node:assert/strict";
import { existsSync, readdirSync, readFileSync, statSync } from "node:fs";
import { join } from "node:path";
import { fileURLToPath } from "node:url";
import { handle, stateAt } from "../src/core.js";
import { fileAssets } from "./serve.mjs";

const ROOT = fileURLToPath(new URL("..", import.meta.url));
const T = (iso) => Date.parse(iso);

const fixture = {
  target: "2030-10-07T05:00:00+04:00",
  media: { ["a".repeat(32) + ".mp4"]: "alpha", ["b".repeat(32) + ".mp4"]: "bravo" },
  entries: [
    { revealAt: "2030-08-01T17:00:00Z", card: { key: "k1", name: "alpha", title: "ALPHA", nicknames: ["first one"], act: { steps: [{ kind: "video", src: "/m/" + "a".repeat(32) + ".mp4" }], extras: [] } } },
    { revealAt: "2030-08-08T22:00:00Z", card: { key: "k2", name: "bravo", title: "BRAVO", nicknames: ["secret nickname"], act: { steps: [{ kind: "video", src: "/m/" + "b".repeat(32) + ".mp4" }], extras: [] } } },
  ],
};
const fakeAssets = { fetch: async (req) => new Response("bytes:" + new URL(req.url).pathname, { headers: { "Content-Type": "video/mp4" } }) };
const get = (path, data, now, env = { ASSETS: fakeAssets }) => handle(new Request("https://smp.cuzzilla.fun" + path), env, data, now);

test("state only contains revealed entries", async () => {
  const before = await (await get("/api/state", fixture, T("2030-08-03T05:00:00Z"))).text();
  assert.match(before, /ALPHA/);
  assert.doesNotMatch(before, /BRAVO|bravo|secret nickname/);
  const s = JSON.parse(before);
  assert.equal(s.current.name, "alpha");
  assert.equal(s.moreComing, true);
  assert.equal(s.nextRevealAt, T("2030-08-08T22:00:00Z"));
  assert.ok(!("upcoming" in s) && !("total" in s), "no count of hidden entries");

  const after = JSON.parse(await (await get("/api/state", fixture, T("2030-08-08T22:00:00Z"))).text());
  assert.equal(after.current.name, "bravo");
  assert.deepEqual(after.archive.map((c) => c.name), ["alpha"]);
  assert.equal(after.moreComing, false);
  assert.equal(after.nextRevealAt, null);
});

test("unrevealed media is indistinguishable from nonexistent media", async () => {
  const now = T("2030-08-03T05:00:00Z");
  const hidden = await get("/m/" + "b".repeat(32) + ".mp4", fixture, now);
  const missing = await get("/m/" + "c".repeat(32) + ".mp4", fixture, now);
  assert.equal(hidden.status, 404);
  assert.equal(missing.status, 404);
  assert.equal(await hidden.text(), await missing.text());
  assert.deepEqual([...hidden.headers].sort(), [...missing.headers].sort());
  const shown = await get("/m/" + "a".repeat(32) + ".mp4", fixture, now);
  assert.equal(shown.status, 200);
  assert.match(shown.headers.get("cache-control"), /immutable/);
  const later = await get("/m/" + "b".repeat(32) + ".mp4", fixture, T("2030-08-08T22:00:01Z"));
  assert.equal(later.status, 200);
});

test("path tricks on /m/ never reach the asset store", async () => {
  const now = T("2030-08-03T05:00:00Z");
  let reached = 0;
  const env = { ASSETS: { fetch: async () => { reached++; return new Response("x"); } } };
  // (dot-segments like /m/../x are normalised by URL parsing before the Worker sees them, so they never hit /m/)
  for (const p of ["/m/", "/m/%2F" + "b".repeat(32) + ".mp4", "/m/" + "B".repeat(32) + ".mp4", "/m/" + "b".repeat(32) + ".mp4/", "/m/x.mp4"]) {
    assert.equal((await get(p, fixture, now, env)).status, 404, p);
  }
  assert.equal(reached, 0);
});

test("finale flips at the target, http goes to https, only GET/HEAD", async () => {
  assert.equal(stateAt(fixture, T("2030-10-07T00:59:59Z")).finale, false);
  assert.equal(stateAt(fixture, T("2030-10-07T01:00:00Z")).finale, true);
  const r = await handle(new Request("http://smp.cuzzilla.fun/x?y=1"), { ASSETS: fakeAssets }, fixture, 0);
  assert.equal(r.status, 301);
  assert.equal(r.headers.get("location"), "https://smp.cuzzilla.fun/x?y=1");
  const post = await handle(new Request("https://smp.cuzzilla.fun/api/state", { method: "POST" }), { ASSETS: fakeAssets }, fixture, 0);
  assert.equal(post.status, 405);
  assert.equal(post.headers.get("allow"), "GET, HEAD");
  assert.match((await get("/", fixture, 0)).headers.get("strict-transport-security"), /max-age=31536000$/);
});

test("no other spelling of a media path reaches the asset store (no existence oracle)", async () => {
  const now = T("2030-08-03T05:00:00Z");
  let reached = 0;
  const env = { ASSETS: { fetch: async (req) => { reached++; return new Response(null, { status: 307, headers: { Location: "/m/" + "b".repeat(32) + ".mp4" } }); } } };
  for (const p of ["/%6d/" + "b".repeat(32) + ".mp4", "//m/" + "b".repeat(32) + ".mp4", "/m%2f" + "b".repeat(32) + ".mp4",
                   "/x/" + "b".repeat(32) + ".mp4", "/%E0%A4%A"]) {
    assert.equal((await get(p, fixture, now, env)).status, 404, p);
  }
  assert.equal(reached, 0);
  assert.equal((await get("/whatever", fixture, now, env)).status, 404, "an asset redirect into /m/ is never passed on");
});

test("media answers Range requests (iOS needs 206)", async () => {
  const now = T("2030-08-03T05:00:00Z");
  const body = new Uint8Array(1000).map((_, i) => i % 251);
  const env = { ASSETS: { fetch: async () => new Response(body, { headers: { "Content-Type": "video/mp4" } }) } };
  const path = "https://smp.cuzzilla.fun/m/" + "a".repeat(32) + ".mp4";
  const r = await handle(new Request(path, { headers: { Range: "bytes=0-1" } }), env, fixture, now);
  assert.equal(r.status, 206);
  assert.equal(r.headers.get("content-range"), "bytes 0-1/1000");
  assert.deepEqual([...new Uint8Array(await r.arrayBuffer())], [0, 1]);
  const tail = await handle(new Request(path, { headers: { Range: "bytes=-10" } }), env, fixture, now);
  assert.equal(tail.headers.get("content-range"), "bytes 990-999/1000");
  const open = await handle(new Request(path, { headers: { Range: "bytes=995-" } }), env, fixture, now);
  assert.equal((await open.arrayBuffer()).byteLength, 5);
  const bad = await handle(new Request(path, { headers: { Range: "bytes=5000-" } }), env, fixture, now);
  assert.equal(bad.status, 416);
  const full = await handle(new Request(path), env, fixture, now);
  assert.equal(full.status, 200);
  assert.equal(full.headers.get("accept-ranges"), "bytes");
  const hidden = await handle(new Request("https://smp.cuzzilla.fun/m/" + "b".repeat(32) + ".mp4", { headers: { Range: "bytes=0-1" } }), env, fixture, now);
  assert.equal(hidden.status, 404, "a Range request doesn't open the gate");
});

test("every response carries the security headers", async () => {
  for (const p of ["/", "/api/state", "/m/nope"]) {
    const r = await get(p, fixture, T("2030-08-03T05:00:00Z"));
    assert.match(r.headers.get("content-security-policy") || "", /default-src 'self'/, p);
    assert.equal(r.headers.get("x-content-type-options"), "nosniff", p);
  }
});

// ------------------------------------------------------------------ real data (skipped in a public checkout)
const GEN = join(ROOT, "src", "schedule.gen.js");
const haveReal = existsSync(GEN) && existsSync(join(ROOT, "dist-assets"));

function secretsOf(entries) {
  // every string that identifies a player: ids, titles, nicknames (2-char ones are too generic to scan for)
  return entries.map((e) => [e.card.name, e.card.title, ...e.card.nicknames].filter((s) => s.length >= 3).map((s) => s.toLowerCase()));
}
const re = (s) => new RegExp(`(^|[^a-z0-9])${s.replace(/[.*+?^${}()|[\]\\]/g, "\\$&")}([^a-z0-9]|$)`, "i");

function walk(dir) {
  return readdirSync(dir).flatMap((f) => { const p = join(dir, f); return statSync(p).isDirectory() ? walk(p) : [p]; });
}

test("real build: public files mention no player at all", { skip: !haveReal && "no private build" }, async () => {
  const { ENTRIES } = await import(GEN);
  const all = secretsOf(ENTRIES).flat();
  const files = [...walk(join(ROOT, "public")), ...walk(join(ROOT, "dist-assets")).filter((p) => !p.includes("/m/")), join(ROOT, "src", "core.js"), join(ROOT, "src", "worker.js"), join(ROOT, "wrangler.toml"), join(ROOT, "build.mjs")];
  for (const f of files) {
    const text = readFileSync(f, "utf8");
    if (text.includes("\u0000")) continue; // binary (images): random bytes can spell short names
    for (const s of all) assert.doesNotMatch(text, re(s), `${f} mentions a player string`);
  }
});

test("real build: at every moment, API + reachable media leak nothing unrevealed", { skip: !haveReal && "no private build" }, async () => {
  const { ENTRIES, MEDIA, TARGET } = await import(GEN);
  const data = { entries: ENTRIES, media: MEDIA, target: TARGET };
  const env = { ASSETS: fileAssets(join(ROOT, "dist-assets")) };
  const secrets = secretsOf(ENTRIES);
  const times = ENTRIES.flatMap((e) => [T(e.revealAt) - 1, T(e.revealAt)]).concat([T(TARGET) + 1]);
  for (const t of times) {
    const revealed = ENTRIES.map((e) => T(e.revealAt) <= t);
    const body = await (await get("/api/state", data, t, env)).text();
    const visible = new Set(secrets.filter((_, i) => revealed[i]).flat());
    secrets.forEach((list, i) => {
      if (revealed[i]) return;
      // a hidden string that is part of a revealed one ("abc" inside "abc's friend") is not a leak
      for (const s of list) if (![...visible].some((v) => v.includes(s))) assert.doesNotMatch(body, re(s), `leak at ${new Date(t).toISOString()}`);
    });
    for (const [name, owner] of Object.entries(MEDIA)) {
      const i = ENTRIES.findIndex((e) => e.card.name === owner);
      const r = await get("/m/" + name, data, t, env);
      assert.equal(r.status, revealed[i] ? 200 : 404, `${name} at ${new Date(t).toISOString()}`);
    }
  }
});

test("real build: all media fit the Worker asset limit", { skip: !haveReal && "no private build" }, () => {
  for (const f of walk(join(ROOT, "dist-assets"))) assert.ok(statSync(f).size < 25 * 1024 * 1024, f);
});

test("real build: no tracked file in the (public) repo mentions an unrevealed player", { skip: !haveReal && "no private build" }, async () => {
  const { execFileSync } = await import("node:child_process");
  const { ENTRIES } = await import(GEN);
  const repo = join(ROOT, "..");
  const files = execFileSync("git", ["ls-files", "-co", "--exclude-standard"], { cwd: repo, encoding: "utf8" }).split("\n").filter(Boolean);
  const now = Date.now();
  const revealedText = new Set(secretsOf(ENTRIES.filter((e) => T(e.revealAt) <= now)).flat());
  const hidden = secretsOf(ENTRIES.filter((e) => T(e.revealAt) > now)).flat().filter((s) => ![...revealedText].some((v) => v.includes(s)));
  for (const f of files) {
    const p = join(repo, f);
    let text; try { text = readFileSync(p, "utf8"); } catch { continue; }
    if (text.includes("\u0000")) continue; // binary
    for (const s of hidden) assert.doesNotMatch(text, re(s), `${f} mentions an unrevealed player`);
  }
});

test("at the target the front page sends people to the game; before it, the teaser", async () => {
  const before = await get("/", fixture, T("2030-10-07T00:59:59Z"));
  assert.equal(before.status, 200);
  for (const path of ["/", "/index.html"]) {
    const r = await get(path, fixture, T("2030-10-07T01:00:00Z"));
    assert.equal(r.status, 302);
    assert.equal(r.headers.get("Location"), "https://play.smp.cuzzilla.fun:8443/");
    assert.equal(r.headers.get("Cache-Control"), "no-store");
  }
  const api = await get("/api/state", fixture, T("2030-10-07T05:00:00Z"));
  assert.equal(api.status, 200, "the API keeps working after launch");
});

test("page: no focus box on load, the full wordmark paints on iOS, tap-to-play is readable over any frame", () => {
  const pub = fileURLToPath(new URL("../public/", import.meta.url));
  const css = readFileSync(join(pub, "style.css"), "utf8");
  const js = readFileSync(join(pub, "app.js"), "utf8");
  const rule = (sel) => (css.match(new RegExp(sel.replace(/[.*]/g, "\\$&") + "\\s*\\{([^}]*)\\}")) || [])[1] || "";
  // WebKit drops a child that opens a layer (opacity, filter, transform) inside background-clip:text
  assert.doesNotMatch(rule(".wordmark span"), /opacity|filter|transform/);
  assert.match(rule(".wordmark span"), /-webkit-text-fill-color/);
  const tap = rule(".tap-play");
  assert.match(tap, /background:\s*rgba\(\s*\d+,\s*\d+,\s*\d+,\s*\.(8|9)\d*\)/, "tap-to-play needs a near-solid dark backing");
  assert.match(js, /if \(changed && !first\)/, "the first view must not grab focus (focus box on the heading)");
});
