<p align="center"><img src="docs/images/banner.jpg" alt="OpenWave TV" width="100%"></p>

<p align="center">
  <a href="../../releases/latest"><b>Download the APK</b></a> ·
  <a href="CHANGELOG.md">Changelog</a> ·
  <a href="web/">Web version</a> ·
  <a href="LICENSE">MIT license</a>
</p>

# OpenWave TV

An independent, open-source IPTV player for Android TV and Google TV, with an optional web version
you can host yourself. It ships with **no channels, playlists or subscriptions**: you add your own
M3U or Xtream playlist, and you're responsible for having the right to watch what's in it.

## Screenshots

*All channels, titles and artwork shown here are made up for the screenshots. Nothing is included with the app.*

| Live TV | Movies |
|---|---|
| <img src="docs/images/live-tv.jpg" alt="Live TV with categories on the left and channels on the right"> | <img src="docs/images/movies.jpg" alt="Movies with categories on the left and posters on the right"> |

| Series | Seasons and episodes |
|---|---|
| <img src="docs/images/series.jpg" alt="Series browsing"> | <img src="docs/images/series-episodes.jpg" alt="A series with seasons, episodes and watch status"> |

<p align="center"><img src="docs/images/home.jpg" alt="Home screen" width="80%"></p>

## Download

Get the APK from [Releases](../../releases/latest) and sideload it (Android 6.0 or newer).
It is signed with a development key, not a store key.

## Features

- Remote-friendly home, sports, guide and search screens.
- Live TV, Movies and Series with categories on the left and titles on the right.
- M3U (URL or file) and Xtream playlists. Credentials are stored encrypted with Android Keystore.
- Series screen with seasons, watch history and resume.
- Downloads for films and episodes.
- Player with captions (free subtitle search, delay and auto-sync), skip intro and credits, next
  episode, audio, speed and quality menus, and stream information.
- "Which channel has it": matches sports fixtures to channels in your playlist.

No account details or keys are built into the app.

## Online services

Optional features call public third-party services: ESPN's scoreboard feed (sports),
Cinemeta and an OpenSubtitles mirror from strem.io (title lookup and subtitles), IntroDB
(skip markers), and OpenSubtitles.com if you add your own account. These receive the title or
subtitle being looked up. Artwork is loaded from the addresses in your playlist.

## Build

JDK 17, Android SDK platform 36 and Gradle 8.13:

    gradle :app:assembleRelease

The APK is written to `app/build/outputs/apk/release/`.

## Also in this repository

- [`web/`](web/): the same idea as a website in one Docker container.
- [`boxscreen/`](boxscreen/) and [`tools/`](tools/): helpers for adjusting an Android TV box's
  screen size and typing into it from a computer. These are experimental.

## Limits

A player can't prevent buffering when the provider stalls. Recording, multiview and account sync
are not implemented. Testing has been limited; see the [changelog](CHANGELOG.md).

## License

[MIT](LICENSE)
