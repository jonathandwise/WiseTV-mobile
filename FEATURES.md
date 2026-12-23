# WiseTV features on each device

WiseTV is one app in four forms: **Fire TV** (`jonathandwise/wisetv`, remote control), **Windows**
(`jonathandwise/WiseTV-PC`, mouse and keyboard), **Phone** (`jonathandwise/WiseTV-mobile`, touch) and **Samsung**
TVs (`jonathandwise/WiseTV-Samsung`, remote control).
This file is identical in all four repos. Update it in all four whenever a feature or fix lands.

✓ = has it · — = missing (could be added) · n/a = doesn't apply, or left out on purpose (reason in the note)

Last full audit: 2026-12-08 (Fire TV build 1.0.34, Windows 1.3.0, Phone 1.1.0). Network-folder recording added 2026-12-10 (Fire TV 1.0.35, Windows 1.4.0). Timeshift and catch-up added 2026-12-11 (Fire TV 1.0.38, Windows 1.5.0–1.5.1, Phone 1.2.0). Fixes from an outside code review 2026-12-18 (Fire TV 1.0.43–1.0.44, Windows 1.5.5–1.5.6, Phone 1.2.4–1.2.5). Backup and restore, order of favorites and pausing a series rule added 2026-12-18 (Fire TV 1.0.49, Windows 1.6.0, Phone 1.3.0). Catch-up jumps that got stuck loading fixed 2026-12-18 (Fire TV 1.0.52, Windows 1.6.1, Phone 1.3.1). Fuller catch-up lists and catch-up joined to live TV added 2026-12-18 (Fire TV 1.0.54, Windows 1.7.0, Phone 1.4.0). Fixes from the audit of 2026-12-21 (favorites kept through an empty answer, upcoming recordings kept up to date, size of the Windows timeshift file) added 2026-12-21 (Fire TV 1.0.57, Windows 1.7.1, Phone 1.4.1). Samsung added 2026-12-22 (1.0.0), tested against a pretend TV; not yet on a real one.

## Playlists

| Feature | Fire TV | Windows | Phone | Samsung | Notes |
|---|---|---|---|---|---|
| Xtream Codes login and M3U links | ✓ | ✓ | ✓ | ✓ |  |
| Forgiving Xtream address (tries http/https swapped and the bare server name), clear "can't reach" messages | ✓ | ✓ | ✓ | ✓ | Message wording differs per device (Fire TV / PC network tips, phone Private DNS tip) |
| Add a playlist from a phone (address + QR code on screen) | ✓ | n/a | n/a | ✓ | Typing on a TV is the problem it solves. Samsung: a small helper in the package (`tizen/service.js`) passes requests on to the app |
| Free channel playlists (14, incl. Free-TV) | ✓ | ✓ | ✓ | ✓ | Same list in `Presets.kt` / `presets.js` |
| Switch between playlists | ✓ | ✓ | ✓ | ✓ |  |
| Switching playlists stops the old playlist's channel | ✓ | — | — | ✓ | Decided 2026-12-08: leave Windows and Phone as they are for now. Samsung: like Fire TV |
| Back up and restore: playlists, favorites, hidden groups and channels, series rules and settings in one file, the same format on all of them, so a file from one restores on another | ✓ | ✓ | ✓ | ✓ | Settings > Playlists, and "Restore a backup" on the welcome screen. Fire TV: a web page for a phone or computer, protected by a PIN shown on the TV, only while that screen is open. Windows and Phone: a file dialog. Logins are only in the file when a backup password is set, and then locked with it. Not included: recordings, the Plex sign-in, watch progress. `BackupFile.kt` (shared by Fire TV and Phone) / `backupfile.js`. Samsung: like Fire TV; it has no series rules, so it leaves them out |
| Connection limit: says when another app or device is using the provider's connection | ✓ | ✓ | ✓ | ✓ |  |

## TV guide

| Feature | Fire TV | Windows | Phone | Samsung | Notes |
|---|---|---|---|---|---|
| TV guide with live preview | ✓ | ✓ | ✓ | ✓ | Phone also has a simple channel list |
| Episode numbers readable ("S1 E5", not dd_progid codes) | ✓ | ✓ | ✓ | ✓ |  |
| Playlists with no guide link don't reload on every start | ✓ | ✓ | ✓ | ✓ |  |
| Only the combined epgshare01 guide is downloaded when a playlist lists its parts too | ✓ | ✓ | ✓ | ✓ |  |
| "Find a group" box over long group lists | n/a | ✓ | — | n/a | Awkward with a remote. Phone: decided 2026-12-08, not now |
| Favorites | ✓ | ✓ | ✓ | ✓ |  |
| Put favorites in your own order | ✓ | ✓ | ✓ | ✓ | Settings > Order of favorites, or a favorite's own menu. Fire TV: OK picks a channel up, Up/Down move it. Windows: drag, or Enter and the arrows. Phone: drag by the handle. Samsung: like Fire TV |
| Favorites and hidden channels changed while a playlist is updating are kept | ✓ | ✓ | ✓ | ✓ |  |
| A provider that suddenly sends no channels, or no group names, doesn't erase channels, favorites or hidden groups | ✓ | ✓ | ✓ | ✓ | The ones from before stay until it sends some again (`ChannelListBuilder.lostEverything`). A single channel the provider drops does go away |

## Recording

| Feature | Fire TV | Windows | Phone | Samsung | Notes |
|---|---|---|---|---|---|
| Record programs, timed recordings, series rules | ✓ | ✓ | n/a | n/a | No recording on the phone (Jonathan's choice for the first version). Samsung: the TV gives an app little storage and stops it in the background (Jonathan's choice, 2026-12-22) |
| Pause a series rule: its upcoming recordings come off the schedule until it's resumed | ✓ | ✓ | n/a | n/a | Recordings > Series rules. Rules restored from another kind of device start paused, so two devices don't record the same shows over one connection. A phone leaves rules out |
| Upcoming recordings follow the guide, their rule and their channel: a program that moved, new Start early / End late minutes, a new login | ✓ | ✓ | n/a | n/a | `Airings.kt` / `airings.js`. A program without episode details is followed up to 3 hours, the same episode up to 24. If the guide doesn't have it anymore, the recording stays as it was |
| A series rule records the channel it was made on when several share a guide (SD, HD, 4K) | ✓ | ✓ | n/a | n/a | If that channel is gone, the first one with the same guide |
| Watch the channel being recorded through the recorder | ✓ | ✓ | n/a | n/a |  |
| Record to a network folder (Windows file sharing, e.g. the Plex server) | ✓ | ✓ | n/a | n/a | Fire TV: Settings > Recording > Network folder (built-in SMB client). Windows: choose a \\\\server\\share folder as the recordings folder |
| Plex-style names (Show/Season 01/Show - S01E05 - Title, or Show - date), temporary .partial name until finished | ✓ | ✓ | n/a | n/a | Same naming rules in `PlexNames.kt` / `plexnames.js` (keep them in step). Fire TV: on by default for the network folder; Windows: off by default |
| Network folder away when a recording starts: records locally instead, with a note | ✓ | ✓ | n/a | n/a |  |
| HLS streams keep their place through dropped connections (nothing repeated or skipped that the provider still has); a stream that has ended isn't recorded over and over | ✓ | ✓ | ✓ | n/a | Phone: timeshift only. `StreamCapture.kt` (shared by Fire TV and Phone) / `recorder.js` |
| Network folder drops out during a recording: nothing lost | ✓ | ✓ | n/a | n/a | Fire TV buffers, spools to the Fire Stick and copies across later. If WiseTV is also killed during the outage, up to 24 MB held in memory is lost and the recording carries on after a short gap. Windows continues the recording in Videos\\WiseTV (two files) |

## Playing video

| Feature | Fire TV | Windows | Phone | Samsung | Notes |
|---|---|---|---|---|---|
| Frozen-picture detection, tries other decoding automatically (only while actually playing) | ✓ | n/a | ✓ | ✓ | Windows plays through mpv, which doesn't have this problem. Samsung: a live picture that stands still is connected again; the TV's player has no other decoding to try |
| Software video decoder when the hardware decoder keeps failing | ✓ | n/a | ✓ | n/a | mpv. Samsung: only the TV's own player |
| FFmpeg audio decoders (DTS, TrueHD, AC3/E-AC3 the device can't decode) | ✓ | n/a | ✓ | n/a | mpv decodes everything. Samsung: no DTS or TrueHD on Samsung TVs. Plex converts those; a provider's movie with only DTS has no sound |
| Stream info page (codecs, decoders, dropped frames, picture-fix switches) | ✓ | ✓ | ✓ | ✓ | Picture-fix switches: Fire TV and Phone only |
| Dolby passthrough setting | ✓ | n/a | n/a | n/a | For TVs/soundbars. Samsung: the TV's own sound settings do this |
| Skip in movies and episodes | ✓ | ✓ | ✓ | ✓ | Fire TV: Left/Right (hold to speed up). Windows: ±10 s / ±30 s buttons, Shift+arrows. Phone: ±10 s buttons, double-tap. Samsung: like Fire TV |
| Next-episode autoplay, through the normal play path (recording-in-use message) | ✓ | ✓ | ✓ | ✓ | Phone has no recording, so only the Plex part applies |
| Plex next episode looked up afresh (subtitles, current server address) | ✓ | ✓ | ✓ | ✓ | Phone: when casting, CastManager does it |
| Chromecast | n/a | n/a | ✓ | n/a |  |
| Background audio | n/a | n/a | ✓ | n/a |  |
| Timeshift: pause and rewind live TV (30 min by default, Settings > Playback) | ✓ | ✓ | ✓ | n/a | Where it's kept: Fire TV in the network folder (hidden `.wisetv-timeshift` folder), up to 10 min on the Fire Stick if it isn't set up or can't be reached; Windows on the PC's disk (mpv's disk cache); Phone on the phone. Fire TV and Phone share `TsSegmenter`/`TimeshiftBuffer`/`StreamCapture` (Fire TV `rec/`, Phone `timeshift/`). MPEG-TS streams only on Fire TV and Phone (others play directly, and so does a stream nothing playable can be cut from within 9 seconds). On Fire TV and Phone it leaves 500 MB free on the device (more than recordings do, so it gives way to them): short of that, it keeps as much as fits. Samsung: the TV's player doesn't keep live TV (Jonathan's choice, 2026-12-22). Pause works; Play goes back to live |
| The timeshift file can't fill the disk | n/a | ✓ | n/a | n/a | mpv only ever adds to its file. At 8 GB (about 3.5 hours at 5 Mbps) the channel is started again, only while at live; with under 2 GB free, new video is kept in memory instead (`timeshiftdisk.js`). Fire TV and Phone delete old pieces as they go |
| Catch-up (Xtream archive): "Watch from the start", list of past programs, ↺ on channels | ✓ | ✓ | ✓ | ✓ | Start time in the provider's own time zone (from its listings). Menus list catch-up after the recording entries. Most providers send catch-up as a stream that can't be jumped in, so a jump asks for the program from a later whole minute (Windows seeks exactly within what mpv already holds). Streams that can be jumped in are, exactly, until that gets stuck once: from then on (until the app closes) that playlist's are asked for by the minute too. Catch-up starts with the playlist's learned live stream fix. A test request finds the provider's address style once per playlist and start of the app; after that the program is asked for directly |
| Catch-up list up to the program on now, also when the provider's own list is hours behind | ✓ | ✓ | ✓ | ✓ | Providers save without a break but many mark programs as saved only every few hours. Newer ones come from the provider's list without the mark, else from the TV guide (`CatchUp.offered` / `catchup.offered`). Channels with catch-up keep the last 12 hours of the guide for this |
| From catch-up to live TV: jumping ahead as far as live in a program that's still on switches to the channel, and so does reaching the end of what's saved. "Live TV" goes there any time | ✓ | ✓ | ✓ | ✓ | Live TV: Fire TV in the ≡ menu, Windows a button or End, Phone a LIVE button. Fire TV and Windows mark live on the bar. Within 30 seconds of live counts as live. Samsung: like Fire TV |
| Catch-up that gets stuck loading, is refused or is cut off mid-show: asked for again from the same minute (after 10 s of nothing, then 15 and 25), then a message; Play/OK tries again | ✓ | ✓ | ✓ | ✓ | Forward stops at the program's last minute (in a program still on, at the last minute the provider has saved, then goes live). `CatchUp.jumpMinute` (Fire TV and Phone) and `catchup.js` (Windows) are the same rule. A stream that ends more than 5 minutes before the program does (or than what's saved of one still on) is asked for again too, once per spot |
| The progress bar of a show goes away once it plays again, however long a jump took to load | ✓ | ✓ | ✓ | ✓ | Was stuck on screen on Fire TV only |
| Catch-up while a recording uses the connection: the recording-in-use message, without stopping the picture or asking the provider | ✓ | ✓ | n/a | n/a | No recording on the phone |

## Screens

| Feature | Fire TV | Windows | Phone | Samsung | Notes |
|---|---|---|---|---|---|
| Leaving the channel groups screen any way (Back, Esc) loads the guide for groups just turned on, like Done | ✓ | ✓ | ✓ | ✓ |  |
| "Update now" carries on after leaving the Playlists screen | ✓ | ✓ | ✓ | ✓ |  |
| Coming back to a screen puts the highlight on the row it was on | ✓ | n/a | n/a | ✓ | Settings, Recordings, Catch-up list, Plex shows, Movies/Series, Search. Remote only |
| Screen stays awake only while something plays | ✓ | ✓ | ✓ | ✓ | Fire TV: also while live TV is paused, for as long as timeshift keeps it (asleep, the TV stops WiseTV and the buffer is gone). Windows: mpv does this by itself |

## Movies, series, search and Plex

| Feature | Fire TV | Windows | Phone | Samsung | Notes |
|---|---|---|---|---|---|
| Provider movies and series with resume | ✓ | ✓ | ✓ | ✓ |  |
| Plex libraries mixed into Movies/Series, every server on the account | ✓ | ✓ | ✓ | ✓ |  |
| Plex plays Dolby/DTS files directly instead of converting | ✓ | ✓ | ✓ | ✓ | Phone: not when casting (the Chromecast receiver can't). Samsung: Dolby directly; DTS and TrueHD are converted by the Plex server, and so is a file the TV turns out not to play |
| Plex show page updates after an episode is finished | ✓ | ✓ | ✓ | ✓ | Windows reloads the page when you come back to it. Samsung: when you come back to it |
| Search: device results at once, Plex after (12 s limit) | ✓ | ✓ | ✓ | ✓ | Samsung: channels and titles first, then the TV guide, then Plex |
| Recent searches | ✓ | ✓ | ✓ | ✓ |  |
| Channel options and favorites from search results | ✓ | ✓ | ✓ | ✓ |  |

## Updates, data and wording

| Feature | Fire TV | Windows | Phone | Samsung | Notes |
|---|---|---|---|---|---|
| Updates itself from GitHub | ✓ | ✓ | ✓ | ✓ | Fire TV: `wisetv-releases`. Windows / Phone: their own repo's releases. A newer version replaces one that's downloaded but not installed yet. Samsung: its own repo's releases; the app's code only (`wisetv-app.json`), started by `tizen/boot.js`, which goes back if it fails. A change to the package itself has to be installed again |
| Updates never erase playlists, favorites or progress | ✓ | ✓ | ✓ | ✓ | Android: Room schema committed, no destructive fallback. Windows: tables are only ever added to (`CREATE TABLE IF NOT EXISTS`). Samsung: the stored lists are only ever added to |
| American English ("program", "canceled") | ✓ | ✓ | ✓ | ✓ |  |
