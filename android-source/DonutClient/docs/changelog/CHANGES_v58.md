# v58 - not compiled or tested on a device

## Lyrics in the sky, now like the "Lyrics in the Sky" mod
- **Three modes** (Spotify page > Lyrics in the sky > Mode):
  - **Sky**: the current line builds up word by word on a board high in the sky, shown while you look up (as before, but word by word).
  - **Around you**: each word appears as it is sung, one after another along an arc in front of you, and stays where it appeared while you turn. Words fade out after a few seconds.
  - **Screen**: the same word-by-word build-up as subtitles near the bottom of the screen (no need to look up).
- **Word by word**: the lyrics source only times whole lines, so each line's time is shared out over its words by length (estimated, like the mod does when a song has no per-word timing). Words not sung yet are faint. Switch it off to show whole lines.
- **Colours**: Accent, White, Sunset, Ocean, Neon, Gold (words take turns in the palette colours).
- **Fonts**: Clean, Script, Blocky (system fonts: Blocky is a bold monospace, not the Minecraft font).
- **Skybox** (Off, Night, Sunset, Aurora, Nebula, Void): a sky gradient above your horizon line with stars that stay fixed in the world, fading in as you look up. Aurora has slow ribbons, Nebula has soft colour clouds. `Skybox strength` sets how strong it is.
  It is drawn over the game screen, so it also covers trees and buildings that reach into the sky; lower the strength if that bothers you.

Changed: SkyLyricsView.kt (rewritten, the now-playing corner is unchanged), UiTheme.kt (skyMode, skyPalette, skyFont, skyWordByWord, skyBox, skyBoxAlpha), OverlayService.kt (the options card).
The old "use the menu accent colour" switch is replaced by the Accent / White palettes.
