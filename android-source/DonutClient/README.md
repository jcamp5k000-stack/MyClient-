# Donut Client

Android relay client for Minecraft Bedrock. Not affiliated with Mojang or Microsoft. Use at your own risk: servers can ban accounts for modified clients.

## Install
1. Download `donutclient.apk` from the **Releases** page and install it (allow "install unknown apps" for your browser when asked).
2. Open the app. On the key screen tap **Get a key**, finish the short link, copy your 1-day key, paste it, tap **Unlock**.
3. Sign in with Microsoft, start the relay, then join the shown address in Minecraft.

Keys last about a day and only work on the phone they were made for. You can get a new one every 24 hours.

## Tips
- Use Chrome for the key page. Some browsers block the ad link.
- Weak phone? Open the PERF tab, lower the ESP draw rate, and keep snow/RGB effects off.
- Updating: install the new APK over the old one. Your settings are kept.

## For developers
- Pin the Minecraft protocol library in `gradle/libs.versions.toml` (`bedrockProtocol`).
- Debug build: Actions -> "Build APK". Signed release: see `.github/workflows/release.yml`.
- Always run the Actions build before publishing and install the result on a real phone: the author's tooling does not compile every change, so a build can fail or a feature can misbehave until it has been tried.
- Per-version notes are in `docs/changelog/`.


## Texture packs
Bundled packs (Texture packs screen): Flat Lite, Clear Air, Ore Glow, Neon Tools, Pastel Tools, PvP Icons, Candy Cane, and Quick Transfer (tap a slot to move the whole stack). Rebuild them with `python3 tools/gen_packs.py`.

## v7.6 - ChunkFinder, Krypton style
Not compiled by the author: if the build shows red lines, send them over.
- **Bases:** touching flagged chunks (also diagonally) are merged into one `BASE x<chunks>` with a summed score; every chunk of the base gets a plate, the best one gets the label and beam. Setting `cluster`.
- **Unusual blocks:** each loaded chunk's number of different blocks is measured (no block names needed, so it works on numbered-id servers). A chunk far above what is normal on the server gets points. Settings `variety`, `varietyWeight`. It needs about 40 chunks to learn what is normal.
- **Players seen:** chunks where other players were (more if they stood still) get a fading bonus; friends are ignored. Setting `players`.
- Everything from before (storage, activity, mobs, compass, alerts, plate / outline) is unchanged.

## v7.7 - more features
Not compiled by the author: if the build shows red lines, send them over.
- **ChunkFinder commands:** `.chunks` lists the best finds in chat (type, score, distance, coordinates). `.chunkwp [n]` saves the best n (default 3) as waypoints. New setting `autoWaypoint` saves every new BASE / HIGH chunk by itself. Waypoints are drawn while the **Waypoints** module is on (`.wp list`).
- **AntiAfk** (PLAYER tab): after `intervalSec` seconds without touching the controls the server is shown a tiny head turn (mode Look) or a jump (mode Jump). Your screen does not change. Stays quiet while you move and in Freecam.
- **AntiBlindness** (RENDER tab): blindness and darkness are not shown on your screen.

## v8.0
Not compiled by the author: if the build shows red lines, send them over.
- **Ware GUI:** the selected page in the sidebar is now drawn in the accent colour (tinted, outlined, accent icon and text) and its on-count badge uses the accent too. (The Ware layout itself, the "Ware" preset and the toggle toasts were already in v7.x.)
- **AntiBot** (COMBAT): KillAura, TriggerBot and SilentAim ignore anyone who is not in the server's tab list. PlayerList feeds it.
- **NoJumpDelay** (PLAYER): holding jump jumps again the moment you land.

## v8.1 - Ware GUI update (built on the v7.5 app you sent as app-debug.apk)
Not compiled by the author: if the build shows red lines, send them over.
- **Live sidebar:** every category button shows `on/total` (for example `3/12`), updated the moment you flip a switch; the header shows `v8.1 · N on`.
- **Enabled modules** get an accent gradient on the card, so what is on stands out at a glance.
- Everything from v7.6 - v8.0 is in this build: ChunkFinder bases / unusual blocks / players seen, `.chunks` and `.chunkwp`, AntiAfk, AntiBlindness, AntiBot, NoJumpDelay.
- Installing: a build from GitHub Actions is signed with a new debug key each time, so Android will not install it over your current app. Uninstall the old one first (use STYLE / CFG backups to keep your settings).

## v8.2 - Official mode (FPS only)
Not compiled by the author: if the build shows red lines, send them over.
- **Connect Official (FPS options only):** a second start button next to "Start relay". The relay passes your game through untouched and **no cheat module can be switched on** (the Module class refuses it); only the PERF modules plus MuteSounds, HideTitles, NoHurtCam and NoFog are available. The floating menu shows only those.
- **Boost levels** on the Play page (Off / Light / Strong / Extreme): set FpsBoost (particles, rain, far sounds, render-distance cap) and NoHurtCam / HideTitles for you. They apply when you connect or rejoin. Fine tuning stays in the menu under Perf.
- **No key needed for Official:** the key screen has "Continue without a key (Official: FPS options only)". That session is locked to Official mode until a valid key is entered (Remove key, then Unlock).
- Official mode never writes your saved switches, and leaving it re-reads your normal config.


## Releasing (for the maintainer)
1. Make a release key once (`keytool -genkeypair -v -keystore release.jks -alias donut -keyalg RSA -keysize 2048 -validity 10000`) and keep it somewhere safe: **losing it means users can never update**, and it must never be committed.
2. In GitHub: Settings > Secrets and variables > Actions, add `RELEASE_KEYSTORE_BASE64` (`base64 -w0 release.jks`), `RELEASE_STORE_PASSWORD`, `RELEASE_KEY_ALIAS`, `RELEASE_KEY_PASSWORD`.
3. Raise `versionCode` (and `versionName`) in `app/build.gradle.kts`, commit, then Releases > Draft a new release > new tag `v8.9` > Publish. The signed `donutclient.apk` is attached automatically.
4. A release build without those secrets now stops with an explanation instead of being signed with the public debug key.

## Privacy and permissions
- Your Microsoft sign-in session is stored in the app's private folder only (`bedrockSession.json`). Android cloud backup of the app is switched off so it is never copied off the phone.
- Configs, GUI look and the server address are also copied to `/sdcard/jcamptyz` so they survive reinstalling; that needs "All files access". The sign-in session is not copied there.
- Other permissions: floating menu over the game (draw over other apps), notifications, ignore battery optimisation (keeps the relay alive), notification access (only for the Spotify buttons and lyrics), internet.
- This is a sideloaded app. Permissions like "All files access" and battery exemption are not accepted by Google Play as they are.
- If the app crashes, the reason is saved and shown in the Log on the next start.


## v70 - Blade GUI default
- The default GUI now applies the Blade preset: squared dark panels, electric-blue accents, and the category sidebar/module list.
- Existing modules and settings are retained; the one-time theme migration does not overwrite later user selections.
- Auto Buy is not included in this source tree.
