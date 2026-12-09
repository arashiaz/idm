"""Command-line front-end for the reference engine."""
from __future__ import annotations

import argparse
import json
import os
import sys
import time

from .engine import Downloader, Progress


def human_bytes(value: float) -> str:
    for unit in ("B", "KB", "MB", "GB", "TB"):
        if abs(value) < 1024 or unit == "TB":
            return f"{value:3.1f}{unit}" if unit != "B" else f"{int(value)}B"
        value /= 1024
    return f"{value:.1f}TB"


def human_duration(seconds: float | None) -> str:
    if seconds is None:
        return "--:--"
    seconds = int(max(0, seconds))
    return f"{seconds // 3600:02d}:{seconds % 3600 // 60:02d}:{seconds % 60:02d}"


def build_parser() -> argparse.ArgumentParser:
    parser = argparse.ArgumentParser(
        prog="idm",
        description="Reference downloader: adaptive multi-connection, resumable.",
    )
    parser.add_argument("url")
    parser.add_argument("-o", "--output", help="destination file (default: derived from URL)")
    parser.add_argument("--max-conn", type=int, default=8, help="upper bound for adaptive mode")
    parser.add_argument("--min-conn", type=int, default=1)
    parser.add_argument("--fixed", type=int, default=None, help="pin the connection count (no adaptation)")
    parser.add_argument("--no-adaptive", action="store_true")
    parser.add_argument("--no-resume", action="store_true")
    parser.add_argument("--sha256", action="store_true")
    parser.add_argument("--json", action="store_true", help="machine-readable result summary")
    parser.add_argument("-q", "--quiet", action="store_true")
    return parser


def derive_name(url: str) -> str:
    from urllib.parse import urlsplit, unquote

    name = unquote(urlsplit(url).path.rsplit("/", 1)[-1])
    return name or "download.bin"


def main(argv: list[str] | None = None) -> int:
    args = build_parser().parse_args(argv)
    dest = args.output or derive_name(args.url)
    quiet = args.quiet or args.json
    is_tty = sys.stderr.isatty()

    def on_progress(p: Progress) -> None:
        if quiet:
            return
        pct = f"{p.fraction * 100:5.1f}%" if p.fraction is not None else "  ?.?%"
        line = (
            f"{pct}  {human_bytes(p.speed)}/s  "
            f"conns={p.connections:<2d}  "
            f"{human_bytes(p.downloaded)}/{human_bytes(p.total) if p.total else '??'}"
            f"  eta {human_duration(p.eta)}"
        )
        if is_tty:
            print("\r" + line, end="", file=sys.stderr, flush=True)
        else:
            print(line, file=sys.stderr, flush=True)

    downloader = Downloader(
        args.url,
        dest,
        max_connections=args.max_conn,
        min_connections=args.min_conn,
        adaptive=not args.no_adaptive,
        fixed_connections=args.fixed,
        resume=not args.no_resume,
        verify_sha256=args.sha256,
        progress_cb=on_progress,
    )

    started = time.monotonic()
    try:
        result = downloader.run()
    except KeyboardInterrupt:
        downloader.cancel()
        print("\ninterrupted; partial data kept for resume", file=sys.stderr)
        return 130
    except Exception as exc:  # noqa: BLE001 - CLI boundary
        print(f"\nerror: {exc}", file=sys.stderr)
        return 1

    if is_tty and not quiet:
        print(file=sys.stderr)
    if args.json:
        print(
            json.dumps(
                {
                    "state": result.state,
                    "path": result.path,
                    "bytes": result.bytes_written,
                    "seconds": round(result.seconds, 3),
                    "avg_bytes_per_second": round(result.avg_speed, 1),
                    "peak_connections": result.peak_connections,
                    "resumed_from": result.resumed_from,
                    "sha256": result.sha256,
                    "fallback_reason": result.fallback_reason,
                },
                indent=2,
            )
        )
    elif not quiet:
        print(
            f"{result.state}: {result.path}  "
            f"{human_bytes(result.bytes_written)} in {result.seconds:.2f}s "
            f"({human_bytes(result.avg_speed)}/s, peak {result.peak_connections} conns)"
        )
        if result.fallback_reason:
            print(f"note: {result.fallback_reason}", file=sys.stderr)
        if result.sha256:
            print(f"sha256: {result.sha256}")
    else:
        print(result.path)
    return 0 if result.state == "complete" else 2


if __name__ == "__main__":  # pragma: no cover
    raise SystemExit(main())
