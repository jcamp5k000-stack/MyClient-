# v45 - changes

- ChunkFinder: the chunk marker's colour now shows how sure it is, instead of one fixed colour.
  Yellow near your `minScore` cutoff, through orange, to red at `colorCap x minScore` (and anything higher).
  Works in both the Outline and Plate styles. New settings: `colorByScore` (on by default) and `colorCap` (default 3x).
  Turn `colorByScore` off to go back to the single "Sus chunks" colour from Settings.
- The on-screen tag now also shows the percentage, e.g. "SUS 62% 320, -80".
- No change to the relay, the protocol library, or anything else. Not compiled or tested on a device.
