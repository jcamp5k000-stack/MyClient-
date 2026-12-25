# v55 - not compiled or tested on a device

## Freecam: no more zoom when switching on
- Freecam used to send its own hardcoded walk/fly speeds to the game, which changed the field of view (a big zoom that stayed on).
- It now remembers the server's own ability layer (flags + walk/fly speed) and sends it back with only fly / no-clip changed, so the game's speeds never change. Switching off restores exactly what the server had.
- `cameraBoost` (default 0 = the game's own speed). Raising it makes the camera faster but can change the view again.

## StorageESP
- Fixed: a chunk that was sent again wiped every remembered chest in it that the new data did not re-find (chests seen through block-entity packets or chest animations, or in a facing the id table does not know yet). That was "sometimes it doesn't highlight the chest at all". Now a remembered block is only dropped when the chunk shows air or a known other block at that spot.
- Faster id learning (numbered-id servers like DonutSMP only know ONE facing of each chest from the creative list): ids are now learned from the first block entity that shows one (was: two sightings, 4 probes per chunk -> 24), and also from chest animations, opened containers and block-entity packets, by reading the block from the remembered chunk.
- New settings `fill` (on) and `fillStrength` (22): translucent sides on storage boxes, so chests light up instead of only being a thin outline. Remembered-from-earlier-session boxes stay outline-only.
