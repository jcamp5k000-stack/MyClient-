# v60 (app 8.7) - not compiled or tested in game. Chunk finder only; no new options.

## Chunk finder reads the real blocks, including below deepslate
- Every loaded chunk (within 24 chunks of you) is read once, and counted for what players build:
  glass / stained glass / concrete, hoppers / droppers / dispensers / observers / pistons, redstone lamps and blocks, TNT, enchanting tables
  (never natural, and not in villages or mineshafts), valuable blocks (diamond / emerald / gold / iron / netherite blocks, beacons),
  obsidian walls (16+), and chunks with an unusually rich ore count (14+). Planks / bricks / crafting tables / bookshelves only add a little,
  and only next to the blocks above, so villages and mineshafts are not flagged.
- Below y=0 (the deepslate layer) built blocks score higher, and the label gets "DEEP": nothing natural is built down there except
  mineshafts and ancient cities, whose blocks are in none of the lists.
- Every find states the real numbers in its reason (status / alert): "23 hidden below y=0", "9 built blocks (4 kinds)", ...
- Works on whatever block ids the server taught us (plus computed ids on servers with hashed block ids). A block name this game
  version does not use is simply never found: it can only miss, never invent.
- Needs chunks that arrive with their blocks (the normal mode). Chunks sent in sub-chunk request mode still count through StorageESP's blocks.

## Chunk highlight like a Java client (still no new options)
- A flagged chunk is the full 16 x 16 square plate (filled, outlined, coloured by how strong the find is) PLUS its four vertical borders
  rising 48 blocks from the plate, so it reads as a chunk column from far away. Before there was one thin line in the middle of the plate.
  Every chunk of a base gets them, in the plate's colour. This uses the existing "beam" switch (on by default).
