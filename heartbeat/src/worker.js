// smp.cuzzilla.fun heartbeat: the outside view the homelab watchdog can't have. A Cloudflare cron probes the site
// every 5 minutes and DMs the owner (through the bot's token) when it's unreachable: homelab off, home internet down,
// IP changed, nginx dead. No storage: its own last tagged DM is the state (alert once, remind every 6 h, one recovery).
export const TARGET = "https://play.smp.cuzzilla.fun:8443/healthz";
export const TAG = "smp.cuzzilla.fun heartbeat";
const API = "https://discord.com/api/v10";
const TRIES = 3;
const GAP_MS = 90_000;                 // 3 tries over ~3 min: a gateway rebuild or a quick reboot stays quiet
const REMIND_MS = 6 * 3600_000;

export async function probe(fetchFn, sleep, tries = TRIES, gap = GAP_MS) {
  let reason = "no answer";
  for (let i = 0; i < tries; i++) {
    try {
      const r = await fetchFn(TARGET, { redirect: "manual", signal: AbortSignal.timeout(15_000) });
      if (r.status === 200) return { ok: true };
      reason = `answered ${r.status}`;
    } catch (e) {
      reason = String((e && e.message) || e).slice(0, 120);
    }
    if (i < tries - 1) await sleep(gap);
  }
  return { ok: false, reason };
}

async function discord(fetchFn, env, method, path, body) {
  const r = await fetchFn(API + path, {
    method,
    headers: { Authorization: `Bot ${env.DISCORD_BOT_TOKEN}`, "Content-Type": "application/json",
               "User-Agent": "smp.cuzzilla.fun-heartbeat" },
    body: body ? JSON.stringify(body) : undefined,
  });
  if (!r.ok) throw new Error(`discord ${method} ${path.split("?")[0]} -> ${r.status}`);
  return r.json();
}

/** One run. Returns what it sent ("" when nothing). Throws when Discord can't be reached (shows in the CF logs). */
export async function run(env, { fetchFn = fetch, sleep = (ms) => new Promise((r) => setTimeout(r, ms)), now = Date.now,
                                 log = console.log } = {}) {
  if (!env.DISCORD_BOT_TOKEN || !/^\d+$/.test(env.DISCORD_OWNER_ID || "")) throw new Error("secrets missing");
  const res = await probe(fetchFn, sleep);
  log("probe", JSON.stringify(res));
  const dm = await discord(fetchFn, env, "POST", "/users/@me/channels", { recipient_id: env.DISCORD_OWNER_ID });
  const recent = await discord(fetchFn, env, "GET", `/channels/${dm.id}/messages?limit=50`);
  const last = recent.find((m) => typeof m.content === "string" && m.content.startsWith(TAG));
  const wasDown = !!last && last.content.includes("unreachable");
  let text = "";
  if (res.ok) {
    if (wasDown) text = `${TAG}\n• reachable again from outside`;
  } else if (!wasDown) {
    text = `${TAG}\n• unreachable from outside (${res.reason}). The homelab may be off, offline, or its IP changed; ` +
           `its own watchdog can't report this.`;
  } else if (now() - Date.parse(last.timestamp) >= REMIND_MS) {
    text = `${TAG}\n• still unreachable from outside (${res.reason})`;
  }
  if (text) await discord(fetchFn, env, "POST", `/channels/${dm.id}/messages`, { content: text, allowed_mentions: { parse: [] } });
  return text;
}

export default {
  async scheduled(_event, env, ctx) {
    ctx.waitUntil(run(env));
  },
};
