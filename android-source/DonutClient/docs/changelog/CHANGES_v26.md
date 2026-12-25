# v26 - changes. Not compiled or tested in game.

## Slow "loading textures" on join
- The relay now requests up to 4 resource pack pieces ahead and answers the game from memory (PackPrefetch.kt).
- Removed the FastJoin note from v25: no such module exists in the code.
