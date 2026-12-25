# v65 - not compiled or tested on a device

## StorageESP: boxes on things that are not there
Causes found in the code, all fixed:
- **Block animations.** Every chest-open animation was trusted, but bells, pistons and other blocks send the same event, so those were boxed as chests
  (and their block id could be learned as a chest). The block under the event is now checked in the chunk first: known non-storage blocks are ignored.
  If the chunk has no readable block data the animation still counts, as before.
- **Containers that are not blocks.** Chest minecarts, boats and animals (they have an entity id) and anything at 0,0,0 or more than 12 blocks away no longer get a box.
- **Wrong learned ids.** A block id learned by mistake (a common block) boxed everything of that kind. Now, when a learned id matches more than 120 blocks in a chunk
  that has far fewer block entities, it is dropped for good and the chunks are read again.
- **Old remembered boxes.** Storage remembered from an earlier visit is no longer drawn closer than 48 blocks (the game should have shown or removed it already),
  and the new setting `showRemembered` switches those faint boxes off completely.
