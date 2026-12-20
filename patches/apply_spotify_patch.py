#!/usr/bin/env python3
from pathlib import Path
import sys

root = Path(sys.argv[1])
overlay = root / "app/src/main/kotlin/dev/myclient/app/OverlayService.kt"
manifest = root / "app/src/main/AndroidManifest.xml"

ui = r'''
    /** Spotify media controls live directly underneath the module binds, in the existing client GUI. */
    private fun addSpotifyControls(box: LinearLayout) {
        val card = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(dp(14), dp(12), dp(14), dp(12))
            background = rounded(cardBg, 12)
            layoutParams = LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT)
                .apply { topMargin = dp(14); bottomMargin = dp(8) }
        }
        card.addView(label("SPOTIFY", 12f, accent).apply { typeface = Typeface.DEFAULT_BOLD })
        val track = label("Checking Spotify…", 12f, dim).apply { setPadding(0, dp(6), 0, dp(10)) }
        card.addView(track)

        val controls = LinearLayout(this).apply { orientation = LinearLayout.HORIZONTAL; gravity = Gravity.CENTER_VERTICAL }
        var playPauseButton: TextView? = null
        fun actionButton(caption: String, action: () -> Unit): TextView = label(caption, 18f, UiTheme.textColor).apply {
            gravity = Gravity.CENTER
            background = rounded(UiTheme.withAlpha(accent, 35), 9)
            layoutParams = LinearLayout.LayoutParams(0, dp(40), 1f).apply { marginEnd = dp(6) }
            isClickable = true
            isFocusable = true
            setOnClickListener { action(); track.text = SpotifyControls.trackText(this@OverlayService); playPauseButton?.text = if (SpotifyControls.isPlaying(this@OverlayService)) "Ⅱ" else "▶" }
        }
        controls.addView(actionButton("|◀") { SpotifyControls.previous(this) })
        val playPauseView = actionButton("▶") { SpotifyControls.toggle(this) }
        playPauseButton = playPauseView
        controls.addView(playPauseView)
        controls.addView(actionButton("▶|") { SpotifyControls.next(this) }.apply {
            (layoutParams as LinearLayout.LayoutParams).marginEnd = 0
        })
        card.addView(controls)

        val access = label("Enable Spotify access", 12f, accent).apply {
            gravity = Gravity.CENTER
            setPadding(0, dp(12), 0, dp(2))
            isClickable = true
            isFocusable = true
            setOnClickListener { SpotifyControls.openAccessSettings(this@OverlayService) }
        }
        card.addView(access)

        val refresh = object : Runnable {
            override fun run() {
                if (!card.isAttachedToWindow) return
                track.text = SpotifyControls.trackText(this@OverlayService)
                playPauseButton?.text = if (SpotifyControls.isPlaying(this@OverlayService)) "Ⅱ" else "▶"
                access.visibility = if (SpotifyControls.hasAccess(this@OverlayService)) View.GONE else View.VISIBLE
                card.postDelayed(this, 1800)
            }
        }
        card.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
            override fun onViewAttachedToWindow(v: View) { v.post(refresh) }
            override fun onViewDetachedFromWindow(v: View) { v.removeCallbacks(refresh) }
        })
        box.addView(card)
    }
'''

if not overlay.exists() or not manifest.exists():
    raise SystemExit("Expected Android source files were not found; refusing to patch an unexpected project layout.")

src = overlay.read_text()
if "private fun addSpotifyControls(box: LinearLayout)" not in src:
    marker = "    /** One module: name + description, a favourite star, a chevron for its settings and the on/off switch. */"
    if marker not in src:
        raise SystemExit("Could not find the Binds section insertion point in OverlayService.kt.")
    start = src.find("    private fun buildBinds(box: LinearLayout) {")
    end = src.find(marker, start)
    if start < 0 or end < 0:
        raise SystemExit("Could not safely locate buildBinds() in OverlayService.kt.")
    block = src[start:end]
    close = block.rfind("    }")
    if close < 0:
        raise SystemExit("Could not locate end of buildBinds().")
    if "addSpotifyControls(box)" not in block:
        block = block[:close] + "        addSpotifyControls(box)\n" + block[close:]
    src = src[:start] + block + ui + "\n" + src[end:]
    overlay.write_text(src)

xml = manifest.read_text()
if 'android:name=".SpotifyNotificationListener"' not in xml:
    service = '''        <service
            android:name=".SpotifyNotificationListener"
            android:label="Donut Client Spotify controls"
            android:permission="android.permission.BIND_NOTIFICATION_LISTENER_SERVICE"
            android:exported="true">
            <intent-filter>
                <action android:name="android.service.notification.NotificationListenerService" />
            </intent-filter>
        </service>
'''
    if "</application>" not in xml:
        raise SystemExit("Could not find application closing tag in AndroidManifest.xml.")
    xml = xml.replace("</application>", service + "    </application>", 1)
    manifest.write_text(xml)

print("Spotify controls patch applied.")
