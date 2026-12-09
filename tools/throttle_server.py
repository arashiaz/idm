"""A deliberately hostile test server: per-connection throttle, Range, 429s.

It exists so speed claims can be measured under controlled conditions instead of
being asserted. Everything is stdlib-only.

Usage:
    python3 tools/throttle_server.py --size 8M --rate 500k --port 8000
"""
from __future__ import annotations

import argparse
import hashlib
import random
import threading
import time
from http import HTTPStatus
from http.server import BaseHTTPRequestHandler, ThreadingHTTPServer
from typing import Optional

CHUNK = 16 * 1024


def parse_size(value: str) -> int:
    value = value.strip().upper()
    units = {"K": 1024, "M": 1024**2, "G": 1024**3}
    if value and value[-1] in units:
        return int(float(value[:-1]) * units[value[-1]])
    return int(value)


def parse_rate(value: str) -> int:
    if value.lower() in ("0", "none", "off"):
        return 0
    return parse_size(value)


class Config:
    def __init__(
        self,
        payload: bytes,
        rate: int = 0,
        max_concurrent: int = 0,
        ignore_range: bool = False,
        etag: str | None = None,
        drop_after: int = 0,
        advertise_range: bool | None = None,
        chunked: bool = False,
        lie_after_probe: bool = False,
    ):
        self.payload = payload
        self.length = len(payload)
        self.rate = rate
        self.max_concurrent = max_concurrent
        self.ignore_range = ignore_range
        self.etag = etag or '"' + hashlib.sha1(payload).hexdigest() + '"'
        self.drop_after = drop_after
        # Advertise Range support but ignore it (a real-world misconfiguration).
        self.advertise_range = (not ignore_range) if advertise_range is None else advertise_range
        self.chunked = chunked
        # Answer 206 for "bytes=0-0" but claim ignorance for every other range.
        self.lie_after_probe = lie_after_probe
        self.bytes_served = 0
        self.requests = 0
        self.current = 0
        self.peak = 0
        self.lock = threading.Lock()

    def enter(self) -> None:
        with self.lock:
            self.current += 1
            self.peak = max(self.peak, self.current)

    def leave(self) -> None:
        with self.lock:
            self.current -= 1

    def add_bytes(self, n: int) -> None:
        with self.lock:
            self.bytes_served += n

    def stats(self) -> dict:
        with self.lock:
            return {
                "requests": self.requests,
                "bytes_served": self.bytes_served,
                "peak_concurrent": self.peak,
            }


class _Handler(BaseHTTPRequestHandler):
    protocol_version = "HTTP/1.1"
    server_version = "idm-test/0.1"
    disable_nagle_algorithm = True

    def log_message(self, *args, **kwargs):  # silence test output
        pass

    @property
    def cfg(self) -> Config:
        return self.server.cfg  # type: ignore[attr-defined]

    def do_HEAD(self) -> None:  # noqa: N802
        self._serve(head_only=True)

    def do_GET(self) -> None:  # noqa: N802
        self._serve(head_only=False)

    # ---------------------------------------------------------------- helpers
    def _serve(self, head_only: bool) -> None:
        cfg = self.cfg
        if self.path not in ("/file.bin", "/", "/data"):
            self.send_error(HTTPStatus.NOT_FOUND)
            return
        if cfg.max_concurrent and cfg.current >= cfg.max_concurrent:
            with cfg.lock:
                cfg.requests += 1
            body = b"too many connections"
            self.send_response(HTTPStatus.TOO_MANY_REQUESTS)
            self.send_header("Retry-After", "1")
            self.send_header("Content-Length", str(len(body)))
            self.send_header("Content-Type", "text/plain")
            self.end_headers()
            if not head_only:
                self.wfile.write(body)
            return

        with cfg.lock:
            cfg.requests += 1
        start, end = 0, cfg.length - 1
        partial = False
        range_header = self.headers.get("Range")
        lies = cfg.lie_after_probe and range_header not in (None, "bytes=0-0")
        if range_header and not cfg.ignore_range and not cfg.chunked and not lies:
            parsed = self._parse_range(range_header, cfg.length)
            if parsed is None:
                self.send_response(HTTPStatus.REQUESTED_RANGE_NOT_SATISFIABLE)
                self.send_header("Content-Range", f"bytes */{cfg.length}")
                self.send_header("Content-Length", "0")
                self.end_headers()
                return
            start, end = parsed
            partial = True

        length = end - start + 1
        self.send_response(HTTPStatus.PARTIAL_CONTENT if partial else HTTPStatus.OK)
        self.send_header("Content-Type", "application/octet-stream")
        if not cfg.chunked:
            self.send_header("Content-Length", str(length))
        else:
            self.send_header("Transfer-Encoding", "chunked")
        self.send_header("Accept-Ranges", "bytes" if cfg.advertise_range else "none")
        self.send_header("ETag", cfg.etag)
        self.send_header("Last-Modified", "Wed, 21 Oct 2015 07:28:00 GMT")
        if partial:
            self.send_header("Content-Range", f"bytes {start}-{end}/{cfg.length}")
        self.send_header("Connection", "keep-alive")
        self.end_headers()
        if head_only:
            return

        cfg.enter()
        try:
            self._pump(cfg, start, end, chunked=cfg.chunked)
        except (BrokenPipeError, ConnectionResetError):
            pass
        finally:
            cfg.leave()

    def _pump(self, cfg: Config, start: int, end: int, chunked: bool = False) -> None:
        pos = start
        total_to_send = end - start + 1
        sent = 0
        next_slot = time.monotonic()
        payload = cfg.payload
        while pos <= end:
            piece_end = min(pos + CHUNK, end + 1)
            data = payload[pos:piece_end]
            if chunked:
                self.wfile.write(f"{len(data):x}\r\n".encode() + data + b"\r\n")
            else:
                self.wfile.write(data)
            self.wfile.flush()
            cfg.add_bytes(len(data))
            pos = piece_end
            sent += len(data)
            if cfg.drop_after and sent >= cfg.drop_after:
                self.close_connection = True
                return
            if cfg.rate > 0:
                next_slot += len(data) / cfg.rate
                delay = next_slot - time.monotonic()
                if delay > 0:
                    time.sleep(delay)
                else:
                    next_slot = time.monotonic()
        if chunked:
            self.wfile.write(b"0\r\n\r\n")
            self.wfile.flush()

    @staticmethod
    def _parse_range(header: str, length: int) -> Optional[tuple[int, int]]:
        if not header.startswith("bytes="):
            return None
        spec = header[len("bytes="):].split(",")[0].strip()
        if "-" not in spec:
            return None
        first, _, last = spec.partition("-")
        try:
            if first == "":
                suffix = int(last)
                if suffix <= 0:
                    return None
                return max(0, length - suffix), length - 1
            start = int(first)
            end = int(last) if last else length - 1
        except ValueError:
            return None
        if start > end or start >= length:
            return None
        return start, min(end, length - 1)


class _QuietServer(ThreadingHTTPServer):
    daemon_threads = True

    def handle_error(self, request, client_address):  # noqa: D102 - tests close sockets early
        pass


class ServerHandle:
    def __init__(self, server: ThreadingHTTPServer, thread: threading.Thread, cfg: Config):
        self._server = server
        self._thread = thread
        self.cfg = cfg
        host, port = server.server_address[:2]
        self.url = f"http://{host}:{port}/file.bin"

    @property
    def stats(self) -> dict:
        return self.cfg.stats()

    def stop(self) -> None:
        self._server.shutdown()
        self._server.server_close()
        self._thread.join(timeout=5)


def serve(
    size: int = 1024 * 1024,
    rate: int = 0,
    max_concurrent: int = 0,
    ignore_range: bool = False,
    drop_after: int = 0,
    seed: int = 1234,
    etag: str | None = None,
    advertise_range: bool | None = None,
    chunked: bool = False,
    lie_after_probe: bool = False,
    host: str = "127.0.0.1",
    port: int = 0,
) -> ServerHandle:
    payload = random.Random(seed).randbytes(size)
    cfg = Config(
        payload=payload,
        rate=rate,
        max_concurrent=max_concurrent,
        ignore_range=ignore_range,
        drop_after=drop_after,
        etag=etag,
        advertise_range=advertise_range,
        chunked=chunked,
        lie_after_probe=lie_after_probe,
    )
    server = _QuietServer((host, port), _Handler)
    server.daemon_threads = True
    server.cfg = cfg  # type: ignore[attr-defined]
    thread = threading.Thread(target=server.serve_forever, kwargs={"poll_interval": 0.05}, daemon=True)
    thread.start()
    return ServerHandle(server, thread, cfg)


def main() -> None:
    parser = argparse.ArgumentParser(description="Throttled range-capable test server")
    parser.add_argument("--size", default="8M")
    parser.add_argument("--rate", default="0", help="per-connection bytes/sec, 0 = unlimited")
    parser.add_argument("--max-concurrent", type=int, default=0)
    parser.add_argument("--ignore-range", action="store_true")
    parser.add_argument("--port", type=int, default=8000)
    args = parser.parse_args()

    handle = serve(
        size=parse_size(args.size),
        rate=parse_rate(args.rate),
        max_concurrent=args.max_concurrent,
        ignore_range=args.ignore_range,
        port=args.port,
    )
    print(f"serving {args.size} at {handle.url} (rate={args.rate}/s per connection)")
    try:
        while True:
            time.sleep(5)
            print("stats:", handle.stats, flush=True)
    except KeyboardInterrupt:
        handle.stop()


if __name__ == "__main__":
    main()
