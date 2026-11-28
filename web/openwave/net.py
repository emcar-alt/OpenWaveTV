"""Outbound HTTP. Errors never include the URL, because provider URLs hold the login."""
import ipaddress
import json
import socket
import urllib.error
import urllib.parse
import urllib.request

AGENT = "OpenWaveTV/1.0"


class FetchError(Exception):
    def __init__(self, message, status=0):
        super().__init__(message)
        self.status = status


def open_url(url, headers=None, timeout=30):
    if urllib.parse.urlsplit(url).scheme not in ("http", "https"):
        raise FetchError("Only http and https addresses are supported")
    request = urllib.request.Request(url, headers={"User-Agent": AGENT, **(headers or {})})
    try:
        return urllib.request.urlopen(request, timeout=timeout)
    except urllib.error.HTTPError as error:
        raise FetchError(f"Server answered HTTP {error.code}", error.code) from None
    except (urllib.error.URLError, OSError, ValueError):
        raise FetchError("Could not reach the server") from None


def read(url, limit, timeout=30):
    try:
        with open_url(url, timeout=timeout) as response:
            chunks, size = [], 0
            while True:
                chunk = response.read(65536)
                if not chunk:
                    return b"".join(chunks)
                size += len(chunk)
                if size > limit:
                    raise FetchError("Response was too large")
                chunks.append(chunk)
    except OSError:
        raise FetchError("The connection was interrupted") from None


def read_json(url, limit=4_000_000, timeout=30):
    try:
        return json.loads(read(url, limit, timeout).decode("utf-8", "replace"))
    except json.JSONDecodeError:
        raise FetchError("The server sent an unreadable reply") from None


def is_public(url):
    """True when every address the host resolves to is on the public internet."""
    host = urllib.parse.urlsplit(url).hostname
    if not host:
        return False
    try:
        infos = socket.getaddrinfo(host, None)
    except OSError:
        return False
    return all(ipaddress.ip_address(i[4][0].split("%")[0]).is_global for i in infos)


class _PublicRedirects(urllib.request.HTTPRedirectHandler):
    def redirect_request(self, req, fp, code, msg, headers, newurl):
        if not is_public(newurl):
            raise urllib.error.URLError("redirect to a private address")
        return super().redirect_request(req, fp, code, msg, headers, newurl)


def read_public(url, limit, timeout=12):
    """For artwork: addresses come from the playlist, so they may not point inside the network."""
    if urllib.parse.urlsplit(url).scheme not in ("http", "https") or not is_public(url):
        raise FetchError("Address not allowed")
    opener = urllib.request.build_opener(_PublicRedirects)
    try:
        with opener.open(urllib.request.Request(url, headers={"User-Agent": AGENT}), timeout=timeout) as r:
            data = r.read(limit + 1)
            kind = r.headers.get_content_type()
    except (urllib.error.URLError, OSError, ValueError):
        raise FetchError("Artwork unavailable") from None
    if len(data) > limit:
        raise FetchError("Artwork too large")
    return data, kind
