# OpenWave TV for the web

The TV app's features as a website, running in one Docker container. The playlist, watch history,
favorites, artwork, subtitles, guide and downloads are all kept in the `openwave-data` volume.

## Start, stop, remove

In this folder:

    ./openwave.sh start    # build and run it (and publish it, if configured)
    ./openwave.sh stop     # stop it; data is kept
    ./openwave.sh status
    ./openwave.sh code     # first-time setup code
    ./openwave.sh remove   # asks first, then deletes the container, image and data

Open the site, enter the setup code, choose a password, then add your playlist under Settings.

The port is bound to the machine itself (127.0.0.1:8098). Sign-in cookies need HTTPS, so put it
behind an HTTPS reverse proxy. The script can manage a Caddy container for you if you create
`openwave.env` beside it (it uses the DuckDNS DNS challenge, so your Caddy needs that module and
`DUCKDNS_API_TOKEN`):

    SITE=openwave.example.duckdns.org
    CADDYFILE=/path/to/Caddyfile
    CADDY_CONTAINER=caddy
    PUBLIC_PORT=443

## How playback works

* Your provider allows one connection, so only one stream plays at a time. Starting playback on
  another device takes over, and downloads wait while something is streaming from the provider.
* Video is never re-encoded. FFmpeg repackages it for browsers and converts only the audio when
  needed. MPEG-2 and other older video formats won't play in a browser.
* HEVC needs Safari, or a recent Chrome or Edge with hardware support.

## Forgot the password

    docker compose exec openwave python3 -c "from openwave.store import Store; s=Store('/data'); s.run(\"DELETE FROM settings WHERE key IN ('password','salt','setup_code')\"); s.run('DELETE FROM sessions')"
    docker compose restart openwave && docker compose logs --tail 3 openwave

## Test

Generate the three test videos into `.dev/media` (see `tests/mock_provider.py`), then run
`python3 tests/e2e.py`. Needs Python 3.12+ and FFmpeg.
