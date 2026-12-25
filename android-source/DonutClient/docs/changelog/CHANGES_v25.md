# v25 - changes (version 6.8, code 68). Not compiled or tested in game.

## StorageESP did not highlight anything "sometimes"
- Cause: the storage index stopped accepting new chunks once it held 6000 blocks. Old chunks were never forgotten, so after
  flying around, nothing new was ever shown. Now the farthest blocks are forgotten instead (`StorageIndex.trim`).
- Rescans (after the server's item list arrives) are skipped when the id table did not change, and nearest chunks go first.

## Lag
- StorageESP fed every packet to its custom-id helper even with the box empty (and re-parsed the id text every time, with a
  second and third copy of every chunk in memory). The helper now only runs when custom ids are typed, does nothing when the
  text is unchanged, and keeps 250 chunks instead of 700.

## Storage not visible from far
- FpsBoost capped render distance at 6 chunks (~96 blocks) and saved it in your config. The setting is now `chunkCap`,
  default 0 (off), so the old saved value is dropped.
- Wireframes that shrink below ~14 dp on screen are drawn as a small square, so far chests stay visible.
- ESP can only see chunks the server sent: raise Minecraft's own render distance to see farther.

## Far storage underground (below deepslate)
- StorageESP range: new setting `rangeBlocks` (default 512, up to 768); below y=0 it is never less than 512.
- The overlay no longer hides block boxes (wireframes) past the generic ESP `maxRange` cut-off.
- StorageESP status now shows how many storage blocks are remembered below y=0 and how many chunks arrived with no readable block
  data (cached / sub-chunk mode). If Donut sends deep chunks that way, only the server decides what the ESP can see.

## New look: Donut Glaze (Settings > STYLE > preset, applied once on update)
- Icing + sprinkles strip along the top of the menu (STYLE > "Icing + sprinkles on top" to turn off), chocolate + strawberry
  colours, rounder corners. The menu's version tag now shows the real app version instead of a fixed "v6.2".
