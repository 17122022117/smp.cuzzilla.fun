// Local preview of the Worker (no Cloudflare needed): node test/serve.mjs [port]
// TEASER_NOW=<ISO date> fakes the clock, to preview any point of the schedule. Local only.
import { createServer } from "node:http";
import { readFileSync, statSync } from "node:fs";
import { extname, join, normalize } from "node:path";
import { fileURLToPath } from "node:url";
import { handle } from "../src/core.js";

const ROOT = join(fileURLToPath(new URL("..", import.meta.url)), "dist-assets");
const TYPES = { ".html": "text/html; charset=utf-8", ".js": "text/javascript", ".css": "text/css", ".svg": "image/svg+xml",
  ".png": "image/png", ".webp": "image/webp", ".mp4": "video/mp4", ".mp3": "audio/mpeg", ".txt": "text/plain" };

export const fileAssets = (root = ROOT) => ({
  async fetch(req) {
    let p = decodeURIComponent(new URL(req.url).pathname);
    if (p.endsWith("/")) p += "index.html";
    const file = normalize(join(root, p));
    if (!file.startsWith(root)) return new Response("nope", { status: 404 });
    let st; try { st = statSync(file); } catch { return new Response("not found", { status: 404 }); }
    if (!st.isFile()) return new Response("not found", { status: 404 });
    const body = readFileSync(file), type = TYPES[extname(file)] || "application/octet-stream";
    const range = /bytes=(\d*)-(\d*)/.exec(req.headers.get("range") || "");
    if (range) {
      const a = range[1] ? +range[1] : 0, b = range[2] ? +range[2] : body.length - 1;
      return new Response(body.subarray(a, b + 1), { status: 206, headers: { "Content-Type": type, "Accept-Ranges": "bytes",
        "Content-Range": `bytes ${a}-${b}/${body.length}`, "Content-Length": String(b - a + 1) } });
    }
    return new Response(body, { headers: { "Content-Type": type, "Accept-Ranges": "bytes" } });
  },
});

export async function serve(port, data, nowFn = () => Date.now()) {
  const env = { ASSETS: fileAssets() };
  const server = createServer(async (req, res) => {
    const headers = new Headers();
    for (const [k, v] of Object.entries(req.headers)) if (typeof v === "string") headers.set(k, v);
    const r = await handle(new Request(`https://${req.headers.host}${req.url}`, { method: req.method, headers }), env, data, nowFn());
    res.writeHead(r.status, Object.fromEntries(r.headers));
    res.end(req.method === "HEAD" ? undefined : Buffer.from(await r.arrayBuffer()));
  });
  await new Promise((r) => server.listen(port, "127.0.0.1", r));
  return server;
}

if (process.argv[1] === fileURLToPath(import.meta.url)) {
  const { ENTRIES, MEDIA, TARGET } = await import("../src/schedule.gen.js");
  const fake = process.env.TEASER_NOW ? Date.parse(process.env.TEASER_NOW) : null;
  const t0 = Date.now();
  const port = +(process.argv[2] || 8790);
  await serve(port, { entries: ENTRIES, media: MEDIA, target: TARGET }, () => (fake ? fake + (Date.now() - t0) : Date.now()));
  console.log(`teaser preview on http://127.0.0.1:${port}/` + (fake ? `  (clock = ${process.env.TEASER_NOW})` : ""));
}
