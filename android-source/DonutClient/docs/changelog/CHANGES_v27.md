# v27 - changes (version 6.9, code 69). Not compiled or tested in game.

## StorageESP: see past the 4-chunk radius on DonutSMP
- New setting `extendRadius` (default 16 chunks, 0 = off, up to 48). The relay raises the render distance your game asks the
  server for; it never lowers it. The status lines show what the game asked, what the relay asked, and what the server granted.
- Important limit: the ESP can only draw chunks the server SENDS. If DonutSMP caps everyone at 4 chunks, the status will say
  "server granted 4" and nothing farther can be found by any client. Rejoin after changing the setting (the game only asks on join
  or when you move its render-distance slider).
- Bigger radius = more chunks for your phone to load and scan. Lower `extendRadius` if the game stutters.

## Fix: FpsBoost `chunkCap` never worked
- The relay forwards the game's original packet bytes, so editing the radius packet in place had no effect. It now sends an edited
  copy (same method as above). If you set `chunkCap`, it also lowers what StorageESP asks for (FpsBoost runs after it).

## New PvP modules adapted from Lumina Client (GPLv3), in LuminaPvp.kt
- Hitbox: your game is told players are wider/taller (width, height). Server hitboxes are unchanged.
- Criticals: a small hop after each hit (jumpHeight, cooldownMs). You will see yourself bounce.
- AntiCrystal: the server sees you `yOffset` blocks lower, so crystal blasts above you reach less.
- Already here, so not ported again: KillAura / TriggerBot (cover Lumina's Killaura, TriggerBot, Reach), AutoTotem, Velocity.
- NOT ported: AutoArmor (this client does not track worn armor), TPAura / InfiniteAura / QuickAttack / CritBot's teleports /
  OpFightBot (teleport-style attacks that need game state this relay does not track and that I cannot test).
- Licence: Lumina is GPLv3, so if you distribute this app you must also publish its source under GPLv3.
