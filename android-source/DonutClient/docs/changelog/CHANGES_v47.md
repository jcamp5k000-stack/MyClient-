# v47 - Freecam up/down

Freecam now defaults to local Creative mode instead of Spectator while the camera is free (NO_CLIP is still granted
either way, so you still pass through blocks). Bedrock's touch controls show dedicated Up/Down fly buttons in
Creative but not reliably in Spectator, which is why going up/down could feel broken before.

- New setting `trueSpectator` (off by default): turn it on to go back to real Spectator (no body shown to you,
  camera passes through entities too).
- Status line now says which local mode is active and reminds you how to go up/down.
- Still local only: the server is never told your game mode changed. Not compiled or tested on a device.
