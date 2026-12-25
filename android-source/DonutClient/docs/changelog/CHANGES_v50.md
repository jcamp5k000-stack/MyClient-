# v50 (app 8.6) - not compiled or tested in game

## AutoTotem: slow, and only worked after opening the inventory
- Cause: the module trusts its own copy of your offhand. When your totem popped, the server did not resend that slot, so the copy
  still said "totem" and nothing happened until opening the inventory made the server resend everything.
- Inv now watches your own totem-pop event (EntityEvent CONSUME_TOTEM for you) and empties the offhand copy at once
  (or your hand slot, if the popped totem was in your main hand).
- Right after a pop the move has no delay. Normal delay is now 40 ms (was 400; new setting key moveDelayMs, so the old saved value is dropped).
- A move with no answer is given up after 0.6 s (was 1.5 s); after a refusal the other request style is tried on the next tick,
  and after 6 failures in a row it waits 2 s instead of spamming the server.
- Still needs the server to have sent your inventory once (status shows "Inventory not seen yet" otherwise).

## Freecam zooming in
- Freecam sent the spectator game mode a second time half a second after starting. Switching mode makes the game reset its camera,
  which shows up as a sudden zoom / jump that only happens sometimes (it depends on timing). It now re-sends the abilities only.
- If it still zooms, note WHEN (on start, when you stop moving, near blocks) - a high flySpeed also stretches the field of view
  while you fly; lower flySpeed if that is what you see.
