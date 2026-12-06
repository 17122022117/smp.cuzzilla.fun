// Fake site + fake Discord: alert once, remind after 6 h, one recovery, quiet through a short blip.
import { test } from "node:test";
import assert from "node:assert/strict";
import { run, TAG, TARGET } from "../src/worker.js";

const env = { DISCORD_BOT_TOKEN: "t", DISCORD_OWNER_ID: "42" };

function world() {
  const w = { site: [200], dms: [], clock: 1_900_000_000_000, discordUp: true };
  w.fetchFn = async (url, init = {}) => {
    if (url === TARGET) {
      const s = w.site.length > 1 ? w.site.shift() : w.site[0];
      if (s === 0) throw new Error("connect timeout");
      return new Response("", { status: s });
    }
    if (!w.discordUp) return new Response("", { status: 503 });
    if (url.endsWith("/users/@me/channels")) return Response.json({ id: "dm1" });
    if (url.includes("/channels/dm1/messages?")) return Response.json([...w.dms].reverse());
    if (url.endsWith("/channels/dm1/messages") && init.method === "POST") {
      w.dms.push({ content: JSON.parse(init.body).content, timestamp: new Date(w.clock).toISOString() });
      return Response.json({});
    }
    throw new Error("unexpected " + url);
  };
  w.tick = (mins = 5) => { w.clock += mins * 60_000; return run(env, { fetchFn: w.fetchFn, sleep: async () => {}, now: () => w.clock, log: () => {} }); };
  return w;
}

test("all fine is silent", async () => {
  const w = world();
  for (let i = 0; i < 5; i++) assert.equal(await w.tick(), "");
  assert.equal(w.dms.length, 0);
});

test("a blip inside one run stays quiet", async () => {
  const w = world();
  w.site = [0, 502, 200];
  assert.equal(await w.tick(), "");
});

test("outage: one alert, reminder after 6 h, one recovery", async () => {
  const w = world();
  w.site = [0];
  assert.match(await w.tick(), /unreachable from outside \(connect timeout\)/);
  assert.equal(await w.tick(), "", "no DM every 5 minutes");
  for (let i = 0; i < 70; i++) await w.tick();
  assert.equal(w.dms.length, 1);
  assert.match(await w.tick(25), /still unreachable/);
  assert.equal(w.dms.length, 2);
  w.site = [200];
  assert.equal(await w.tick(), `${TAG}\n• reachable again from outside`);
  assert.equal(await w.tick(), "");
  assert.equal(w.dms.length, 3);
});

test("other DMs in the channel (watchdog, launch) don't confuse it", async () => {
  const w = world();
  w.site = [0];
  await w.tick();
  w.dms.push({ content: "smp.cuzzilla.fun watchdog\n• smp is exited", timestamp: new Date(w.clock).toISOString() });
  assert.equal(await w.tick(), "");
  w.site = [200];
  assert.match(await w.tick(), /reachable again/);
});

test("Discord down or secrets missing fails loudly", async () => {
  const w = world();
  w.discordUp = false;
  await assert.rejects(w.tick(), /discord/);
  await assert.rejects(run({}, { fetchFn: w.fetchFn, log: () => {} }), /secrets missing/);
});
