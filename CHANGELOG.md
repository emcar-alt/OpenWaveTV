# Changelog

Only the source of the latest version is in this repository. Entries for earlier
versions are summaries; their exact source was not kept.

## 0.4.3

- Movies and Series use the same two columns as Live TV: categories on the left, posters on the right. OK shows a category; Left from the first poster column returns to it.

## 0.4.2

- Live TV shows categories in a column on the left and channels on the right. OK on a category shows its channels; scrolling the categories changes nothing. Right enters the channels; Left returns to the category.

## 0.4.1
- Sports "Which channel has it": the fixtures feed mostly lists US broadcasters, so channels like TSN were never searched. Networks that often carry each league (TSN, DAZN, Sky Sports NFL, NFL Network and more) are now listed after the confirmed matches, labelled "May carry it". One entry per channel in its best quality, up to 6 per network.
- Result rows in that window are no longer cut off when selected.

## 0.4.0
- Series have their own screen: seasons on the left, that season's episodes on the right, with a Continue / Next up button at the top.
- Watch history for every film and episode (not just the latest 20): watched ticks, time left with a progress bar, watched count per season. An episode counts as watched past 93 percent. Hold OK on an episode to download it, mark it watched or not watched, mark all earlier episodes watched, or reset the season.
- Leaving the "Resume or start over" prompt no longer erases your saved place.
- Very long series no longer pass every episode to the player (only those around the one chosen).
- Hold OK works on the Home screen rows; downloadable titles show their options there too.
- Downloads rows are no longer cut off when selected.
- Not yet tested on a device.

## 0.3.0
- Downloads: save films and episodes to the device and watch them without the network. Hold OK on a film (or an episode in the episode list), or use More > Download for later in the player. New Downloads tab with progress, pause, resume and delete.
- One download at a time. It pauses while the app streams (many providers allow one connection), resumes partial files when the provider allows it, keeps 1 GB of storage free, and stores no playlist password in the download list.
- Not yet tested on a device.

## 0.2.5
- More > Live format: switch live channels between standard TS and HLS. If the provider refuses HLS the app switches back to TS by itself. (The test account only served TS.)
- Tested against the real provider on the emulator: delivery of a 1080p HEVC live channel dropped to about 0.7 Mbps after ~110 s with 0.0 s buffered, which is a provider/connection starvation, not a player fault. Stream info records the numbers.

## 0.2.4
- More > Stream info: video size and codec, audio, network speed estimate, buffered seconds, stalls this session and dropped frames, so buffering reports come with numbers.
- Tested on the emulator with a fake live MPEG-TS channel that is starved for 3.5 s: with the 6 s start buffer from 0.2.3 playback rode through with zero stalls.
- Note: custom TS parsing flags were tried and removed because they froze live video.

## 0.2.3
- Search: the keyboard no longer opens by itself. Press OK on the search box to type, Search/Enter (or Back) closes it and moves on to the results.
- Player: playback now starts after 6 s of buffer and re-buffers to 10 s (was 3 s and 5 s), to ride out stalls on live streams.

## 0.2.2
- Free subtitles with no account: "Find subtitles" now searches the public OpenSubtitles mirror that Stremio and a4kSubtitles use, by IMDb id, with plain UTF-8 files. Your own OpenSubtitles account is optional and adds its results to the same list. (Podnapisi, the other login-free a4k source, does not resolve at the moment, so it was not added.)
- Subtitle title matching only accepts an exact year match, so a wrong film is never picked.
- Fixed a crash that stopped playback on streams with decoded PCM audio (caption audio listener).
- Fixed D-pad focus escaping from a side panel onto the controls behind it.
- Lighter: posters and logos are cached on disk (120 MB cap), release builds are shrunk (APK about 2.8 MB instead of 9.4 MB), idle player timer slowed, pause card hidden while a menu is open.
- "Event channels can take up to a minute" now shows only on live channels.

## 0.2.1
- Downloaded subtitles are now drawn by the app, so they can be shifted instantly in either direction. Captions panel: "Caption delay" with earlier/later steps of 0.1, 0.5 and 1 second plus reset, remembered per title.
- "Auto-sync captions": listens to the dialogue already played (at least 90 seconds), compares speech with caption times over a +/- 40 second range, and applies the delay that fits best, with a confidence check. Needs downloaded subtitles and PCM audio (not surround passthrough).
- Badges are hidden while scrubbing, the control row sits higher for TV overscan, and duplicate caption or audio tracks are numbered.

## 0.2.0
- New player. Idle shows only the video. Any D-pad press or OK slides up a bottom overlay (title, badges such as 4K, HDR, Dolby and CC, scrub bar with time and time left, and a control row: play/pause, previous, next, captions, audio, speed, quality, more) that hides after 4.5 seconds, and stays while paused, scrubbing or in a menu.
- Remote scrubbing: Left/Right seek 10 seconds, holding speeds up through 10s, 30s, 1 min and 5 min steps with an x2, x4, x8 badge. A floating timestamp rides above the playhead. OK or Play commits, Back cancels. Up/Down snap between chapters (recap, intro, episode and credits markers from IntroDB). Played, buffered and remaining are drawn in separate layers.
- Overlay hidden: Left/Right quick-seek 10 seconds with a toast, Up focuses the scrub bar, Down the controls, Play/Pause toggles at once, Back hides the overlay or exits.
- Menus are side panels (about 30% of the screen) for captions, audio, speed, quality and caption size, with a check on the current choice.
- Skip Recap, Skip Intro and Skip credits pills take focus when they appear, fade after 8 seconds, and OK now works on them (the old controls swallowed the OK key).
- Next-episode card with a countdown ring in the last 20 seconds, Play now and Cancel; episodes advance automatically.
- Resume or Start over prompt when a saved position exists. Pause for five seconds shows an info card.
- Android media session (hardware media keys and Assistant pause, resume and seek), picture-in-picture, and Continue watching on the Google TV home screen (best effort).

## 0.1.9
- Player: the title banner and the progress bar now hide together after a few seconds, and reappear on a key press.
- Player: after 10 seconds of buffering the screen says "Starting stream · event channels can take up to a minute", because live event streams from this provider start slowly.
- Which channel has it: a channel counts as the match only if its name mentions both teams, and channels whose name mentions a team rank first, then guide matches, then the competition's own event channels (for example the UEFA channels for the Champions League), then the broadcaster. Live channel names are refreshed before matching, because providers rename event channels when a match starts.

## 0.1.8
- Confirmed live TV plays on the onn box. Event channels (UEFA, NHL, NFL, beIN MAX 4K and similar) are refused with HTTP 407 by this provider when no event is on, so the error screen now says "This channel isn't available right now. Event channels only work while an event is on."

## 0.1.7
- The player error screen is one short line ("Can't play this stream right now. Press OK to retry.") instead of a long explanation, and no longer queries the account.

## 0.1.6
- When a stream is refused, the player asks the account about its status and connection count and explains the likely cause: connection limit reached, account not active, or live TV refused while the account is fine.

## 0.1.5
- Player shows the server's real answer instead of an endless "Reconnecting": a refused stream (for example HTTP 407) now says so, after trying the HLS version of the channel once.
- Back leaves the player immediately from the buffering and error screens; OK retries.
- Live channels no longer show fast-forward, rewind, previous and next buttons.
- Networking in the player now uses OkHttp.

## 0.1.4
- Opening a live channel (for example beIN 4K) no longer freezes and crashes the app on slower boxes. The player used to load the whole channel database on the main thread; it now opens immediately and loads the channel up/down list in the background.

## 0.1.3
- Holding the D-pad in Movies and Series no longer lags or drops focus: tiles are built once and reused, the item itself holds focus, and poster loading skips images that scrolled away, loads newest first and decodes smaller images.

## 0.1.2
- Movies and Series grid scrolls with the D-pad (RecyclerView grid).
- Removed the grey box behind the focused tile title.
- TV-safe margins on every screen (about 5% of the screen), so edges are not cropped by overscan.
- Flat illustrated loading screen; the catalogue now loads in the background so the app opens instantly.
- Flat illustrated hero backdrops on Home and Sports.

## 0.1.1
- Apple TV style: top tab bar with clock, full-bleed hero, large rounded tiles with a lift and white focus ring, glass buttons.
- Round channel logos on plain discs, with initials when a channel has no logo.
- Full-screen buffering view in the player.

## 0.1.0
- Xtream Codes and M3U playlists, XMLTV guide, favourites, recently watched.
- Search grouped by TV channels, Movies and Series.
- Sports page: For you, Scores and Channels, with "Which channel has it" matching.
- OpenSubtitles (own account and API key) and IntroDB skip intro and credits in the player.
