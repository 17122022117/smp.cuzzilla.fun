# Menu background

The game shows six pictures as the slowly turning background of every screen outside a world: connecting, kicked/left,
Options from there, and "Loading terrain" while joining. These tools make our own: a purpose-built night set, built and
photographed in a throwaway world. The sets are invented for this and have nothing to do with any world of the server.

| File | What it does |
|---|---|
| `sets/<name>.py` | one set: the blocks (seeded, so always the same), the camera, and the sky, fog, moon and light colours |
| `voxels.py`, `parts.py` | the block canvas (noise, terrain, trees, export to vanilla structure files) and shared pieces |
| `preview.py` | a rough picture without server or browser, ~20 s: for composing |
| `render.py` | own test stack + our client: six 90-degree photographs from one point |
| `finish.py`, `cube.py` | picks the shots that join best, adds the glow on the sphere, measures all twelve edges, writes the faces |
| `legible.py` | how readable the menu's text stays during a whole turn, in numbers |
| `menu.py` | the real menu with a site's background: four directions, one full turn as video, many screen sizes, Options, connecting, in and out of a world |

```
PY=client/test/.venv/bin/python; OUT=<work folder>/webcraft-sites/panorama-work
$PY tools/panorama/preview.py harbour /tmp/p.jpg --jar <minecraft client jar>
SMP_GPU=1 SMP_STACK=stack-panorama SMP_SITE=<built site> tools/heavy.sh $PY tools/panorama/render.py harbour --out $OUT
$PY tools/panorama/finish.py $OUT/harbour        # -> $OUT/harbour/faces (1024 px), ship (512 px, for the client), seams.json, sheet.jpg
$PY tools/panorama/legible.py $OUT/harbour/ship
cp -al <built site> <copy>; python3 client/menu_background.py <copy> $OUT/harbour/ship      # try it without a client build
SMP_SITE=<copy> tools/heavy.sh $PY tools/panorama/menu.py <out> loop sizes others world
```

**Choosing one:** copy its six 512 px faces (`ship/`) to `client/menu-background/<name>/` and set `PANORAMA = "<name>"` in `client/post_stage.py`.
The other sets (`sets/*.py`) can be deleted; nothing else refers to them.

**Size:** every screen blurs the background, so 512 px looks the same as 1024 px (99.9 % of the pixels within 2 of 255 levels) and is
about a third of the download. Only a player who turns Menu Background Blur off sees a softer picture. No 256-colour PNGs: they
band in the dark sky.

Rules for a set: a sky with constant colours (own dimension type, no timeline), so nothing moves between the six faces; no
clouds, no mobs, `tick freeze`; something to look at in every direction, straight down included,
but nothing bright there (the menu's small print) or right above the horizon (its text). Don't put columns at exactly 45 degrees
to `YAW`: their corners then lie on the face edges and look like bad seams to the measurement.
