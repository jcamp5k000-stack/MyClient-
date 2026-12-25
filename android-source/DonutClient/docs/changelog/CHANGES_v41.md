# v41 - use the client on any server. Not compiled or tested in game.

- The address and port boxes always worked for any Bedrock server; "Use DonutSMP" was only a shortcut.
- Server transfers: networks (lobby -> game server) send a Transfer packet that made your game connect straight to the new
  server, skipping the relay (modules stopped working after the first hop). The relay now keeps the new target and sends
  your game back to itself, so you stay on the relay through every hop.
- The address box accepts "play.example.net:19133" (host and port together).
- The last 6 servers you started are listed under the address box as one-tap buttons.
- The Donut tab modules are Donut-specific but harmless elsewhere; everything else (ESP, combat, movement, chat, perf) is generic.

- New module ChunkBorders (Render tab): 16x16 chunk borders with a line every 16 blocks up and down. Settings: radius (0-3 chunks), levelsUpDown.
