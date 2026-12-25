# v59 - not compiled or tested on a device

## Skybox is now the real sky (5 texture packs), not an overlay
Bedrock can replace the Overworld sky with a cubemap: six pictures at textures/environment/overworld_cubemap/cubemap_0..5.png
(0 south, 1 east, 2 north, 3 west, 4 up, 5 down). The game draws them as the sky, so everything looks right: trees and buildings
are in front of it, and nothing is painted over your screen.
- New packs in the Texture packs page: Sky: Night, Sky: Sunset, Sky: Aurora, Sky: Nebula, Sky: Void. Made by tools/gen_skyboxes.py
  (every pixel is computed from its 3D direction, so the six faces join up).
- The old screen-overlay skybox is gone from the Spotify page (its setting stays off). The Spotify page now points to the Sky packs.
- Lyrics in the sky are unchanged: they hang in front of whatever sky the game shows.

Limits of Bedrock's skybox (not something the client can change):
- Overworld only. The Nether and the End keep their own sky.
- The sky is one still picture day and night; the game's clouds, sun and moon are drawn on top.
- Not shown with Vibrant Visuals / deferred lighting on (a known game bug): switch those off.
- Some Bedrock versions draw the cubemap slightly shifted up or down (a known RenderDragon issue), and which compass direction face 0 points to is not documented, so the sky may be turned a quarter or half turn. The six faces turn together, so they still join.
