# v53 - not compiled or tested on a device

## TunnelESP (Visuals tab)
Finds tunnels somebody dug or built through solid ground and boxes them in orange. A tunnel here is a straight 1-wide, 2-high
(or 3-high, setting `height`) corridor with solid blocks on both sides, above and below, at least `minLength` blocks long (default 8).
Natural caves are wide and irregular, so a long straight 1x2 corridor is almost always player-made.
- Reads every chunk once as it loads (background thread) and keeps only the short list of corridors, so it is light on memory.
- Settings: minLength, height, rangeBlocks, maxBoxes (nearest drawn), lowestY, highestY, tracers (off by default).
- Needs chunks with block data. A numbered-id server (DonutSMP) needs a few chunks first to learn which block id is air; the status line says when it is waiting.
- Not covered: tunnels dug after a chunk loaded (they appear when the chunk is sent again), servers that only send block data on request, and diagonal / stair tunnels.
- Vanilla structures with narrow straight corridors (some mineshaft and stronghold parts) can show up as false positives.
- BlockScan gained `airGrid`, which gives a chunk's air map; the tunnel finder uses it.
