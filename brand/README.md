# brand/

Shared smp.cuzzilla.fun brand assets, one source for every surface (docs/BRANDING.md):

| File | Used by |
|---|---|
| `fonts/anton.woff2`, `fonts/jetbrains-mono.woff2` (latin subsets, SIL OFL 1.1, licences beside them) | gateway pages, game client splash |
| `fonts/arimo-bold.woff2` (latin), `fonts/noto-arabic-bold.woff2` (arabic), SIL OFL 1.1, licences beside them | the drift points in the game, where a device has no Arial; loaded only then |
| `favicon.svg`, `favicon.png` (192 px, rendered from the SVG) | gateway pages, game client |
| `gate.css` | gateway login / error pages (served at `/brand/gate.css`) |

Self-hosted on purpose: the game page's CSP only allows our own origin, and the login page shouldn't call Google.
The teaser (`teaser/`) keeps its own copy of the favicon and still loads the same two fonts from Google Fonts.
Re-render the PNG after changing the SVG: `rsvg-convert -w 192 -h 192 favicon.svg -o favicon.png`.
