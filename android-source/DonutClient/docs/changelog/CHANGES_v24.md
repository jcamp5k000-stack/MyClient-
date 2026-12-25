# v24 - changes (version 6.7, code 67). Not compiled or tested in game.

## ItemId: items "can't be identified"
- Cause: every item-list packet REPLACED the relay's item registry. Servers with custom items (Geyser / DonutSMP) send a
  second list holding only the custom items, which wiped every vanilla item; an item with an unknown id then had no
  definition at all.
- Now: lists are MERGED (new `LenientItemRegistry`); an unknown id gets a stand-in so it still shows as `item#123` and is
  named the moment its name is learned; the item list is also accepted from `ItemRegistryPacket` (newer name).
- Block items with no item name are named after the block they place.
- Messages now include the custom name (renamed / server-made items) and the stack size.

## Block tracers
- Cause: StorageESP and custom-id boxes are "wireframe" boxes and the overlay skipped tracers for every wireframe box,
  so block tracers never showed.
- Now: storage, spawners, shulkers, anchors, custom ids and blocks have their own switch `blockTracers` (new name, on).
  It no longer needs the entity `tracers` switch.
- New settings: `tracerFrom` (Crosshair / Bottom / Top, default Bottom), `tracerWidth`, `tracerMax` (only the nearest N,
  default 24). Lines have a dark rim so they read on any background.

## StorageESP
- Finds storage from three sources instead of one: block entities, the chunk's block palette (chests, trapped / ender /
  copper chests, barrels, all shulker colours, spawners, furnaces, hoppers, droppers, dispensers, brewing stands) and live
  block updates. A chest with no block entity is still found.
- Learns the block id of every chest state from the chests the server does report, then rescans remembered chunks.
- Broken storage disappears (chunks that are re-sent replace what was remembered; block updates remove / add at once).
- Chests you opened turn grey (`markOpened`). `blockScan` switches the palette scan off. Max boxes 400.
- Status line shows how many ids are known and how many chests were found by block data only.
