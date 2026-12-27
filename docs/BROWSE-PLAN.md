# Browse skins + browse schematics in the game (owner ideas 2026-12-27; proposed, not approved, not started)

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

## Open (owner)
Mix of sources OK? Copying friends' skins with an off switch? Names for the famous list? Friends' builds shared only on request?
