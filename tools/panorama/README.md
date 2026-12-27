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
| `menu.py` | the real menu with a site's background: four directions, one full turn as video, many screen sizes |

```
PY=client/test/.venv/bin/python; OUT=<work folder>/webcraft-sites/panorama-work
$PY tools/panorama/preview.py harbour /tmp/p.jpg --jar <minecraft client jar>
SMP_GPU=1 SMP_STACK=stack-panorama SMP_SITE=<built site> tools/heavy.sh $PY tools/panorama/render.py harbour --out $OUT/harbour
$PY tools/panorama/finish.py $OUT/harbour --size 1024        # -> $OUT/harbour/faces, seams.json, sheet.jpg
cp -al <built site> <copy>; python3 client/menu_background.py <copy> $OUT/harbour/faces      # try it without a client build
SMP_SITE=<copy> tools/heavy.sh $PY tools/panorama/menu.py <out> dirs loop sizes
```

**Choosing one:** copy its six faces to `client/menu-background/<name>/` and set `PANORAMA = "<name>"` in `client/post_stage.py`.
The other sets (`sets/*.py`) can be deleted; nothing else refers to them.

Rules for a set: a sky with constant colours (own dimension type, no timeline), so nothing moves between the six faces; no
clouds, no mobs, `tick freeze`; something to look at in every direction, straight down included.
