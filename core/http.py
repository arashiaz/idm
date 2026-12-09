"""HTTP layer: probing (ranges/ETag) and range streaming with keep-alive.

Only the standard library is used so the reference engine can run and be
benchmarked anywhere; the Android port maps this onto OkHttp/Cronet.
"""
from __future__ import annotations

import http.client
import socket
import ssl
import time
from dataclasses import dataclass
from urllib.parse import urljoin, urlsplit

USER_AGENT = "idm-core/0.1 (+adaptive)"
MAX_REDIRECTS = 5


class HttpError(Exception):
    def __init__(self, message: str, status: int | None = None, url: str | None = None):
        super().__init__(message)
        self.status = status
        self.url = url


class ParallelRefused(HttpError):
    """Server signals it does not want many concurrent connections (429/403)."""


class RangeUnsupported(HttpError):
    """Server ignored the Range header and sent a full body instead."""


@dataclass
class ProbeResult:
    url: str
    status: int
    length: int | None
    accept_ranges: bool
    etag: str | None
    last_modified: str | None
    content_type: str | None
    filename: str | None = None

    @property
    def validator(self) -> str | None:
        return self.etag or self.last_modified


def _connect(url: str, timeout: float) -> tuple[http.client.HTTPConnection, str]:
    parts = urlsplit(url)
    if parts.scheme not in ("http", "https"):
        raise HttpError(f"unsupported scheme: {parts.scheme!r}", url=url)
    host = parts.hostname
    if not host:
        raise HttpError("missing host", url=url)
    port = parts.port or (443 if parts.scheme == "https" else 80)
    if parts.scheme == "https":
        ctx = ssl.create_default_context()
        conn: http.client.HTTPConnection = http.client.HTTPSConnection(
            host, port, timeout=timeout, context=ctx
        )
    else:
        conn = http.client.HTTPConnection(host, port, timeout=timeout)
    path = parts.path or "/"
    if parts.query:
        path += "?" + parts.query
    return conn, path


def _base_headers(extra: dict[str, str] | None) -> dict[str, str]:
    headers = {
        "User-Agent": USER_AGENT,
        # Never let a server gzip the body: Range offsets would be meaningless.
        "Accept-Encoding": "identity",
        "Connection": "keep-alive",
    }
    if extra:
        headers.update(extra)
    return headers


def probe(url: str, headers: dict[str, str] | None = None, timeout: float = 20.0) -> ProbeResult:
    """Ask for one byte to learn length / range support / validators.

    Retries a few times on 429/503: right after an aborted parallel run the
    server may still be draining the old connections.
    """
    last: HttpError | None = None
    for attempt in range(4):
        try:
            return _probe_once(url, headers, timeout)
        except HttpError as exc:
            last = exc
            if exc.status not in (429, 503) or attempt == 3:
                raise
            time.sleep(0.25 * (attempt + 1))
    raise last  # pragma: no cover - unreachable


def _probe_once(url: str, headers: dict[str, str] | None, timeout: float) -> ProbeResult:
    req_headers = _base_headers({"Range": "bytes=0-0", **(headers or {})})
    current = url
    for _ in range(MAX_REDIRECTS + 1):
        conn, path = _connect(current, timeout)
        try:
            conn.request("GET", path, headers=req_headers)
            resp = conn.getresponse()
            if resp.status in (301, 302, 303, 307, 308):
                location = resp.getheader("Location")
                resp.read(0)
                conn.close()
                if not location:
                    raise HttpError("redirect without Location", resp.status, current)
                current = urljoin(current, location)
                continue
            if resp.status >= 400 and resp.status != 416:
                resp.read(0)
                conn.close()
                raise HttpError(f"HTTP {resp.status}", resp.status, current)

            length: int | None = None
            accept_ranges = False
            if resp.status == 206:
                content_range = resp.getheader("Content-Range") or ""
                total = content_range.rsplit("/", 1)[-1].strip()
                if total.isdigit():
                    length = int(total)
                accept_ranges = True
            else:
                raw_length = resp.getheader("Content-Length")
                if raw_length and raw_length.isdigit():
                    length = int(raw_length)
                # We sent "Range: bytes=0-0" and got 200: the server ignored it,
                # whatever Accept-Ranges claims. Treat it as a plain stream.
                accept_ranges = False

            etag = resp.getheader("ETag")
            last_modified = resp.getheader("Last-Modified")
            content_type = resp.getheader("Content-Type")
            disposition = resp.getheader("Content-Disposition") or ""
            filename = _filename_from_disposition(disposition) or _filename_from_url(current)
            resp.read(0)
            conn.close()
            return ProbeResult(
                url=current,
                status=resp.status,
                length=length,
                accept_ranges=accept_ranges,
                etag=etag,
                last_modified=last_modified,
                content_type=content_type,
                filename=filename,
            )
        except (OSError, http.client.HTTPException) as exc:
            conn.close()
            raise HttpError(f"probe failed: {exc}", url=current) from exc
    raise HttpError("too many redirects", url=url)


def _filename_from_disposition(value: str) -> str | None:
    for part in value.split(";"):
        part = part.strip()
        if part.lower().startswith("filename*="):
            _, _, rest = part.partition("=")
            if "''" in rest:
                return rest.split("''", 1)[1]
        elif part.lower().startswith("filename="):
            return part.partition("=")[2].strip().strip('"')
    return None


def _filename_from_url(url: str) -> str | None:
    name = urlsplit(url).path.rsplit("/", 1)[-1]
    return name or None


class Session:
    """One keep-alive connection, reused across chunks (like one OkHttp connection)."""

    def __init__(self, url: str, headers: dict[str, str] | None = None, timeout: float = 30.0,
                 connect_timeout: float = 15.0):
        self.url = url
        self.headers = _base_headers(headers)
        self.timeout = timeout
        self.connect_timeout = connect_timeout
        self._conn: http.client.HTTPConnection | None = None
        self._path: str | None = None

    def close(self) -> None:
        if self._conn is not None:
            try:
                self._conn.close()
            finally:
                self._conn = None

    def _ensure(self) -> None:
        if self._conn is None:
            self._conn, self._path = _connect(self.url, self.connect_timeout)
            if self._conn.sock is not None:
                self._conn.sock.settimeout(self.timeout)
                try:
                    self._conn.sock.setsockopt(socket.IPPROTO_TCP, socket.TCP_NODELAY, 1)
                except OSError:
                    pass

    def request_range(self, start: int | None, end: int | None) -> http.client.HTTPResponse:
        """GET a byte range; ``start=None`` sends a plain GET (no Range header)."""
        headers = dict(self.headers)
        if start is not None:
            headers["Range"] = f"bytes={start}-" if end is None else f"bytes={start}-{end - 1}"
        for attempt in range(2):
            self._ensure()
            assert self._conn is not None and self._path is not None
            try:
                self._conn.request("GET", self._path, headers=headers)
                resp = self._conn.getresponse()
            except (BrokenPipeError, ConnectionResetError, http.client.RemoteDisconnected, socket.timeout):
                # A pooled connection can be closed by the server; reconnect once.
                self.close()
                if attempt == 1:
                    raise
                continue

            if resp.status in (301, 302, 303, 307, 308):
                location = resp.getheader("Location")
                resp.read(0)
                self.close()
                if not location:
                    raise HttpError("redirect without Location", resp.status, self.url)
                self.url = urljoin(self.url, location)
                continue
            if resp.status == 206:
                return resp
            if resp.status == 200:
                if start is None:
                    return resp
                resp.read(0)
                self.close()
                raise RangeUnsupported("server ignored Range header", resp.status, self.url)
            if resp.status in (429, 403, 503):
                resp.read(0)
                self.close()
                raise ParallelRefused(f"HTTP {resp.status}", resp.status, self.url)
            resp.read(0)
            self.close()
            raise HttpError(f"HTTP {resp.status}", resp.status, self.url)
        raise HttpError("redirect loop", url=self.url)
