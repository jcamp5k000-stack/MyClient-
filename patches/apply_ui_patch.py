#!/usr/bin/env python3
from pathlib import Path
import sys

root = Path(sys.argv[1])
overlay = root / "app/src/main/kotlin/dev/myclient/app/OverlayService.kt"
storage = root / "core/src/main/kotlin/dev/myclient/core/modules/StorageFinder.kt"
if not overlay.is_file() or not storage.is_file():
    raise SystemExit("Expected OverlayService.kt and StorageFinder.kt were not found.")

s = overlay.read_text()
def replace_once(old, new, label):
    global s
    if old not in s:
        raise SystemExit("UI patch stopped: missing expected source block: " + label)
    s = s.replace(old, new, 1)

replace_once('''        val names = (if (UiTheme.columns || UiTheme.meteorGui) listOf("MODS") else Category.values().map { it.name }) +
            (if (owner) listOf("KEYS") else emptyList()) + listOf("HUD", "CFG", "STYLE")''',
'''        val names = (if (UiTheme.columns || UiTheme.meteorGui) listOf("MODS") else Category.values().map { it.name }) +
            (if (owner) listOf("KEYS") else emptyList()) + listOf("HUD", "CFG", "STYLE", "SPOTIFY")''', "normal tab list")
replace_once('''        } else if (tab == "KEYS") {
            buildKeys(box)
        } else if (tab == "MODS") {''',
'''        } else if (tab == "KEYS") {
            buildKeys(box)
        } else if (tab == "SPOTIFY") {
            buildSpotify(box)
        } else if (tab == "MODS") {''', "normal page renderer")
replace_once('''        "PERF" -> "\\u26A1"
        "KEYS" ->''',
'''        "PERF" -> "\\u26A1"
        "SPOTIFY" -> "\\u266B"
        "KEYS" ->''', "Spotify tab icon")
replace_once('''        val pages = listOf("HUD", "BINDS", "CFG", "STYLE") + (if (owner) listOf("KEYS") else emptyList())''',
'''        val pages = listOf("HUD", "BINDS", "CFG", "STYLE", "SPOTIFY") + (if (owner) listOf("KEYS") else emptyList())''', "Ware page list")
replace_once('''        val pages = pagesIn ?: (listOf("HUD", "BINDS", "CFG", "STYLE") + (if (License.isOwner(this)) listOf("KEYS") else emptyList()))''',
'''        val pages = pagesIn ?: (listOf("HUD", "BINDS", "CFG", "STYLE", "SPOTIFY") + (if (License.isOwner(this)) listOf("KEYS") else emptyList()))''', "Ware fallback page list")
replace_once('''            tab == "BINDS" -> buildBinds(box)
            tab == "CFG" -> buildCfg(box)''',
'''            tab == "BINDS" -> buildBinds(box)
            tab == "SPOTIFY" -> buildSpotify(box)
            tab == "CFG" -> buildCfg(box)''', "Ware page renderer")
replace_once('''        "KEYS" -> "Keys and devices"
        else -> ""''',
'''        "KEYS" -> "Keys and devices"
        "SPOTIFY" -> "Now playing and Spotify playback controls"
        else -> ""''', "Ware page hint")
replace_once('''        "KEYS" -> "Keys"
        "HUD" -> "HUD"''',
'''        "KEYS" -> "Keys"
        "SPOTIFY" -> "Spotify"
        "HUD" -> "HUD"''', "Tab title mapping")
replace_once('''            .forEach { m -> box.addView(switchRow(m.name, UiTheme.isBound(m.name)) { setBound(m, it) }) }
        addSpotifyControls(box)
    }


    /** Spotify media controls live directly underneath the module binds, in the existing client GUI. */
    private fun addSpotifyControls(box: LinearLayout) {''',
'''            .forEach { m -> box.addView(switchRow(m.name, UiTheme.isBound(m.name)) { setBound(m, it) }) }
    }


    /** Standalone Spotify page with artwork and transport controls. */
    private fun buildSpotify(box: LinearLayout) {''', "Move Spotify out of Binds")
# Add artwork view and refresh bitmap alongside metadata.
replace_once('''        card.addView(label("SPOTIFY", 12f, accent).apply { typeface = Typeface.DEFAULT_BOLD })
        val track = label("Checking Spotify…", 12f, dim).apply { setPadding(0, dp(6), 0, dp(10)) }
        card.addView(track)
''',
'''        card.addView(label("SPOTIFY", 12f, accent).apply { typeface = Typeface.DEFAULT_BOLD })
        val artwork = android.widget.ImageView(this).apply {
            scaleType = android.widget.ImageView.ScaleType.CENTER_CROP
            background = rounded(UiTheme.withAlpha(accent, 30), 10)
            layoutParams = LinearLayout.LayoutParams(dp(144), dp(144)).apply {
                gravity = Gravity.CENTER_HORIZONTAL
                topMargin = dp(10); bottomMargin = dp(10)
            }
        }
        card.addView(artwork)
        val track = label("Checking Spotify…", 13f, UiTheme.textColor).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(4), 0, dp(10))
        }
        card.addView(track)
''', "Spotify artwork layout")
replace_once('''                track.text = SpotifyControls.trackText(this@OverlayService)
                playPauseButton?.text = if (SpotifyControls.isPlaying(this@OverlayService)) "Ⅱ" else "▶"''',
'''                track.text = SpotifyControls.trackText(this@OverlayService)
                artwork.setImageBitmap(SpotifyControls.albumArt(this@OverlayService))
                playPauseButton?.text = if (SpotifyControls.isPlaying(this@OverlayService)) "Ⅱ" else "▶"''', "Spotify artwork refresh")
# import not required: fully qualified ImageView; artwork bitmap helper comes from companion patch.
overlay.write_text(s)

st = storage.read_text()
old = 'class StorageFinder : Module("StorageESP", Category.STORAGE), EspSource {'
if old not in st:
    raise SystemExit("StorageESP category declaration not found; refusing to move the wrong module.")
st = st.replace(old, 'class StorageFinder : Module("StorageESP", Category.RENDER), EspSource {', 1)
storage.write_text(st)
print("Applied: standalone Spotify page, album-art display, and StorageESP moved into Visuals.")
