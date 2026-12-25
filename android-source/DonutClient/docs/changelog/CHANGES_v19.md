# v19 - changes

## See further underground
- BlockEsp (ore / block ESP): range now defaults to 256 and goes up to 512 (was 128 / 256); max boxes 300 (up to 600); remembers 700 chunks (up to 1200).
- StorageFinder: range default 256 (was 160), max boxes 250 (up to 600).
- ESP: max range default 400 (was 250).
- The ESP can only draw what the server has sent. Anything past the server's render distance shows up only once you
  have been near it (chunks are remembered). Raise your in-game render distance for the most reach.

## Third-person X-ray
- ThirdPersonEsp (switch it on when you press the game's perspective button) now defaults to the X-ray look:
  every block except ores / storage is hidden, so the third-person camera looks through the ground.
- Hidden blocks stay solid (barrier), so you can still walk normally. seeThroughMode 2 (air) is like Freecam but
  you will fall, so it is not the default.
- Already-saved configs keep their old value: set seeThroughStyle to "All but ores" in the module's settings.

## Manual block ids (DonutSMP numbers its blocks)
- BlockEsp (shown under StorageESP) has a new setting `manualIds`: type ids like `123, 456=Diamond, ancient_debris=789`.
  Each gets its own colour and is drawn as ore ESP. Find an id with FindBlockId (place / break / tap the block).
- X-ray never hides ids typed there, so they stay visible in third-person X-ray too.
- ThirdPersonEsp new settings (leave empty = automatic):
  - `airId`: id of air. Use it when the status says "still learning air".
  - `barrierId`: block the hidden blocks turn into (a barrier or glass id), so you stay solid.
  - `keepIds`: more ids that stay visible.
- The status now shows the typed ids that are in use.
