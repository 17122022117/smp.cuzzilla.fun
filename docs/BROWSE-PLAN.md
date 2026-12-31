# Browse skins + browse schematics in the game (owner ideas 2026-12-27; approved the same day; live since 2026-12-31)

Owner: finding your own PNG / .litematic is inconvenient. Keep "Add PNG..." and "Add file...", add a **Browse** button to both pages:
cards with a 3D model, search, one click to take it. Schematics also show materials and description BEFORE adding.
One shared browse screen (search, tabs, cards, preview) for both; mouse, touch and controller.

## How it runs
- Only the gateway talks to other sites (the client's CSP stays as it is): fixed hosts, fixed paths, size and time limits, cache on
  disk, a per-player and a total rate limit. Never sends who is asking. A site that is down = that tab says so, the rest works.
- Every file goes through the parsers we have (`skins.clean_png`, `schematics.parse`): what players get is always our own re-encoded copy.

## Skins: sources
| Tab | Source |
|---|---|
| Famous | our list of 27, our own copies: `<db dir>/browse/famous/` (index.json + PNGs). NOT in the repo (other people's skins): copied to the homelab by hand |
| Friends | skins worn here; the wearer's switch "Friends can copy" on the Skins screen (default yes) |
| Our own | thirteen drawn by `tools/draw_skins.py` into `gateway/smpgate/collection/`; tags are searched too |
| By name | Mojang: name -> uuid -> textures (they allow about 200 requests per 2 minutes per IP; we stay under 100 and keep a cache) |
- No documented skin SEARCH was found: MineSkin's API spec only lists (`/get/list`), its terms page was a 404; NameMC and Skindex terms
  couldn't be read (404/403). Hugging Face skin sets have no clear licence or origin, and nobody checked them for bad content: not used.
- Everything else: "Add PNG..." as before. No drag and drop or paste: the client blocks dropped files on purpose (DECISIONS.md § Schematics in the game).

## Schematics: sources
- **MineMev** (minemev.com), read again 2026-12-30, nothing against it: its developers page says "Our own API ... is public and free to use"
  (`/api/v2/search|details|files|preview/{vendor}/...`; the older `/api/...` paths still answer). robots.txt forbids /material_list/, /upload, /accounts/ and
  such, not /api/; the file host's has no rules. No limit for API users is written anywhere: we stay under 60 requests a minute in all, answers are kept
  15 min to 24 h. Files: `www` sends on to `cdn.minemev.com`. 412 posts are MineMev's own, nearly all farms, storage and redstone, hardly any houses.
  Gives title, description, tags, versions, author, pictures, files. Materials: we count them from the file ourselves.
  Its terms: "Content posted by users is the property of the respective creators": show the author + link, keep only a short cache,
  no public re-hosting. It also lists other sites' posts ("vendors"): only MineMev's own at first.
- RedenMC: robots.txt forbids /api/: not used. Choculaterie, MCodex: no terms or docs readable: only after asking them.
- **The boys' builds**: schematics friends choose to share (off by default), later builds saved on the plot server.
- Shown before adding: 3D preview, size, block count, materials (stacks + what you already carry), description, author, game version,
  a warning when it is over our size limit or uses blocks this version doesn't have.
- Farms: a note that a farm from another version may not work.

## Decided (owner 2026-12-27)
- Sources as above for both. Friends may copy each other's skins; the wearer has an off switch.
- Famous list: Minecraft YouTubers of about 2012-2014. Many accounts changed their skin since: look at each one before it goes in.
  Looked up 2026-12-27, all with their own skin: SkyDoesMinecraft, JeromeASF, BajanCanadian, CaptainSparklez, deadlox, TrueMU, Huskymudkipz, SSundee, AntVenom,
  stampylongnose, IballisticSquid, DanTDM, Xephos, Honeydew, popularmmos, gamingwithjen, Vikkstar123, SethBling, EthoLab, ihasCupquake, Aphmau,
  Chimneyswift11, AshleyMariee, NoahCraftFTW, Docm77, paulsoaresjr, Notch, Dinnerbone. Keep our own copy of the skin as it was on that day: the owner
  wants that era, and accounts change. That an account belongs to the YouTuber is judged from the name and skin, not proven.
- **Friends' builds are private unless they press share themselves**: a private build that's easy to copy would be lame. Nothing about an unshared
  build shows anywhere (no name, no count), un-sharing takes it out at once, and only whoever added a schematic can share it.
- EthoLab is left out: the account wears a joke skin today, not the old look (owner 2026-12-30). Xephos and Stampy stay with today's variants.
  The line on each card says "by account name".

## How it is built
- Gateway: `browse.py` (routes, limits, cache, the only way outside), `browse_skins.py`, `browse_schem.py`, `browse_work.py` (schematics are read in a process
  of its own). `BROWSE_OUTSIDE=0` in .env switches Mojang and MineMev off; the rest goes on. Cache: `<db dir>/browse/cache/`, not in the backup.
- Client: `SmpBrowseScreen` (tabs, search, cards), `SmpBrowseSkins`, `SmpBrowseSchem` + `SmpSchemDetail`, `SmpSkinShelf` (all skins in sight in one pass),
  `SmpBrowsePictures` (textures only while a card is in sight or one row away).
- Tests: `gateway/tests/test_browse.py`, `test_browse_schem.py`; `client/test/qol/test_browse_skins.py`, `test_browse_schem.py`. They never ask the real sites.

## Checklist (live since 2026-12-31; what has no tick was NOT checked before)
- [x] Browser tests of both pages have run on the release build: mouse, controller, touch.
- [ ] One page of 24 MineMev cards, nothing cached, through the whole gateway in its container on the weak machine: a login and `/healthz` beside it
  answer within 200 ms; the gateway process takes at most 50 MB more while it fetches and is back within 5 minutes. (Measured so far: only the
  picture process, and `/healthz` of a small test server beside it.)
- [x] The famous skins (webcraft-sites/teams/browse/famous/: index.json + 27 PNGs) are copied to `<db dir>/browse/famous/` on the homelab, readable for the
  gateway's user. Without them the tab only says "Nothing here yet." They must never get into the public repo.
- [x] The gateway goes first, then the client: an old client doesn't notice the new routes, a new client without them shows an error on both pages.
- [ ] "By name" tried once with a real name from the homelab's address (Mojang answers it, the skin arrives), and `BROWSE_OUTSIDE=0` is known as the way to switch it off.
