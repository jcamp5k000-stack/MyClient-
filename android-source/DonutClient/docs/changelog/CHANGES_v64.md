# v64 - build fix (not compiled here)
- Fixed the build error `ChunkFinder.kt:414 Unresolved reference 'trackPlayers'`: the call was left over in the v62 source but the function was missing.
  Added it back: ChunkFinder again remembers other players it sees (AddPlayer / MovePlayer / MoveEntityAbsolute) and, once a second, adds a fading
  "players were here" bonus to the chunk each one stands in (the `players` option). Friends and players within 8 blocks of you are skipped.
