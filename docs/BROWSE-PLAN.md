# Browse skins + browse schematics in the game (owner ideas 2026-12-27; approved the same day, not started)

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
| By player name | Mojang: name -> uuid -> textures (about 200 requests per 2 minutes per IP, so cache) |
| Famous players | our list of names, same lookup |
| The boys | skins worn here; copying can be switched off by the wearer |
| Our collection | our own drawn skins, themed and tagged |
- No documented skin SEARCH was found: MineSkin's API spec only lists (`/get/list`), its terms page was a 404; NameMC and Skindex terms
  couldn't be read (404/403). Hugging Face skin sets have no clear licence or origin, and nobody checked them for bad content: not used.
- Everything else: a link to a skin site in a new tab + drag and drop / paste of the file.

## Schematics: sources
- **MineMev** (minemev.com): public documented JSON API, "public and free to use": search, tags, details, files, preview.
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
- Starts after the small update and bases.
