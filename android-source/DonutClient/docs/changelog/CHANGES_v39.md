# v39 - changes. Not compiled or tested in game.

- Falling through the map (rtp): X-ray / third person no longer falls back to AIR when glass or barrier is unknown (it hides nothing until a solid block id is known). Its chunk re-send now runs on its own thread (not behind the chunk-parsing queue) and sends the chunks nearest to you first.
- ThirdPersonEsp: new Clear Glass texture pack makes the glass hide-block invisible, so the hidden world looks like Freecam but you can still walk.
- FastCrystal: a crystal is hit once, and re-hit only after `rehitMs` (250) if it is still there; no more break packet on every movement packet. Place is no longer repeated every tick while waiting for the crystal.
