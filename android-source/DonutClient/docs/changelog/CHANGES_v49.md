# v49 (app 8.5) - not compiled or tested in game

## Look
- Light blue is the default colour (accent, round button and the Ware preset). It is applied once on update (uiVer 13).
- The "Ware" preset chip and the "Ware layout" switch are gone from Settings; the sidebar layout is always on.

## Storage ESP
- Found storage is now remembered per server and dimension (saved every 20 s, on dimension change and on disconnect) and drawn fainter
  until a loaded chunk confirms it, so far chests stay visible on servers that only send a few chunks. Up to 50000 remembered, 1200 boxes drawn.
- Far boxes keep a 9 dp square with a dark rim instead of a 4 dp speck.
- An error while building the boxes keeps the last good boxes instead of blanking the ESP (also BlockEsp and ChunkFinder).

## Chunk finder (no new options)
- Defaults are stronger: range 512 (up to 768), 40 boxes (up to 80), minimum score 3. New setting keys so old saved defaults do not stick.
- Shows the strongest finds in range first (score, nearer wins ties) instead of only the nearest few.
- Spawners, hoppers, dispensers, droppers and furnaces count more.
