"""Playback. One session at a time, because the provider account allows one connection.

Live streams are fetched here, over one connection that reconnects by itself, and piped into
FFmpeg, which repackages them as HLS. Video is always copied; audio is converted only when a
browser could not play it. Nothing here logs provider addresses.
"""
import json
import os
import secrets
import shutil
import subprocess
import threading
import time

from . import net
from .gate import Gate, cut

PROBE_BYTES = 3 * 1024 * 1024
IDLE_SECONDS = 90
WEB_AUDIO = {"aac"}
DIRECT_AUDIO = {"aac", "mp3"}


class MediaError(Exception):
    pass


def probe(target, data=None):
    command = ["ffprobe", "-v", "error", "-print_format", "json", "-show_streams", "-show_format"]
    command.append("pipe:0" if data is not None else str(target))
    try:
        result = subprocess.run(command, input=data, capture_output=True, timeout=60)
        info = json.loads(result.stdout or b"{}")
    except (subprocess.TimeoutExpired, json.JSONDecodeError):
        raise MediaError("The stream did not answer in time") from None
    streams = info.get("streams") or []
    video = next((s for s in streams if s.get("codec_type") == "video"
                  and not (s.get("disposition") or {}).get("attached_pic")), None)
    audio = [s for s in streams if s.get("codec_type") == "audio"]
    if not video and not audio:
        raise MediaError("The provider did not send a playable stream")
    fmt = info.get("format") or {}

    def number(value):
        try:
            return float(value)
        except (TypeError, ValueError):
            return 0.0
    return {
        "container": fmt.get("format_name", ""), "duration": number(fmt.get("duration")),
        "start": number(fmt.get("start_time")),
        "video": video and {"codec": video.get("codec_name", ""), "index": video.get("index", 0),
                            "width": video.get("width", 0), "height": video.get("height", 0),
                            "pix_fmt": video.get("pix_fmt", "")},
        "audio": [{"codec": a.get("codec_name", ""), "channels": a.get("channels", 0),
                   "label": " ".join(filter(None, [
                       (a.get("tags") or {}).get("language", "").upper(),
                       (a.get("tags") or {}).get("title", ""),
                       a.get("codec_name", "").upper(),
                       f'{a.get("channels", 0)}ch']))} for a in audio]}


class Session:
    def __init__(self, root, key, live, source, remote):
        self.sid = secrets.token_urlsafe(12)
        self.key, self.live, self.source, self.remote = key, live, source, remote
        self.folder = root / self.sid
        self.folder.mkdir(parents=True, exist_ok=True)
        self.info = None
        self.mode = "hls"
        self.offset = 0.0
        self.process = None
        self.stopped = threading.Event()
        self.touched = time.monotonic()
        self.error = ""
        self.received = 0
        self.reconnects = 0
        self.rate = 0.0
        self.upstream = None
        self.feeder = None
        self.input = source  # what FFmpeg reads: the file, or the gate's loopback address

    def stop(self):
        self.stopped.set()
        upstream, self.upstream = self.upstream, None
        if self.process and self.process.poll() is None:
            self.process.terminate()
            try:
                self.process.wait(timeout=5)
            except subprocess.TimeoutExpired:
                self.process.kill()
        cut(upstream)
        if self.feeder and self.feeder is not threading.current_thread():
            self.feeder.join(timeout=5)
        shutil.rmtree(self.folder, ignore_errors=True)

    def command(self, source, audio_index, start=0.0, network=False):
        video, tracks = self.info["video"], self.info["audio"]
        hevc = bool(video) and video["codec"] == "hevc"
        track = tracks[audio_index] if 0 <= audio_index < len(tracks) else (tracks[0] if tracks else None)
        audio_index = tracks.index(track) if track else 0
        cmd = ["ffmpeg", "-hide_banner", "-nostdin" if source != "pipe:0" else "-y",
               "-loglevel", "error", "-fflags", "+genpts+discardcorrupt"]
        if network:
            cmd += ["-user_agent", net.AGENT, "-rw_timeout", "60000000", "-reconnect", "1",
                    "-reconnect_streamed", "1", "-reconnect_delay_max", "5"]
        if start > 0:
            cmd += ["-ss", f"{start:.3f}"]
        if source == "pipe:0":
            cmd += ["-f", "mpegts"] if self.info["container"] == "mpegts" else []
        cmd += ["-i", str(source)]
        if video:
            cmd += ["-map", f'0:{video["index"]}', "-c:v", "copy"]
            if hevc:
                cmd += ["-tag:v", "hvc1"]
        if track:
            cmd += ["-map", f"0:a:{audio_index}"]
            if track["codec"] in WEB_AUDIO:
                cmd += ["-c:a", "copy"]
            else:
                cmd += ["-c:a", "aac", "-ac", "2", "-b:a", "160k"]
        cmd += ["-sn", "-dn", "-max_muxing_queue_size", "2048"]
        if not self.live:
            cmd += ["-copyts", "-muxdelay", "0"]
        cmd += ["-f", "hls", "-hls_time", "4" if self.live else "6"]
        flags = "temp_file+independent_segments"
        if self.live:
            cmd += ["-hls_list_size", "45", "-hls_delete_threshold", "6"]
            flags += "+delete_segments+omit_endlist"
        else:
            cmd += ["-hls_list_size", "0", "-hls_playlist_type", "event"]
        cmd += ["-hls_flags", flags]
        extension = "ts"
        if hevc:  # browsers only play HEVC from fragmented MP4
            cmd += ["-hls_segment_type", "fmp4", "-hls_fmp4_init_filename", "init.mp4"]
            extension = "m4s"
        cmd += ["-hls_segment_filename", str(self.folder / f"s%06d.{extension}"),
                str(self.folder / "index.m3u8")]
        return cmd

    def playlist_text(self):
        try:
            return (self.folder / "index.m3u8").read_text()
        except OSError:
            return ""

    def segments(self):
        return [l for l in self.playlist_text().splitlines() if l and not l.startswith("#")]

    def ahead(self):
        """Seconds of video produced so far."""
        total = 0.0
        for line in self.playlist_text().splitlines():
            if line.startswith("#EXTINF:"):
                total += float(line[8:].split(",")[0] or 0)
        return total


class Hub:
    def __init__(self, data_dir, max_bytes=25 * 1024 ** 3):
        self.root = data_dir / "streams"
        shutil.rmtree(self.root, ignore_errors=True)
        self.root.mkdir(parents=True, exist_ok=True)
        self.max_bytes = max_bytes
        self.lock = threading.RLock()
        self.session = None
        self.gate = Gate()
        self.on_idle = lambda: None
        threading.Thread(target=self._watch, daemon=True).start()

    def uses_provider(self):
        s = self.session
        return bool(s and s.remote and not s.stopped.is_set())

    def get(self, sid):
        s = self.session
        if s and s.sid == sid and not s.stopped.is_set():
            s.touched = time.monotonic()
            return s
        return None

    def stop(self, sid=None):
        with self.lock:
            if self.session and (sid is None or self.session.sid == sid):
                self.session.stop()
                self.session = None
                self.gate.clear()
        self.on_idle()

    def start(self, key, live, source, remote, start=0.0, audio=0, hevc_ok=True, hold=12,
              before_connect=lambda: None):
        with self.lock:
            if self.session:
                self.session.stop()
                self.gate.clear()
            session = Session(self.root, key, live, source, remote)
            self.session = session
        try:
            if remote:
                before_connect()  # lets a download let go of the provider connection first
            if live and remote and ".m3u8" not in source.lower():
                self._start_live(session, audio, hevc_ok)
            else:
                self._start_file(session, start, audio, hevc_ok)
            if session.mode == "hls":
                self._wait_ready(session, max(2, int(hold / 4)) if live else 2)
        except (MediaError, net.FetchError) as error:
            self.stop(session.sid)
            raise MediaError(str(error)) from None
        except BaseException:
            self.stop(session.sid)
            raise
        return session

    def _check_video(self, info, hevc_ok):
        video = info["video"]
        if not video:
            return
        if video["codec"] == "hevc" and not hevc_ok:
            raise MediaError("This stream is HEVC video, which this browser can't play. "
                             "Safari, or a recent Chrome or Edge, can.")
        if video["codec"] not in ("h264", "hevc"):
            raise MediaError(f'This title uses {video["codec"].upper()} video, which browsers can\'t play. '
                             "Use the TV app for it.")

    def _start_live(self, session, audio, hevc_ok):
        upstream = self.gate.open(session.source, stopped=session.stopped)
        session.upstream = upstream
        head, began = bytearray(), time.monotonic()
        try:
            while len(head) < PROBE_BYTES and time.monotonic() - began < 8:
                chunk = upstream.read1(65536)
                if not chunk:
                    break
                head += chunk
        except OSError:
            pass
        if len(head) < 188 * 20:
            raise MediaError("The channel isn't sending anything right now")
        session.info = probe(None, data=bytes(head))
        self._check_video(session.info, hevc_ok)
        session.process = subprocess.Popen(
            session.command("pipe:0", audio), stdin=subprocess.PIPE,
            stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)
        session.feeder = threading.Thread(target=self._feed, args=(session, bytes(head)), daemon=True)
        session.feeder.start()

    def _feed(self, session, head):
        pipe = session.process.stdin
        failures, window, counted = 0, time.monotonic(), 0
        try:
            pipe.write(head)
            session.received += len(head)
            while not session.stopped.is_set():
                upstream = session.upstream
                chunk = b""
                if upstream:
                    try:
                        chunk = upstream.read1(65536)
                    except (OSError, ValueError, AttributeError):
                        chunk = b""
                if chunk:
                    pipe.write(chunk)
                    session.received += len(chunk)
                    counted += len(chunk)
                    failures = 0
                    now = time.monotonic()
                    if now - window >= 5:
                        session.rate = counted * 8 / (now - window)
                        window, counted = now, 0
                    continue
                # The provider dropped us: reconnect while the player lives off its buffer.
                if upstream:
                    self.gate.release(upstream)
                    try:
                        upstream.close()
                    except OSError:
                        pass
                session.upstream = None
                failures += 1
                if failures > 8:
                    session.error = "The provider stopped sending this channel"
                    break
                if session.stopped.wait(min(0.5 * failures, 4)):
                    break
                try:
                    session.upstream = self.gate.open(session.source, stopped=session.stopped, attempts=3)
                    session.reconnects += 1
                    if session.stopped.is_set():
                        self.gate.release(session.upstream)
                except net.FetchError:
                    session.upstream = None
        except (BrokenPipeError, OSError, ValueError):
            if not session.stopped.is_set():
                session.error = "The stream could not be processed"
        finally:
            try:
                pipe.close()
            except OSError:
                pass

    def _start_file(self, session, start, audio, hevc_ok):
        playlist_input = ".m3u8" in session.source.lower()  # its segment links are relative to it
        if session.remote and not playlist_input:
            session.input = self.gate.register(session.source, session.stopped)
        session.info = probe(session.input)
        self._check_video(session.info, hevc_ok)
        info = session.info
        if not session.remote and "mp4" in info["container"] and audio == 0 \
                and (not info["audio"] or info["audio"][0]["codec"] in DIRECT_AUDIO):
            session.mode = "direct"
            return
        if session.live:
            start = 0
        elif info["duration"]:
            start = max(0.0, min(start, info["duration"] - 5))
        session.offset = start
        position = start + info["start"] if start > 0 else 0
        session.process = subprocess.Popen(
            session.command(session.input, audio, start=position if start > 0 else 0, network=session.remote),
            stdin=subprocess.DEVNULL, stdout=subprocess.DEVNULL, stderr=subprocess.DEVNULL)

    def _wait_ready(self, session, count):
        deadline = time.monotonic() + 45
        while time.monotonic() < deadline and not session.stopped.is_set():
            ready = len(session.segments())
            ended = session.process.poll() is not None
            if ready >= count or (ended and ready):
                if not session.live:
                    self._read_offset(session)
                session.touched = time.monotonic()
                return
            if ended:
                break
            time.sleep(0.2)
        if session.stopped.is_set():
            raise MediaError("Playback was replaced by another request")
        raise MediaError(session.error or "The stream did not start. The channel may be off air, "
                         "or the provider connection may be in use elsewhere.")

    def _read_offset(self, session):
        """With stream copy a seek lands on the keyframe before; read where it really starts."""
        if session.offset <= 0:
            session.offset = 0.0
            return
        first = session.folder / session.segments()[0]
        target = first
        if first.suffix == ".m4s":
            target = session.folder / "probe.mp4"
            target.write_bytes((session.folder / "init.mp4").read_bytes() + first.read_bytes())
        try:
            actual = probe(target)["start"] - session.info["start"]
            if 0 <= actual <= session.offset + 2:
                session.offset = actual
        except MediaError:
            pass

    def stats(self, session):
        info = session.info or {}
        return {"video": info.get("video"), "audio": info.get("audio"), "rate": round(session.rate),
                "received": session.received, "reconnects": session.reconnects,
                "produced": round(session.ahead(), 1), "error": session.error}

    def _watch(self):
        while True:
            time.sleep(5)
            s = self.session
            if not s:
                continue
            if time.monotonic() - s.touched > IDLE_SECONDS:
                self.stop(s.sid)
                continue
            try:
                used = sum(p.stat().st_size for p in s.folder.iterdir())
                if used > self.max_bytes or shutil.disk_usage(self.root).free < 2 * 1024 ** 3:
                    s.error = "Stopped: the server is running low on space for buffering"
                    if s.process:
                        s.process.terminate()
            except OSError:
                pass
