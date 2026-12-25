# v29 - changes (version 7.1, code 71). Not compiled or tested in game.

- Storage ESP (and every wireframe block box): far-away boxes no longer get bigger. The old code swapped any small box for a fixed 14dp square, which was much larger than the real chest at range. Boxes now keep their true projected size; only a 4dp speck is used when the real box is smaller than that, so it doesn't disappear.
- Slow / stuck "loading textures" on join: the relay now requests the first 12 resource pack pieces the instant the server announces a pack (before Minecraft asks for any), and keeps 12 ahead instead of 4. The game's requests are then answered from memory. The log also prints "Resource pack <id>: N pieces" so you can see how big the server's pack is.
