# v18 (app 6.2) - changes

## GUI (Meteor Client style)
- New default layout: one dark window per category (Render, Combat, Donut, Player, Chat, Performance), side by side, scroll sideways.
- Centred bold title bar + accent line, like Meteor. Tap the title to fold a window.
- Tap a module = on/off (accent fill). Tap "+" = its settings open under it ("-" closes). Long-press = favourite.
- Boolean settings are Meteor-style checkboxes; setting names are shown as words ("Underground Below Y").
- Meteor colours are the default (purple 913DE2 on near-black). STYLE > Layout switch brings the old layout back.

## StorageESP (one module instead of StorageESP + BlockEsp + MarkerEsp)
- Chests, barrels, ender chests, shulkers, SPAWNERS, FURNACES (furnace / blast furnace / smoker), hoppers/droppers/dispensers, brewing stands.
- Beds, beacons, end portals (+ enchanting tables, bells, lecterns, pots, conduits under "Other markers").
- The whole ore/block list lives inside it too (diamond, emerald, ancient debris, gold, iron, copper, coal, redstone, lapis,
  quartz, obsidian, crying obsidian, TNT, beacon, portal frame, respawn anchor, any extra block name).
- Underground: "Underground only" + "Underground below Y", far storage is no longer squashed into "N storage" (clusterFar is off),
  up to 150 boxes, spawners drawn thicker, boxes no longer fade with distance (ESP > Distance fade).
- Name tags show how far above/below you the thing is (▲12 / ▼5), and only the nearest tags are written (ESP > Max labels).
- Removed the doubled distance in labels ("Chest 34m 34m").

## ItemId
- Reads the item in your hand every tick (no slot change needed), item use and inventory moves that ride inside the movement
  packet, moves that start in chests / the cursor, and remembers every item in any container you open.
- Unnamed items show as item#<runtimeId> instead of nothing.
- Reflection fix: ids were read as empty when the library's item definition class is not public.

# v24 - ItemId
- ItemId can no longer be switched off by an error (the manager disables any module that throws).
- Item names are read with more fallbacks: getter, record-style method, the field itself, then the "namespace:name" in the item's text form.
- Switching ItemId on now says so in chat, tells you if the inventory has not arrived yet, and if an item cannot be read it prints what the item looks like.

# v25
- FastMine (Player tab): tells only your game that you have Haste so blocks break faster. Level 1 (1.4x) stays inside the 70% break
  allowance of a Java server, so nothing illegal is sent. Levels 2-3 are faster but can snap back / be flagged.
- ThirdPersonEsp: now just "camera" (Back/Front) and "distance". Always sees through everything except ores, storage, spawners
  and liquids, and you can still walk. Fixed: on numbered-id servers (Donut) the hidden blocks fell back to air (no floor); they now use glass.

# v26 - Donut Client
- App, menu, notification, tile, chat prefix, skin pack and backup file names now say "Donut Client".
- New donut launcher icon (adaptive + legacy), in-app logo and Quick Settings tile.
- Kept on purpose so nothing is lost: package id (dev.myclient.app), the /sdcard/jcamptyz settings folder and saved GUI settings, and license keys.

# v27
- The round floating button now shows a donut (on dark purple), the notification icon is the donut outline, and the launcher has a themed (monochrome) donut for Android 13+.

# v28
- Tracers: ESP tracers now also go to ore / block boxes by default (new setting "oreTracers", on). They had stopped for blocks since StorageESP took over the block list.
- New texture pack "Smooth Blocks" (Texture packs > Install): grain-free stone, deepslate family, dirt, sand, netherrack, tuff, basalt, blackstone, planks and solid leaves.
- FpsBoost defaults: render distance cap 6 chunks, far sounds cut beyond 32 blocks.

# v29
- Tracers are drawn for every box in range before any "is it on screen" test, so chests / spawners / furnaces behind you or off to the side
  get a line too (behind you the line points the way and ends near the screen edge). Before, a tracer only existed while its box was on screen.
