# v20 - changes

## New: Quick Transfer pack (Texture packs list)
- A UI resource pack that makes inventory and chest slots move items in one tap:
  - tap / click / Enter on a slot  = the whole stack jumps to the other container (same as shift-click)
  - right-click or press-and-hold  = moves one item at a time
- It changes only three button mappings of Minecraft's own slot button (ui/ui_common.json, through the
  non-destructive `modifications` system), so the rest of the UI stays vanilla and other UI packs keep working.
- The crafting grid and crafting result use a different slot type and are left alone.
- Install it from the app (Texture packs > Quick Transfer), then switch it on in Settings > Global Resources.
  Turn it off there any time to get normal pick-up and place back.
- Tested against Mojang's current UI files (bedrock-samples, Dec 2026): all three mappings it replaces exist exactly once.
  It has NOT been tried inside the game yet. If Mojang renames those buttons in a future update the pack simply stops
  having an effect (it does not break the screen). Regenerate with `python3 tools/gen_packs.py`.

## Housekeeping
- Version 6.3 (code 63).
- tools/gen_packs.py builds the new pack; TexturePacks.kt lists it.
