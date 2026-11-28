"""Fixtures from ESPN's public scoreboard, and "which of my channels has it" (port of the TV app)."""
import re
import threading
import time
import unicodedata
from datetime import datetime, timezone

from . import net

LEAGUES = [
    ("soccer", "eng.1", "Premier League"), ("soccer", "uefa.champions", "Champions League"),
    ("soccer", "esp.1", "La Liga"), ("soccer", "ger.1", "Bundesliga"), ("basketball", "nba", "NBA"),
    ("football", "nfl", "NFL"), ("hockey", "nhl", "NHL"), ("baseball", "mlb", "MLB")]

NETWORKS = {
    "NFL": ["tsn", "dazn", "sky sports nfl", "nfl network", "nfl redzone", "nfl red zone"],
    "NBA": ["tsn", "sportsnet", "nba tv"],
    "NHL": ["tsn", "sportsnet", "nhl network", "rds", "tva sports"],
    "MLB": ["sportsnet", "tsn", "mlb network"],
    "Premier League": ["sky sports premier league", "sky sports main event", "tnt sports",
                       "usa network", "fubo sports", "supersport premier league"],
    "Champions League": ["tnt sports", "bein sports", "dazn", "paramount", "supersport football"],
    "La Liga": ["bein sports", "premier sports", "laliga tv", "dazn"],
    "Bundesliga": ["sky sport bundesliga", "sky sports football", "dazn"]}
LEAGUE_KEYS = {
    "Champions League": ["uefa", "champions"], "Premier League": ["epl", "premier league", "pl+"],
    "La Liga": ["la liga", "laliga"], "Bundesliga": ["bundesliga"], "NBA": ["nba"], "NFL": ["nfl"],
    "NHL": ["nhl"], "MLB": ["mlb"]}

TAGS = re.compile(r"(^| )(hd|fhd|uhd|sd|4k|raw|vip|backup|h265|hevc)(?= |$)")
OTHER_SPORT = re.compile(r"(^| )(f1|formula|golf|cricket|tennis|darts|snooker|boxing|ufc|wwe|rugby|motogp|racing|cycling)( |$)")
COUNTRY = re.compile(r"^(?:[\[(]([A-Za-z]{2})[\])]|([A-Za-z]{2})\s*[|:\-])")
_cache, _lock = {}, threading.Lock()


def flat(value):
    s = unicodedata.normalize("NFD", value or "")
    s = "".join(c for c in s if not unicodedata.combining(c)).lower()
    s = re.sub(r"[^a-z0-9]+", " ", s)
    s = TAGS.sub(" ", s)
    return re.sub(" +", " ", s).strip()


def quality(name):
    n = name.lower()
    if "4k" in n or "uhd" in n:
        return "4K", 4
    if "fhd" in n or "1080" in n:
        return "FHD", 3
    if re.search(r"(^|[^a-z])hd([^a-z]|$)", n) or "720" in n:
        return "HD", 2
    return "SD", 1


def parse_events(root, league):
    events = []
    for o in root.get("events") or []:
        comps = o.get("competitions") or [{}]
        comp = comps[0]
        kind = (o.get("status") or {}).get("type") or {}
        try:
            start = int(datetime.strptime(o.get("date", ""), "%Y-%m-%dT%H:%MZ")
                        .replace(tzinfo=timezone.utc).timestamp())
        except ValueError:
            start = 0
        e = {"id": str(o.get("id", "")), "league": league, "start": start,
             "state": kind.get("state", "pre"), "status": kind.get("shortDetail", ""),
             "home": "", "away": "", "homeShort": "", "awayShort": "", "homeScore": "", "awayScore": ""}
        for c in comp.get("competitors") or []:
            team = c.get("team") or {}
            side = "home" if c.get("homeAway") == "home" else "away"
            e[side] = team.get("displayName", "")
            e[side + "Short"] = team.get("shortDisplayName", e[side])
            e[side + "Score"] = str(c.get("score", ""))
        names = []
        for b in comp.get("broadcasts") or []:
            names += b.get("names") or []
        for b in comp.get("geoBroadcasts") or []:
            names.append((b.get("media") or {}).get("shortName", ""))
        e["broadcasters"] = list(dict.fromkeys(n for n in names if n))
        if e["home"] and e["away"]:
            events.append(e)
    order = {"in": 0, "pre": 1, "post": 2}
    events.sort(key=lambda e: (order.get(e["state"], 1), e["start"]))
    return events


def events(league):
    match = next((l for l in LEAGUES if l[2] == league), None)
    if not match:
        raise net.FetchError("Unknown league")
    with _lock:
        held = _cache.get(league)
        if held and time.time() - held[0] < 180:
            return held[1]
    url = f"https://site.api.espn.com/apis/site/v2/sports/{match[0]}/{match[1]}/scoreboard"
    result = parse_events(net.read_json(url, 8_000_000), league)
    with _lock:
        _cache[league] = (time.time(), result)
    return result


def _longest(name):
    return max(flat(name).split(" "), key=len, default="")


def _channel_key(name):
    s = flat(COUNTRY.sub("", name.strip(), count=1))
    return re.sub(r"^(ca|us|usa|uk) ", "", s).replace(" ", "")


def _country(text):
    m = COUNTRY.match(text.strip())
    return (m.group(1) or m.group(2)).upper() if m else None


def find_channels(event, channels, guide=None, home_country="US"):
    """channels: rows with key, name, grp, epg_id, pid. guide(channel) returns programme rows."""
    broadcasters, needles = [], []
    for b in event.get("broadcasters", []):
        n = flat(b)
        if len(n) >= 3:
            broadcasters.append(re.compile(rf"(^| ){re.escape(n)}( |$)"))
            needles.append(n.split(" ")[0])
    home_words = list(dict.fromkeys(w for w in (_longest(event["home"]), _longest(event.get("homeShort", ""))) if len(w) >= 4))
    away_words = list(dict.fromkeys(w for w in (_longest(event["away"]), _longest(event.get("awayShort", ""))) if len(w) >= 4))
    team_words = list(dict.fromkeys(home_words + away_words))
    league = event.get("league", "")
    networks = NETWORKS.get(league, [])
    patterns = [(n, n.split(" ")[0], re.compile(rf"(^| ){re.escape(n)} ?\d{{0,2}}( |$)")) for n in networks]
    start = event.get("start", 0)
    found = []
    for c in channels:
        lower = c["name"].lower()
        how, in_guide, flattened = "", False, None
        if any(n in lower for n in needles):
            flattened = flat(c["name"])
            if any(p.search(flattened) for p in broadcasters):
                how = "Broadcaster"
        if guide and c["epg_id"] and start and team_words:
            for pr in guide(c):
                if abs(pr["start"] - start) <= 3600 or pr["start"] <= start < pr["stop"]:
                    text = f'{pr["title"]} {pr["descr"]}'.lower()
                    if any(w in text for w in team_words):
                        in_guide = True
                        how = f"{how} · In guide" if how else "In guide"
                        break
        broadcaster = how.startswith("Broadcaster")
        home_hit = not home_words or any(w in lower for w in home_words)
        away_hit = not away_words or any(w in lower for w in away_words)
        named = home_hit and away_hit and bool(home_words or away_words)
        if named:
            how = "Names the match" + (f" · {how}" if how else "")
        competition = False
        if not how:
            if any(k in c["grp"].lower() for k in LEAGUE_KEYS.get(league, [])):
                competition, how = True, f"{league} event channel"
        network = None
        if not how:
            for name, needle, pattern in patterns:
                if needle not in lower:
                    continue
                flattened = flattened if flattened is not None else flat(c["name"])
                if pattern.search(flattened) and not OTHER_SPORT.search(flattened):
                    network, how = name, f"May carry it · network often shows {league}"
                    break
        if not how:
            continue
        label, rank = quality(c["name"])
        code = _country(c["name"]) or _country(c["grp"])
        score = 10 if network else 100 * named + 80 * in_guide + 40 * competition + 20 * broadcaster
        found.append({"key": c["key"], "name": c["name"], "quality": label, "rank": rank, "reason": how,
                      "score": score, "guide": in_guide, "network": network,
                      "foreign": bool(code and code != home_country and not (code == "UK" and home_country == "GB"))})
    found.sort(key=lambda m: (-m["score"], not m["guide"], m["foreign"], -m["rank"], m["name"].lower()))
    out, event_only = [], 0
    for m in found:
        if m["network"]:
            continue
        if m["score"] == 40:
            event_only += 1
            if event_only > 6:
                continue
        out.append(m)
        if len(out) == 12:
            break
    seen = {_channel_key(m["name"]) for m in out}
    best = {}
    for m in found:
        if m["network"]:
            key = _channel_key(m["name"])
            if key not in seen and (key not in best or m["rank"] > best[key]["rank"]):
                best[key] = m
    per, added = {}, 0
    for key, m in sorted(best.items(), key=lambda kv: (networks.index(kv[1]["network"]), kv[0])):
        if per.get(m["network"], 0) >= 6:
            continue
        per[m["network"]] = per.get(m["network"], 0) + 1
        out.append(m)
        added += 1
        if added == 24:
            break
    return out
