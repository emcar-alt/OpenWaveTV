"""End-to-end check against the mock provider. Run from web/:  python3 tests/e2e.py"""
import json
import os
import re
import shutil
import subprocess
import sys
import time
import urllib.error
import urllib.request
from pathlib import Path

sys.path.insert(0, str(Path(__file__).resolve().parent.parent))

WEB = Path(__file__).resolve().parent.parent
DEV = WEB / ".dev"
BASE, MOCK = "http://127.0.0.1:8791", "http://127.0.0.1:8792"
cookie, failures = "", []


def check(name, ok, detail=""):
    print(("PASS " if ok else "FAIL ") + name + (f"  [{detail}]" if detail else ""))
    if not ok:
        failures.append(name)


def call(path, body=None, headers=None, raw=False, base=BASE):
    global cookie
    h = {"Cookie": cookie, **(headers or {})}
    data = None
    if body is not None:
        data = json.dumps(body).encode()
        h = {"Content-Type": "application/json", "X-OpenWave": "1", **h}
    try:
        with urllib.request.urlopen(urllib.request.Request(base + path, data=data, headers=h), timeout=120) as r:
            if r.headers.get("Set-Cookie"):
                cookie = r.headers["Set-Cookie"].split(";")[0]
            payload = r.read()
            return r.status, payload if raw else json.loads(payload)
    except urllib.error.HTTPError as e:
        payload = e.read()
        return e.code, payload if raw else json.loads(payload or b"{}")


def media_ok(play, seconds=4):
    """Fetches the playlist and a segment, then lets FFmpeg decode them."""
    _, playlist = call(play["url"], raw=True)
    names = [l for l in playlist.decode().splitlines() if l and not l.startswith("#")]
    if not names:
        return False, "no segments"
    folder = DEV / "tmp" / "check"
    shutil.rmtree(folder, ignore_errors=True)
    folder.mkdir(parents=True)
    root = play["url"].rsplit("/", 1)[0]
    blob = b""
    if "init.mp4" in playlist.decode():
        blob += call(root + "/init.mp4", raw=True)[1]
    blob += call(root + "/" + names[0], raw=True)[1]
    (folder / "x").write_bytes(blob)
    out = subprocess.run(["ffprobe", "-v", "error", "-show_entries", "stream=codec_name", "-of", "csv=p=0",
                          str(folder / "x")], capture_output=True, text=True).stdout.split()
    return bool(out), ",".join(out)


def main():
    global cookie
    shutil.rmtree(DEV / "data", ignore_errors=True)
    env = {**os.environ, "DATA_DIR": str(DEV / "data"), "TMPDIR": str(DEV / "tmp"), "PORT": "8791",
           "BIND": "127.0.0.1", "INSECURE_COOKIE": "1", "PYTHONDONTWRITEBYTECODE": "1"}
    log = open(DEV / "server.log", "w")
    mock = subprocess.Popen([sys.executable, str(WEB / "tests/mock_provider.py"), "8792"], env=env)
    server = subprocess.Popen([sys.executable, "-m", "openwave.app"], cwd=WEB, env=env, stdout=log, stderr=log)
    try:
        time.sleep(1.5)
        check("signed-out API is refused", call("/api/home")[0] == 401)
        check("POST without the request header is refused",
              call("/api/login", None) is not None and urllib_post_no_header() == 403)
        check("wrong setup code is refused", call("/api/setup", {"code": "nope", "password": "x" * 12})[0] == 403)
        code = re.search(r"setup code: (\w+)", (DEV / "server.log").read_text())[1]
        check("short password is refused", call("/api/setup", {"code": code, "password": "short"})[0] == 400)
        check("setup works", call("/api/setup", {"code": code, "password": "test-password-123"})[0] == 200)
        check("setup cannot be repeated", call("/api/setup", {"code": code, "password": "test-password-456"})[0] == 409)
        status, r = call("/api/playlists", {"type": "xtream", "source": MOCK, "username": "demo", "password": "bad"})
        check("bad provider login is reported and not saved",
              status == 502 and not call("/api/playlists")[1]["playlists"], r.get("error"))
        status, r = call("/api/playlists", {"type": "xtream", "name": "Mock", "source": MOCK,
                                            "username": "demo", "password": "demo-pass"})
        check("playlist loads", status == 200, str(r.get("playlists", r)))
        pid = r["id"]
        everything = json.dumps([call("/api/home")[1], call("/api/items?kind=live")[1], call("/api/playlists")[1]])
        check("provider login never reaches the browser", "demo-pass" not in everything and "8792" not in everything)
        check("search works", len(call("/api/items?q=tsn")[1]["items"]) == 1)
        movie = f"{pid}:movie:20"

        status, play = call("/api/play", {"key": f"{pid}:live:10", "hold": 8})
        check("live channel starts", status == 200, str(play.get("error", play.get("mode"))))
        if status == 200:
            ok, codecs = media_ok(play)
            check("live segments are H.264 with audio converted to AAC", ok and "h264" in codecs and "aac" in codecs, codecs)
            first = play["sid"]
            for _ in range(4):
                time.sleep(8)
                stats = call("/api/session?sid=" + first)[1]
            check("live survives the provider dropping the connection",
                  stats["reconnects"] >= 1 and not stats["error"] and stats["produced"] > 20,
                  f'reconnects={stats["reconnects"]} produced={stats["produced"]}s')
        status, play = call("/api/play", {"key": f"{pid}:live:12", "hold": 8})
        check("switching to an HEVC channel starts", status == 200, str(play.get("error", "")))
        if status == 200:
            ok, codecs = media_ok(play)
            check("HEVC is served as fragmented MP4", ok and "hevc" in codecs, codecs)
            check("previous session is gone", call("/api/session?sid=" + first)[0] == 410)
        status, r = call("/api/play", {"key": f"{pid}:live:12", "hevc": False})
        check("HEVC-incapable browser gets a clear message", status == 502 and "HEVC" in r["error"])

        status, play = call("/api/play", {"key": movie, "start": 61})
        check("film starts at a seek position", status == 200, str(play.get("error", "")))
        if status == 200:
            check("reported offset is the real keyframe", 55 < play["offset"] <= 61, f'offset={play["offset"]}')
            ok, codecs = media_ok(play)
            check("film MKV with AC-3 becomes H.264/AAC", ok and "aac" in codecs, codecs)
            energy = __import__("openwave.extras").extras.speech_energy(
                next((DEV / "data" / "streams").glob("*/index.m3u8")))
            check("audio can be measured for caption auto-sync", len(energy) > 300, f"{len(energy)} samples")
            call("/api/stop", {"sid": play["sid"]})

        call("/api/progress", {"key": movie, "position": 70, "duration": 180})
        check("watch position is saved", call("/api/home")[1]["continue"][0]["position"] == 70)
        call("/api/progress", {"key": movie, "position": 3, "duration": 180})
        check("a few seconds does not erase it", call("/api/home")[1]["continue"][0]["position"] == 70)

        status, series = call(f"/api/series?key={pid}:series:30")
        check("series has 6 episodes", status == 200 and len(series["episodes"]) == 6)
        e1, e2 = series["episodes"][0]["key"], series["episodes"][1]["key"]
        call("/api/progress", {"key": e1, "position": 178, "duration": 180})
        series = call(f"/api/series?key={pid}:series:30")[1]
        check("finished episode is marked watched", series["episodes"][0]["watched"] and series["last"] == e1)
        check("next episode is found", call("/api/next?key=" + e1)[1]["item"]["key"] == e2)

        call("/api/download", {"key": movie, "action": "add"})
        for _ in range(40):
            d = call("/api/downloads")[1]["items"][0]
            if d["download"] in ("done", "failed"):
                break
            time.sleep(0.5)
        check("download finishes", d["download"] == "done", d.get("error") or str(d["bytes"]))
        status, play = call("/api/play", {"key": movie, "start": 0})
        check("downloaded film plays from the server copy", status == 200 and play["local"], str(play.get("error", "")))
        status, data = call("/api/download-file?key=" + movie, raw=True, headers={"Range": "bytes=0-99"})
        check("file can be saved to a device, with ranges", status == 206 and len(data) == 100)

        for path in ("/..%2fopenwave%2fapp.py", "/../openwave/app.py", f"/stream/{play['sid']}/..%2f..%2fopenwave.db"):
            check("path escape blocked " + path[:24], call(path, raw=True)[0] in (404, 410))
        saved = cookie
        cookie = ""
        check("stream files need a login", call(play["url"], raw=True)[0] == 401)
        cookie = saved
        info = json.loads(urllib.request.urlopen(MOCK + "/stats").read())
        check("never more than one provider stream at once", info["max_active"] == 1,
              f'max={info["max_active"]} refused={info["refused"]}')
        log_text = (DEV / "server.log").read_text()
        check("log holds no provider login", "demo-pass" not in log_text, log_text.strip()[-200:])
        codes = [call("/api/login", {"password": "wrong-password"})[0] for _ in range(9)]
        check("repeated wrong passwords are rate limited", codes[-1] == 429, str(codes))
    finally:
        server.terminate()
        mock.terminate()
    print(f"\n{len(failures)} failure(s)")
    sys.exit(1 if failures else 0)


def urllib_post_no_header():
    try:
        urllib.request.urlopen(urllib.request.Request(BASE + "/api/login", data=b"{}",
                                                      headers={"Content-Type": "application/json"}), timeout=10)
    except urllib.error.HTTPError as e:
        return e.code
    return 200


if __name__ == "__main__":
    main()
