# Mady Music Player 🎵

Android music player built for Mady — Murder Drones, fan songs, Hatsune Miku and Kasane Teto in one legendary UI.

## Download
Grab **MadyMusicPlayer.apk** from the [latest release](../../releases/latest) and install it on your phone.
After that, updates arrive **inside the app**: it checks GitHub releases on launch, downloads the new APK and opens the installer for you. Song-catalog updates download in-app too — no new APK needed for new songs.

## Features
- **Catalog (365 tracks):** full Murder Drones OST (105), fan songs (26), 157 Miku songs, 77 Teto songs — tap to open on YouTube, long-press to favorite
- **Your local files:** scans your phone's audio, real player with seek bar, shuffle, repeat (off/all/one), favorites, playback speed, equalizer, sleep timer
- **Hidden folder (Lark-style):** tracks shorter than 30s (configurable 10/30/60) are hidden everywhere and live in the 🙈 Hidden tab
- **Customize:** 5 themes (Uzi Purple, Miku Teal, Teto Pink, N Yellow, Solver Violet) + your own background image
- **Notification pop-out:** heads-up player card with prev / play-pause / next while music plays
- **Recent tab, sorting, queue view, lyrics search, share, background dim control**
- **In-app updates:** catalog OTA + app update check against GitHub releases

## Build
GitHub Actions builds the APK on every push to `main` and publishes it as a release.
Locally: JDK 17 + Android SDK 34 + Gradle 8.9, then `gradle assembleDebug`.

Catalog entries link to YouTube search results; no copyrighted audio is bundled. Local playback plays files already on your device.
