#!/usr/bin/env python3
from pathlib import Path
import sys

root = Path(sys.argv[1])
source = root / "core/src/main/kotlin/dev/myclient/core/modules/Freecam.kt"
if not source.is_file():
    raise SystemExit(f"Freecam source not found: {source}")
s = source.read_text()
original = s

replacements = [
('''    /** Off (default): local game mode is Creative while the camera is free, so the game's own on-screen Up/Down fly
     *  buttons are there (Bedrock's touch controls don't reliably show those in true Spectator). The NO_CLIP ability
     *  is granted either way, so you pass through blocks regardless of this setting. On: true Spectator instead
     *  (no body shown to you, camera can pass through entities too). */
    private val trueSpectator = setting(Setting.Bool("trueSpectator", false))
    /** On (default): the abilities are sent ONCE when Freecam starts and are not re-sent half a second later. The second send made
     *  the game re-apply flying / speed and the view jumped in (zoomed) right after switching on. Turn off only if the camera
     *  stays stuck against walls (no-clip missed the first send). */
    private val steadyView = setting(Setting.Bool("steadyView", true))
''',''),
('''    @Volatile private var startedAt = 0L
    @Volatile private var reasserted = false
''',''),
('''            if (!steadyView.value && active && !reasserted && now - startedAt > 500) {   // once more shortly after start, in case the first one was missed
                reasserted = true
                sendAbilities(true)          // abilities only: sending the spectator mode again resets the camera (it jumped / zoomed)
            }
''',''),
('''        startedAt = System.currentTimeMillis()
        reasserted = false
''',''),
('''        sendMode(if (trueSpectator.value) 6 else 1) // Spectator, or Creative (has the Up/Down fly buttons on touch)
''','''        // Always use local Creative mode. Spectator mode can trigger Bedrock's abrupt camera/FOV zoom on touch clients.
        sendMode(1)
'''),
('''                if (on && trueSpectator.value) runCatching { abilityLayers.add(layer(AbilityLayer.Type.SPECTATOR)) }
''',''),
('''            "Camera is free (${if (trueSpectator.value) "Spectator" else "Creative"}). Your body is frozen where you switched it on.",
''','''            "Camera is free (local Creative). Your body is frozen where you switched it on.",
'''),
]
for old, new in replacements:
    if old not in s:
        raise SystemExit("Freecam patch stopped: expected source block not found: " + old[:100].replace("\n", " "))
    s = s.replace(old, new, 1)

if "trueSpectator" in s or "steadyView" in s or "SPECTATOR" in s or "reasserted" in s or "startedAt" in s:
    raise SystemExit("Freecam patch stopped: spectator/reassertion references remain.")
if "sendMode(1)" not in s or "sendAbilities(true)" not in s:
    raise SystemExit("Freecam patch stopped: local Creative/no-clip activation was not preserved.")
if s == original:
    raise SystemExit("Freecam source was already patched; no changes made.")
source.write_text(s)
print("Freecam camera-mode patch applied: Creative only; Spectator/reassertion removed.")
