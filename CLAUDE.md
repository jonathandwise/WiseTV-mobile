# WiseTV mobile

Android phone version of WiseTV (Kotlin, Jetpack Compose, Media3/ExoPlayer, Room). The Fire TV app lives in the
private repo `jonathandwise/wisetv` (same data/player code, TV interface) and the Windows app in `jonathandwise/WiseTV-PC`.
Owner: Jonathan. He installs it from GitHub releases; installed copies update themselves from the latest release.

## Building
There is no Android SDK in Claude sessions (Google's Maven is blocked), so every build runs on GitHub Actions:
push to `main`, then `gh run list -R jonathandwise/WiseTV-mobile`. The APK of each build is on the `builds` branch;
emulator screenshots, `report.txt`, `app-log.txt` and `logcat.txt` on `test-results` (`git fetch origin test-results`).

## Releasing an update (every change the user should get)
1. Make the change; push and check the build and emulator test pass.
2. Bump `appVersion` in `app/build.gradle.kts` (semver; patch for fixes, minor for features).
3. Add a `## <version>` section at the top of `CHANGELOG.md`: short, plain-language bullets (shown in the app's update dialog).
4. Commit and push. The workflow publishes release `v<version>` with the APK and `latest.json` once the emulator test
   passes and the build is signed with the permanent key (repo secrets). Never re-use a published version.

To try a change without releasing it, push a branch named `test/...`: it's built and tested the same way.

## Notes
- Backup and restore: `data/BackupFile.kt` is the file format, the same file as in the Fire TV app and a port of Windows'
  `backupfile.js` (keep all three in step); `data/BackupManager.kt` reads and writes this device.
- No recording on mobile (the user chose that for the first version).
- Timeshift: `timeshift/` holds `TsSegmenter`, `TimeshiftBuffer`, `StreamCapture` and `Hls`, the same files as the
  Fire TV app's `rec/` (keep them in step); `TimeshiftSession` keeps the buffer on the phone and `TimeshiftServer`
  serves it to the player as local live HLS.
- Chromecast uses the Default Media Receiver: no custom headers, so Xtream live is cast as `.m3u8`, and Plex is
  asked for a cast-friendly stream (`Plex.playback(item, forCast = true)`).
- Background audio: `PlaybackService` (MediaSessionService) publishes `PlaybackManager.sessionPlayer`; the video track
  is switched off while no picture is on screen (`PlaybackManager.setAppVisible` / `surfaceAttached`).
- Test hooks: `debug.wisetv.plex_tv`, `debug.wisetv.update_url`, `debug.wisetv.fake_stall` system properties (adb only).

## WiseTV is one app on four devices (read this before any change)

Jonathan thinks of WiseTV as **one app in four forms**, each in its own repo:

| Device | Repo | Built with |
|---|---|---|
| Fire TV (remote control) | `jonathandwise/wisetv` (private; releases go to the public `jonathandwise/wisetv-releases`) | Kotlin, Compose for TV, Media3, Room |
| Windows (mouse and keyboard) | `jonathandwise/WiseTV-PC` | Electron, Preact, mpv, node:sqlite |
| Phone (touch) | `jonathandwise/WiseTV-mobile` | Kotlin, Compose, Media3, Room |
| Samsung TV (remote control) | `jonathandwise/WiseTV-Samsung` | Tizen web app: Preact, AVPlay, IndexedDB |

Fire TV and Phone share most of their data, Plex and player code (`data/`, `player/`), file for file;
Windows is a JavaScript port of the same logic (`src/main/`), and Samsung is a port of the Windows one
(`src/engine/`, the same file names).

**For every change Jonathan asks for, in any of the four:**
1. Decide which devices it applies to, and say so in one line before starting ("all four", "Fire TV and
   Phone", "Windows only: mouse handling"). Bug fixes in shared logic (Xtream, M3U, TV guide parsing, Plex,
   search, playback queue, connection limit) go to **all four** unless there's a reason not to.
2. If the other repos aren't open in this session, attach them (`add_repo`) and make the change there too,
   or tell Jonathan which repos still need it. Never leave a shared fix in only one version silently.
3. Respect the differences that are on purpose (listed in `FEATURES.md` with reasons): no recording on the
   phone; Chromecast and background audio only on the phone; Dolby passthrough only on Fire TV; Windows
   plays through mpv, so the Android decoder workarounds don't apply there; no recording or timeshift on Samsung.
4. Update `FEATURES.md` in **all four repos** (it's the same file in each) when a feature or fix lands, or
   when one is deliberately left out of a device.
5. Release each changed app the way its own section of this file says, with a plain-language changelog.

Wording in the apps: American English ("program", "canceled", "favorite").
