# Changelog

## 1.4.1
- If your provider suddenly sends an empty channel list, WiseTV keeps your channels, favorites and hidden groups

## 1.4.0
- Catch-up lists go right up to the show that's on now. Many providers update their list only every few hours; WiseTV now fills in the rest
- Catch-up and live TV are joined: in a show that's still on, jumping ahead as far as live TV switches to the channel
- New LIVE button while watching catch-up: shows how far behind live you are, and goes straight to the channel as it is now

## 1.3.1
- Catch-up: jumping ahead no longer gets stuck loading. If your provider refuses or goes quiet, WiseTV asks again by itself, and tells you if it really can't get that part (tap Play to try again)
- Catch-up: if the connection breaks in the middle of a program, it carries on from there instead of going back to where you last jumped, or closing
- Catch-up: in a program that's still on, jumping ahead stops at the newest part your provider has saved

## 1.3.0
- New: back up and restore (Settings, under Playlists). Saves your playlists, favorites, hidden groups and settings in a file on your phone or in your cloud storage, and puts them back from one. A backup also works in WiseTV on a Fire TV or PC, and the other way around. Add a backup password to save your logins too, locked with it
- New: put your favorite channels in your own order: drag them in Settings > Order of favorites
- Favorites you add, remove or move while a playlist is updating are no longer lost

## 1.2.5
- Live HLS channels no longer repeat or skip a few seconds in timeshift when the connection drops
- "Update now" for a playlist carries on if you leave the screen
- Going back from channel groups now loads the guide for groups you just turned on, the same as Done
- Stream info shows the audio decoder's name (it was always blank)
- Usernames and passwords with characters like / ? # % or spaces now work for playing channels, movies and series
- If a newer update comes out while an older one is waiting to be installed, you get the newer one

## 1.2.4
- Changing channels no longer freezes the screen for a moment
- Timeshift works on channels whose provider leaves out some stream markers (these got stuck loading), and a channel that can't be timeshifted now plays directly
- Timeshift always leaves 500 MB free on the phone: when storage is short, you can rewind less far. It also no longer closes the app when it can't save
- Catch-up: after the first program you play, WiseTV asks your provider for each one once instead of twice. If the provider refuses, it says so instead of saying the program isn't there

## 1.2.3
- The "behind live" label no longer pops up in the corner. How far behind live you are shows on the timeshift bar with the controls. It is now set when you pause or rewind and stays put, instead of flickering

## 1.2.2
- Catch-up: skipping ahead and back now works. Your provider can't jump inside a past program, so WiseTV asks it for the program from the minute you jump to (jumps land on whole minutes)
- Catch-up starts with the same stream settings your provider's live channels need, so it no longer freezes at the start

## 1.2.1
- Fixed: scrolling far down a channel's Catch-up list could close the app (some providers list a program twice)

## 1.2.0
- Pause and rewind live TV (timeshift): the channel you're watching is kept on the phone for the last 30 minutes. Pause, go back or ahead 10 seconds, drag the bar, or tap LIVE to catch up. Change the length or turn it off in Settings → Playback.
- Catch-up: on channels whose provider keeps past programs (marked ↺), "Watch from the start" plays the program on now from its beginning, and "Catch-up" lists the past days' programs to watch. Find both by pressing and holding a channel, or in the player options.
## 1.1.0
- Your playlists, favorites and watch progress are now kept safe through future updates (before, an update that changed how WiseTV stores data could have erased them).
- Movies and shows with DTS, TrueHD or Dolby sound now play with sound on phones that can't decode it themselves. Plex sends those files as they are instead of converting them.
- New Stream info page in the player options: video and audio format, decoders, dropped frames, and switches to try if the picture freezes.
- Search shows channels, the TV guide, movies and series straight away; Plex results follow (and give up after 12 seconds if a server doesn't answer).
- Plex: the next episode now starts with its subtitles, and a show's page updates its checkmarks, watched count and Continue button when you finish an episode.
- The frozen-picture fix no longer kicks in by mistake when a call or another app pauses the sound.
- TV guide: episode numbers show as "S1 E5" instead of the guide's internal codes.
- Playlists with no TV guide link no longer reload every time the app opens.
- New free playlist: Free-TV (worldwide), about 2,200 free-to-air channels. Playlists that list a combined guide and its per-country parts download only the combined one.
- American spellings ("program").

## 1.0.1
- Adding an Xtream playlist is more forgiving: if the address doesn't work as typed, WiseTV also tries it with http/https swapped and without anything after the server name.
- Long server addresses and M3U links now wrap onto several lines, so you can see and edit the whole link, and there's a button to clear the field.
- Clearer messages when the provider's server can't be reached (including the Private DNS setting that can cause it).

## 1.0.0
- First version of WiseTV for Android phones.
- Live TV with a touch TV guide (or a simple channel list), mini player and full-screen player: swipe up or down to change channel.
- Movies and series from your provider, and your Plex libraries, with resume and next-episode autoplay.
- Search across channels, the guide, movies, series and Plex.
- Free channel playlists (Samsung TV Plus, XUMO, Roku Channel, IPTV-org and more) built in.
- Chromecast: cast live TV, movies and Plex to your TV.
- Keeps playing in the background, with controls in the notification and on the lock screen.
- Updates itself from GitHub releases.
