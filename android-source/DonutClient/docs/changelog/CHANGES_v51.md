# v51 - not compiled or tested on a device

## 20 new texture packs (30 in total), made by tools/gen_packs2.py into app/src/main/assets/packs
CPvP: Low Fire, No Pumpkin Blur, No Vignette, Crystal Pink / Cyan / Lime / Red, Obsidian Pop, Neon Armor, Pastel Armor,
Glint Blue / Pink / Red.
Donut: Donut Theme, Donut Pink, Donut Dark, Sprinkle Leaves, Valuables Pop, Spawner Glow, Sweet Planks.
All are listed in the app's texture pack screen (TexturePacks.kt). They only change how things look on your own screen.
The art is drawn by script and has not been looked at in game: if a texture shows up wrong, the file path inside that pack may need adjusting for your game version.

## Freecam
- New setting `steadyView` (on by default): the abilities packet is no longer sent a second time half a second after Freecam
  starts. That second send is the most likely cause of the view jumping in / zooming right after switching on.
  If the camera gets stuck on walls with it on, turn it off.
