// Builds the deployable teaser from public/ (tracked) + private/ (gitignored player data and media).
//   dist-assets/        = public/* + m/<id>.<ext> media (served by the Worker, media gated by reveal time)
//   src/schedule.gen.js = schedule + per-player data compiled into the Worker (never served to browsers)
// The reveal order is generated ONCE with a CSPRNG and frozen in private/schedule.json.
import { createHash, createHmac, randomBytes, randomInt } from "node:crypto";
import { cpSync, existsSync, mkdirSync, readFileSync, rmSync, writeFileSync, copyFileSync, statSync } from "node:fs";
import { dirname, extname, join } from "node:path";
import { fileURLToPath } from "node:url";

const HERE = dirname(fileURLToPath(import.meta.url));
const PRIV = join(HERE, "private");
const OUT = join(HERE, "dist-assets");
const GEN = join(HERE, "src", "schedule.gen.js");
const MAX_ASSET = 24 * 1024 * 1024; // Workers static assets limit is 25 MiB per file

// Every date lives in private/ (public repo): private/timeline.json = { target, firstReveal, slotsFrom, slotsTo }.
// The countdown target is timeline.target when that file exists (moving the date = edit it + rebuild + deploy),
// else the target frozen in private/schedule.json.
function timeline() {
  const p = join(PRIV, "timeline.json");
  return existsSync(p) ? JSON.parse(readFileSync(p, "utf8")) : null;
}

function secret(name, make) {
  const p = join(PRIV, name);
  if (!existsSync(p)) writeFileSync(p, make());
  return readFileSync(p, "utf8").trim();
}

function makeSchedule(players) {
  const t = timeline();
  if (!t) throw new Error("no private/timeline.json: { target, firstReveal, slotsFrom, slotsTo } (ISO dates)");
  const { target: TARGET, firstReveal: FIRST_REVEAL, slotsFrom: SLOTS_FROM, slotsTo: SLOTS_TO } = t;
  const first = players.filter((p) => p.pinFirst).map((p) => p.id);
  const rest = players.filter((p) => !p.pinFirst).map((p) => p.id);
  for (let i = rest.length - 1; i > 0; i--) { // Fisher-Yates with crypto randomness
    const j = randomInt(i + 1);
    [rest[i], rest[j]] = [rest[j], rest[i]];
  }
  const from = Date.parse(SLOTS_FROM), to = Date.parse(SLOTS_TO), day = 86400e3;
  const days = Math.round((to - from) / day);
  const entries = first.map((id) => ({ id, revealAt: new Date(FIRST_REVEAL).toISOString() }));
  rest.forEach((id, i) => {
    const offset = rest.length === 1 ? 0 : Math.round((i * days) / (rest.length - 1));
    entries.push({ id, revealAt: new Date(from + offset * day).toISOString() });
  });
  return { generatedAt: new Date().toISOString(), target: TARGET, entries };
}

export function build({ quiet = false } = {}) {
  const players = JSON.parse(readFileSync(join(PRIV, "players.json"), "utf8")).players;
  const schedPath = join(PRIV, "schedule.json");
  if (!existsSync(schedPath)) writeFileSync(schedPath, JSON.stringify(makeSchedule(players), null, 2) + "\n");
  const schedule = JSON.parse(readFileSync(schedPath, "utf8"));
  const t = timeline();
  if (t && t.target) schedule.target = t.target;
  const byId = new Map(players.map((p) => [p.id, p]));
  for (const e of schedule.entries) if (!byId.has(e.id)) throw new Error(`schedule has unknown player ${e.id}`);
  for (const p of players) if (!schedule.entries.some((e) => e.id === p.id)) throw new Error(`${p.id} missing from schedule (add it to private/schedule.json)`);

  // Stable unguessable media ids: HMAC(salt, path). Same file -> same URL across deploys (cache friendly).
  const salt = secret("salt.txt", () => randomBytes(32).toString("hex"));
  rmSync(OUT, { recursive: true, force: true });
  cpSync(join(HERE, "public"), OUT, { recursive: true });
  mkdirSync(join(OUT, "m"), { recursive: true });
  const media = {}; // id -> playerId (the Worker gates on that player's revealAt)
  const ref = (playerId, rel) => {
    const src = join(PRIV, "media", "web", rel);
    const size = statSync(src).size;
    if (size > MAX_ASSET) throw new Error(`${rel} is ${size} bytes (> 24 MiB Worker asset limit)`);
    // content in the id: a re-encoded clip gets a new URL (its old one is cached immutable for a year)
    const sum = createHash("sha256").update(readFileSync(src)).digest("hex");
    const name = createHmac("sha256", salt).update(rel + "\0" + sum).digest("hex").slice(0, 32) + extname(rel);
    copyFileSync(src, join(OUT, "m", name));
    media[name] = playerId;
    return "/m/" + name;
  };

  const entries = schedule.entries
    .map((e) => {
      const p = byId.get(e.id);
      const r = (rel) => ref(p.id, rel);
      const steps = (p.act?.steps || []).map((s) => {
        const o = { ...s };
        for (const k of ["src", "base", "top", "image", "audio"]) if (o[k]) o[k] = r(o[k]);
        return o;
      });
      const extras = (p.act?.extras || []).map((x) => ({ ...x, src: r(x.src) }));
      return {
        revealAt: e.revealAt,
        card: {
          key: createHmac("sha256", salt).update("key:" + p.id).digest("hex").slice(0, 12),
          name: p.id, title: p.title, nicknames: p.nicknames || [], tagline: p.tagline || null,
          notReturn: !!p.notReturn, onName: p.onName ? r(p.onName) : null,
          hidden: p.hidden ? r(p.hidden) : null, act: { steps, extras },
        },
      };
    })
    .sort((a, b) => Date.parse(a.revealAt) - Date.parse(b.revealAt));

  writeFileSync(GEN,
    "// GENERATED by build.mjs from private/ — gitignored, never commit. Compiled into the Worker only.\n" +
    `export const TARGET = ${JSON.stringify(schedule.target)};\n` +
    `export const ENTRIES = ${JSON.stringify(entries)};\n` +
    `export const MEDIA = ${JSON.stringify(media)};\n`);
  if (!quiet) console.log(`built: ${entries.length} entries, ${Object.keys(media).length} media files -> dist-assets/`);
  return { entries, media, target: schedule.target };
}

if (process.argv[1] === fileURLToPath(import.meta.url)) build();
