# teaser: smp.cuzzilla.fun

The "coming soon" site on https://smp.cuzzilla.fun. It's a Cloudflare Worker serving a static page plus a tiny API.

## How the secrets stay secret
- The page (`public/`) contains **no data**. Everything it shows comes from `GET /api/state`.
- The Worker (`src/core.js`) answers with the entries whose reveal time has passed **on Cloudflare's clock**.
  Changing your PC clock does nothing.
- Media lives at `/m/<128-bit random id>`. The Worker returns the same `404` for "not revealed yet" and
  "doesn't exist", so there is nothing to enumerate.
- The schedule, player data and media are built from `private/`, which is gitignored and was never in this repo.
  If you're reading this hoping for the list: good effort, wrong place. Check back later.

## Dev
```sh
npm install
npm run build            # private/ -> dist-assets/ + src/schedule.gen.js
npm test                 # leak-proofing tests (fixture always; real build when present)
npm run preview          # http://127.0.0.1:8790  (TEASER_NOW=2027-01-01T00:00:00Z fakes the clock)
npm run deploy           # build + test + wrangler deploy
```
