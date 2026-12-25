# v57 - not compiled or tested on a device

## Spotify page: more options
- **Lyrics in the sky**: synced lyrics hang in the sky and show only while you look up (you choose how far up, default 30 degrees). It is drawn over the game, so it works with a skybox model / sky pack: the sky can look like anything, only your view angle decides when it shows.
  - Options: height in the sky, text size, lyrics timing (-2000..+2000 ms), "stay where it appeared" (pinned in the sky) or follow your view, previous/next line, dark outline, accent colour.
  - Lyrics come from lrclib.net (free, needs internet), looked up by title + artist + length, cached per song. Songs without synced lyrics show "no synced lyrics for this song".
  - Uses the ESP `fov` setting for the projection: keep it equal to your game's FOV.
- **Now playing in the corner**: title, artist, time and a progress bar on the game screen.
- **-10s / +10s** buttons and a time readout on the Spotify card.

New files: LyricsProvider.kt, SkyLyricsView.kt. Changed: SpotifyControls.kt (snapshot, seekBy), UiTheme.kt (sky* prefs), OverlayService.kt (view + options card).
