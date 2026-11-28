"""Free subtitle search, intro timestamps and caption auto-sync. Only titles and IMDb ids leave."""
import json
import math
import re
import subprocess
import time
import urllib.parse
from array import array

from . import net

EPISODE = re.compile(r"^S(\d+)\s*E(\d+)", re.I)
YEAR = re.compile(r"[(\[ ]((?:19|20)\d{2})[)\] ]?")
LANGS = {"en": ["eng"], "es": ["spa"], "fr": ["fre", "fra"], "de": ["ger", "deu"], "it": ["ita"],
         "pt": ["por", "pob"], "nl": ["dut", "nld"], "ar": ["ara"], "hi": ["hin"], "pl": ["pol"],
         "sv": ["swe"], "tr": ["tur"], "el": ["ell", "gre"], "zh": ["chi", "zho"], "ja": ["jpn"], "ko": ["kor"]}
CUE_TIME = re.compile(r"(\d+):(\d\d):(\d\d)[,.](\d{1,3})\s*-->\s*(\d+):(\d\d):(\d\d)[,.](\d{1,3})")


def title_info(item):
    raw, season, episode = item["name"], 0, 0
    match = EPISODE.match(item["name"].strip())
    is_episode = item["kind"] == "episode" and bool(match)
    if is_episode:
        season, episode, raw = int(match[1]), int(match[2]), item["grp"]
    year = YEAR.search(raw)
    s = re.sub(r"\[[^\]]*\]|\([^)]*\)", " ", raw)
    s = re.sub(r"^\s*[A-Z]{2,3}\s*[|:\-]\s*", "", s, flags=re.I)
    s = re.sub(r"\b(4k|uhd|fhd|hd|sd|1080p|720p|multi|dubbed)\b", " ", s, flags=re.I)
    return {"title": re.sub(r"\s+", " ", s).strip(), "year": int(year[1]) if year else 0,
            "season": season, "episode": episode, "is_episode": is_episode}


def cached(store, key, ttl, make):
    row = store.one("SELECT value FROM cache WHERE key=? AND expires>?", key, int(time.time()))
    if row:
        return json.loads(row["value"])
    value = make()
    store.run("INSERT OR REPLACE INTO cache VALUES(?,?,?)", key, json.dumps(value), int(time.time()) + ttl)
    return value


def imdb_id(store, info):
    if not info["title"]:
        return ""
    kind = "series" if info["is_episode"] else "movie"

    def look():
        url = (f"https://v3-cinemeta.strem.io/catalog/{kind}/top/search="
               f'{urllib.parse.quote(info["title"], safe="")}.json')
        for meta in net.read_json(url).get("metas") or []:
            ident = str(meta.get("id", ""))
            release = str(meta.get("releaseInfo") or meta.get("year") or "")
            if re.fullmatch(r"tt\d+", ident) and (not info["year"] or release.startswith(str(info["year"]))):
                return ident
        return ""
    return cached(store, f'imdb:{kind}:{info["year"]}:{info["title"].lower()}', 30 * 86400, look)


def search_subtitles(store, item, language):
    info = title_info(item)
    ident = imdb_id(store, info)
    if not ident:
        return []
    path = f'series/{ident}:{info["season"]}:{info["episode"]}' if info["is_episode"] else f"movie/{ident}"

    def look():
        data = net.read_json(f"https://opensubtitles-v3.strem.io/subtitles/{path}.json")
        out = []
        for sub in data.get("subtitles") or []:
            url = str(sub.get("url", ""))
            parts = urllib.parse.urlsplit(url)
            if sub.get("lang") not in LANGS.get(language, []) or parts.scheme != "https" \
                    or not (parts.hostname or "").endswith(".strem.io"):
                continue
            out.append({"url": url, "release": str(sub.get("subtitleFileName") or sub.get("movieReleaseName")
                                                   or f'Subtitle {sub.get("id", "")}')})
            if len(out) == 15:
                break
        return out
    return cached(store, f"subs:{path}:{language}", 86400, look)


def parse_cues(text):
    """SubRip or WebVTT to [(start, end, text)] in seconds."""
    cues = []
    for block in re.split(r"\n\s*\n", text.replace("\r\n", "\n").replace("\r", "\n")):
        lines = block.strip("\n").split("\n")
        for i, line in enumerate(lines):
            m = CUE_TIME.search(line)
            if not m:
                continue
            g = [int(x) for x in (m[1], m[2], m[3], m[5], m[6], m[7])]
            start = g[0] * 3600 + g[1] * 60 + g[2] + int(m[4].ljust(3, "0")) / 1000
            end = g[3] * 3600 + g[4] * 60 + g[5] + int(m[8].ljust(3, "0")) / 1000
            body = re.sub(r"<[^>]*>|\{\\[^}]*\}", "", "\n".join(lines[i + 1:])).strip()
            if body and end > start:
                cues.append((start, end, body))
            break
    return cues


def intro_segments(store, item):
    info = title_info(item)
    ident = imdb_id(store, info)
    if not ident:
        return {}
    query = {"imdb_id": ident}
    query.update({"season": info["season"], "episode": info["episode"]} if info["is_episode"] else {"is_movie": "true"})
    url = "https://api.introdb.app/segments?" + urllib.parse.urlencode(query)

    def look():
        data = net.read_json(url, 500_000)
        out = {}
        for name, source in (("intro", "intro"), ("recap", "recap")):
            part = data.get(source) or {}
            a, b = part.get("start_ms"), part.get("end_ms")
            if a is not None and b is not None and b > a >= 0:
                out[name] = [a / 1000, b / 1000]
        outro = data.get("outro") or data.get("post_credits") or {}
        if (outro.get("start_ms") or 0) > 0:
            out["credits"] = outro["start_ms"] / 1000
        return out
    try:
        return cached(store, "intro:" + url, 7 * 86400, look)
    except net.FetchError:
        return {}


BIN = 0.1


def speech_energy(source, seconds=900):
    """Loudness of the voice band in 100 ms steps, from a local file or playlist."""
    command = ["ffmpeg", "-hide_banner", "-loglevel", "error", "-nostdin", "-protocol_whitelist",
               "file,crypto,data", "-allowed_extensions", "ALL", "-i", str(source), "-t", str(seconds),
               "-vn", "-ac", "1", "-ar", "8000", "-af", "highpass=f=300,lowpass=f=3000", "-f", "s16le", "-"]
    result = subprocess.run(command, capture_output=True, timeout=240)
    samples = array("h")
    samples.frombytes(result.stdout[:len(result.stdout) // 2 * 2])
    step = int(8000 * BIN)
    return [math.sqrt(sum(v * v for v in samples[i:i + step]) / step) / 32768
            for i in range(0, len(samples) - step + 1, step)]


def align(energy, offset, cues):
    """energy[0] is at `offset` seconds into the title. Returns the caption delay that fits best."""
    n = len(energy)
    if n * BIN < 90:
        return {"confident": False, "problem": f"Let it play about {int(90 - n * BIN) + 1} more seconds, then try again."}
    logs = [math.log(v + 1e-4) for v in energy]
    smooth = [sum(logs[max(0, i - 1):i + 2]) / len(logs[max(0, i - 1):i + 2]) for i in range(n)]
    mean = sum(smooth) / n
    spread = math.sqrt(sum((v - mean) ** 2 for v in smooth) / n)
    if spread < 1e-6:
        return {"confident": False, "problem": "The audio is too flat to line up."}
    z = [(v - mean) / spread for v in smooth]
    reach = 400
    first = round(offset / BIN)
    total = n + 2 * reach + 2
    active = [0] * total
    for start, end, _ in cues:
        a = math.floor(start / BIN) - (first - reach)
        b = math.ceil(end / BIN) - (first - reach)
        for i in range(max(0, a), min(total, b)):
            active[i] = 1
    # Running sums let each shift be scored by walking only the on-screen bins.
    prefix = [0]
    for v in active:
        prefix.append(prefix[-1] + v)
    on = [i for i in range(total) if active[i]]
    scores = []
    for delay in range(-reach, reach + 1):
        low, high = reach - delay, reach - delay + n
        count = prefix[high] - prefix[low]
        share = count / n
        variance = share - share * share
        if variance < 1e-9:
            scores.append(-1.0)
            continue
        hit = sum(z[j - low] for j in on if low <= j < high)
        scores.append(hit / n / math.sqrt(variance))
    best = max(range(len(scores)), key=scores.__getitem__)
    second = max((s for k, s in enumerate(scores) if abs(k - best) > 15), default=-1)
    confident = scores[best] > 0.12 and scores[best] > second * 1.25
    return {"confident": confident, "delay": (best - reach) * BIN,
            "problem": "" if confident else "Couldn't find a confident match yet. Try again after more dialogue."}
