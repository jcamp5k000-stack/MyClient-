# v52 - not compiled or tested on a device

## New "Storage" section
- A new Storage tab (between Visuals and Combat) holds the StorageESP module.
- The storage settings that used to sit in the ESP module moved into StorageESP: `drawBoxes` (was ESP > storage),
  `tracers` and `tracerMax` (storage lines now have their own switch and limit, separate from the ESP "blockTracers" lines
  that still cover anchors and custom blocks).
- Because the settings moved, they start at their defaults once (boxes on, lines on, 24 lines) instead of copying the old ESP values.
- Nothing else changed: the box colours, ranges and what counts as storage are the same.
