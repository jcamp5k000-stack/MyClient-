# v46 - Third Person X-Ray

Extended the existing ThirdPersonEsp module (packet-based, local only - not a game-engine camera hook):

- New setting `wallMode`: Terrain only (bases/tunnels/builds still show) or All but ores - was hard-coded to the latter.
- New setting `resetCamera`: a one-shot switch that resyncs the hidden blocks and abilities, then flips itself back
  off. Use this if the see-through ever looks stuck.
- Status line now shows ON/OFF, the current distance and the wall mode.
- distance (1.5-8 blocks) already existed and is unchanged.

Not renamed: the module stays "ThirdPersonEsp" internally so saved configs and .toggle/.set chat commands for it
keep working - a display name with spaces would break both. The on-screen description now reads
"Third Person X-Ray: see through walls in third person".

What this can't do (needs the real game engine, not a proxy): a camera independent of the player's position/rotation
with its own free movement and zoom, or true clipping through terrain rather than hiding blocks behind a texture swap.
Not compiled or tested on a device.
