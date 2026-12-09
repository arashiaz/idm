"""Download engine: adaptive segmentation, crash-safe resume, server fallback.

Design notes (these are the parts the Android port must keep):

1. Workers own one keep-alive HTTP connection each and pull chunks from a
   shared scheduler; the scheduler can *split a running chunk* so a worker that
   finishes early never sits idle (work stealing).
2. The number of workers is driven by AdaptiveController, not by a fixed
   setting. Throughput is measured every 200 ms.
3. Progress is journaled to ``<dest>.idmmeta`` (atomic replace) every 500 ms and
   on cancel, so a killed process resumes from the exact byte offsets.
4. If the server answers 429/403/503 while we are parallel, the run is replayed
   with a single connection, resuming from the journal.
"""
from __future__ import annotations

import http.client
import json
import os
import threading
import time
from collections import deque
from dataclasses import dataclass, field
from typing import Callable

from .chunks import Chunk, chunk_count_for, plan_chunks
from .controller import AdaptiveController, ControllerConfig, ControllerSample
from .http import HttpError, ParallelRefused, ProbeResult, RangeUnsupported, Session, probe

JOURNAL_VERSION = 1


class Cancelled(Exception):
    pass


@dataclass
class Progress:
    downloaded: int
    total: int | None
    speed: float
    eta: float | None
    connections: int
    chunks_done: int
    chunks_total: int
    state: str = "downloading"

    @property
    def fraction(self) -> float | None:
        if not self.total:
            return None
        return min(1.0, self.downloaded / self.total)


@dataclass
class Result:
    path: str
    bytes_written: int
    seconds: float
    avg_speed: float
    peak_connections: int
    state: str  # "complete" | "cancelled"
    resumed_from: int = 0
    sha256: str | None = None
    fallback_reason: str | None = None
    controller_history: list[dict] = field(default_factory=list)


class Journal:
    """Tiny write-ahead log of chunk offsets. Atomic rename, no dependency."""

    def __init__(self, path: str):
        self.path = path

    def load(self) -> dict | None:
        try:
            with open(self.path, "r", encoding="utf-8") as fh:
                data = json.load(fh)
        except (OSError, ValueError):
            return None
        if not isinstance(data, dict) or data.get("version") != JOURNAL_VERSION:
            return None
        return data

    def save(self, state: dict) -> None:
        tmp = f"{self.path}.tmp"
        try:
            with open(tmp, "w", encoding="utf-8") as fh:
                json.dump(state, fh, separators=(",", ":"))
                fh.flush()
                os.fsync(fh.fileno())
            os.replace(tmp, self.path)
        except OSError:
            pass

    def delete(self) -> None:
        try:
            os.unlink(self.path)
        except OSError:
            pass


class Scheduler:
    """Hands chunks to workers; splits running chunks when more workers are wanted."""

    def __init__(self, chunks: list[Chunk], min_chunk: int, target: int):
        self.cv = threading.Condition()
        self.all_chunks = list(chunks)
        self.pending: deque[Chunk] = deque(c for c in chunks if not c.done)
        self.active: dict[int, Chunk] = {}
        self.min_chunk = min_chunk
        self.target = target
        self.stop = False
        self.error: Exception | None = None
        self.alive_workers = 0
        self.peak_connections = 0
        self._finished_evt = threading.Event()

    # -- worker side -------------------------------------------------------
    def acquire(self) -> Chunk | None:
        with self.cv:
            while True:
                if self.stop or self.error is not None:
                    return None
                if self.alive_workers > self.target:
                    return None
                if self.pending:
                    chunk = self.pending.popleft()
                    self.active[id(chunk)] = chunk
                    self.peak_connections = max(self.peak_connections, len(self.active))
                    return chunk
                if self._split_largest_locked():
                    continue
                if not self.active:
                    self._finished_evt.set()
                    return None
                self.cv.wait(0.15)

    def finish(self, chunk: Chunk, error: Exception | None = None, completed: bool = True) -> None:
        with self.cv:
            if completed and error is None:
                chunk.done = True
            self.active.pop(id(chunk), None)
            if error is not None and self.error is None:
                self.error = error
            if not self.pending and not self.active:
                self._finished_evt.set()
            self.cv.notify_all()

    def worker_exit(self) -> None:
        with self.cv:
            self.alive_workers -= 1
            self.cv.notify_all()

    # -- controller side ---------------------------------------------------
    def set_target(self, target: int) -> None:
        with self.cv:
            self.target = max(1, target)
            self.cv.notify_all()

    def request_stop(self) -> None:
        with self.cv:
            self.stop = True
            self.cv.notify_all()

    # -- inspection --------------------------------------------------------
    def is_finished(self) -> bool:
        with self.cv:
            return not self.pending and not self.active

    def snapshot(self) -> list[dict]:
        with self.cv:
            return [c.snapshot() for c in self.all_chunks]

    def done_chunks(self) -> int:
        with self.cv:
            return sum(1 for c in self.all_chunks if c.done)

    def _split_largest_locked(self) -> bool:
        if len(self.active) >= self.target:
            return False
        best: Chunk | None = None
        best_remaining = 0
        for chunk in self.active.values():
            remaining = chunk.remaining or 0
            if remaining > best_remaining:
                best, best_remaining = chunk, remaining
        if best is None or best_remaining < 2 * self.min_chunk:
            return False
        tail = best.shrink(best.progress + best_remaining // 2)
        if tail is None:
            return False
        self.pending.append(tail)
        self.all_chunks.append(tail)
        return True


class Downloader:
    def __init__(
        self,
        url: str,
        dest: str,
        *,
        headers: dict[str, str] | None = None,
        max_connections: int = 8,
        min_connections: int = 1,
        adaptive: bool = True,
        fixed_connections: int | None = None,
        min_chunk_size: int = 256 * 1024,
        auto_min_chunk: bool = True,
        buffer_size: int = 64 * 1024,
        connect_timeout: float = 15.0,
        read_timeout: float = 30.0,
        max_retries: int = 4,
        resume: bool = True,
        verify_sha256: bool = False,
        monitor_interval: float = 0.1,
        journal_interval: float = 0.5,
        progress_interval: float = 0.25,
        progress_cb: Callable[[Progress], None] | None = None,
        controller_config: ControllerConfig | None = None,
    ):
        self.url = url
        self.dest = dest
        self.part = dest + ".part"
        self.journal = Journal(dest + ".idmmeta")
        self.headers = headers or {}
        self.max_connections = max(1, max_connections)
        self.min_connections = max(1, min_connections)
        self.adaptive = adaptive and fixed_connections is None
        self.fixed_connections = fixed_connections
        self.min_chunk_size = min_chunk_size
        self.auto_min_chunk = auto_min_chunk
        self._eff_min_chunk = min_chunk_size
        self.buffer_size = buffer_size
        self.connect_timeout = connect_timeout
        self.read_timeout = read_timeout
        self.max_retries = max_retries
        self.resume = resume
        self.verify_sha256 = verify_sha256
        self.monitor_interval = monitor_interval
        self.journal_interval = journal_interval
        self.progress_interval = progress_interval
        self.progress_cb = progress_cb
        self.controller_config = controller_config or ControllerConfig(
            min_connections=self.min_connections,
            max_connections=self.max_connections,
        )

        self._fd: int | None = None
        self._cancel = threading.Event()
        self._stats_lock = threading.Lock()
        self._downloaded = 0
        self._workers: list[threading.Thread] = []
        self._sched: Scheduler | None = None
        self._controller: AdaptiveController | None = None
        self._probe: ProbeResult | None = None
        self._use_range = True
        self._force_no_range = False
        self._resumed_from = 0
        self._fallback_reason: str | None = None
        self._speed_ewma = 0.0

    # ------------------------------------------------------------------ API
    def cancel(self) -> None:
        self._cancel.set()
        if self._sched:
            self._sched.request_stop()

    @property
    def downloaded(self) -> int:
        with self._stats_lock:
            return self._downloaded

    def run(self) -> Result:
        started = time.monotonic()
        reason: str | None = None
        try:
            state = self._run_once()
        except RangeUnsupported:
            # Server ignored Range: replay as a single stream from zero.
            reason = "server does not honour Range"
            self._fallback_reason = reason
            self._force_no_range = True
            self._reset(keep_journal=False)
            self.adaptive = False
            self.fixed_connections = 1
            state = self._run_once()
        except ParallelRefused as exc:
            reason = f"server refused parallel connections ({exc.status or exc})"
            self._fallback_reason = reason
            self._close_fd()
            self._reset(keep_journal=True)
            self.adaptive = False
            self.fixed_connections = 1
            state = self._run_once()

        seconds = time.monotonic() - started
        bytes_written = self._resumed_from + self.downloaded
        sha: str | None = None
        if state == "complete":
            if self.verify_sha256:
                sha = self._sha256(self.part)
            os.replace(self.part, self.dest)
            self.journal.delete()
        history = [s.__dict__ for s in (self._controller.history if self._controller else [])]
        return Result(
            path=self.dest if state == "complete" else self.part,
            bytes_written=bytes_written,
            seconds=seconds,
            avg_speed=bytes_written / seconds if seconds > 0 else 0.0,
            peak_connections=self._sched.peak_connections if self._sched else 0,
            state=state,
            resumed_from=self._resumed_from,
            sha256=sha,
            fallback_reason=self._fallback_reason,
            controller_history=history,
        )

    # ------------------------------------------------------------- internals
    def _reset(self, keep_journal: bool) -> None:
        self._close_fd()
        self._downloaded = 0
        self._cancel = threading.Event()
        self._sched = None
        self._workers = []
        self._resumed_from = 0
        self._probe = None
        self._speed_ewma = 0.0
        if not keep_journal:
            self.journal.delete()
            try:
                os.unlink(self.part)
            except OSError:
                pass

    def _run_once(self) -> str:
        os.makedirs(os.path.dirname(os.path.abspath(self.dest)) or ".", exist_ok=True)
        self._probe = self._probe_or_resume()
        probe_info = self._probe
        self._use_range = (
            probe_info.accept_ranges and probe_info.length is not None and not self._force_no_range
        )
        self._eff_min_chunk = self._choose_min_chunk(probe_info.length)
        chunks, resumed = self._resume_or_plan(probe_info)
        self._resumed_from = resumed
        self._open_fd(probe_info.length)

        length = probe_info.length
        max_available = 1 if length is None else max(1, length // self._eff_min_chunk)
        if self.adaptive:
            cfg = self.controller_config
            cfg.max_connections = self.max_connections
            cfg.min_connections = self.min_connections
            cfg.initial_connections = max(cfg.min_connections, min(2, max_available))
            self._controller = AdaptiveController(cfg, max_available=max_available)
            target = self._controller.target
        else:
            self._controller = None
            target = max(1, min(self.fixed_connections or 1, max_available))
            if self.fixed_connections and self.fixed_connections > max_available:
                target = max_available

        self._sched = Scheduler(chunks, self._eff_min_chunk, target)
        self._spawn(target)

        last_bytes = self.downloaded
        last_sample = time.monotonic()
        last_journal = 0.0
        last_progress = 0.0

        while True:
            time.sleep(self.monitor_interval)
            now = time.monotonic()
            if self._sched.error is not None:
                break
            if self._sched.is_finished() or self._cancel.is_set():
                break

            current = self.downloaded
            dt = max(1e-6, now - last_sample)
            instant = (current - last_bytes) / dt
            last_bytes = current
            last_sample = now
            self._speed_ewma = instant if self._speed_ewma == 0 else 0.6 * self._speed_ewma + 0.4 * instant

            if self._controller is not None:
                sample = self._controller.tick(instant, now)
                if sample.target != self._sched.target:
                    self._sched.set_target(sample.target)
                self._spawn(sample.target)

            if now - last_journal >= self.journal_interval:
                self._save_journal()
                last_journal = now
            if now - last_progress >= self.progress_interval:
                self._emit_progress()
                last_progress = now

        self._sched.request_stop()
        for worker in list(self._workers):
            worker.join(timeout=5.0)

        error = self._sched.error
        cancelled = self._cancel.is_set()
        self._save_journal()
        try:
            if self._fd is not None:
                os.fsync(self._fd)
        except OSError:
            pass
        self._close_fd()

        if error is not None:
            if isinstance(error, (ParallelRefused, RangeUnsupported)):
                raise error
            raise error
        if cancelled:
            return "cancelled"
        if self._probe.length is not None and self.downloaded + self._resumed_from != self._probe.length:
            missing = self._probe.length - (self.downloaded + self._resumed_from)
            raise HttpError(f"incomplete download, {missing} bytes missing")
        return "complete"

    def _spawn(self, target: int) -> None:
        assert self._sched is not None
        needed = target - self._sched.alive_workers
        for _ in range(max(0, needed)):
            with self._sched.cv:
                if self._sched.stop or self._sched.error is not None:
                    return
                self._sched.alive_workers += 1
            worker = threading.Thread(target=self._worker, name="idm-worker", daemon=True)
            self._workers.append(worker)
            worker.start()

    # ------------------------------------------------------------------ probe
    def _probe_or_resume(self) -> ProbeResult:
        return probe(self.url, self.headers, timeout=self.connect_timeout)

    def _resume_or_plan(self, info: ProbeResult) -> tuple[list[Chunk], int]:
        meta = self.journal.load() if self.resume else None
        if self._can_resume(meta, info):
            chunks = [
                Chunk(start=c["start"], end=c["end"], progress=c["progress"], done=c["done"])
                for c in meta["chunks"]
            ]
            resumed = sum(
                (c.end - c.start) if c.done else (c.progress - c.start) for c in chunks
            )
            with self._stats_lock:
                self._downloaded = 0
            return chunks, resumed

        if not self.resume:
            self.journal.delete()
            try:
                os.unlink(self.part)
            except OSError:
                pass

        if info.length is None or not info.accept_ranges:
            return [Chunk(start=0, end=None if info.length is None else info.length)], 0

        length = info.length
        if self.adaptive:
            parts = chunk_count_for(length, self.controller_config.initial_connections, self._eff_min_chunk)
        else:
            parts = chunk_count_for(length, self.fixed_connections or 1, self._eff_min_chunk)
        return plan_chunks(length, parts), 0

    def _choose_min_chunk(self, length: int | None) -> int:
        """Small files get smaller chunks so more connections are usable;
        large files keep big chunks to avoid request overhead."""
        if not self.auto_min_chunk or not length:
            return self.min_chunk_size
        return min(self.min_chunk_size, max(64 * 1024, length // 32))

    def _can_resume(self, meta: dict | None, info: ProbeResult) -> bool:
        if not meta or not self.resume or info.length is None or not info.accept_ranges:
            return False
        if meta.get("length") != info.length:
            return False
        if meta.get("validator") != info.validator:
            return False
        if not os.path.exists(self.part) or os.path.getsize(self.part) != info.length:
            return False
        chunks = meta.get("chunks")
        if not isinstance(chunks, list) or not chunks:
            return False
        try:
            consumed = sum(1 for c in chunks if c.get("done"))
            return consumed >= 0
        except (TypeError, KeyError):
            return False

    def _open_fd(self, length: int | None) -> None:
        flags = os.O_RDWR | os.O_CREAT
        fd = os.open(self.part, flags, 0o644)
        if length is not None:
            try:
                if os.fstat(fd).st_size != length:
                    os.ftruncate(fd, length)
                    try:
                        os.posix_fallocate(fd, 0, length)
                    except OSError:
                        pass
            except OSError:
                os.close(fd)
                raise
        self._fd = fd

    def _close_fd(self) -> None:
        if self._fd is not None:
            try:
                os.close(self._fd)
            finally:
                self._fd = None

    # ----------------------------------------------------------------- worker
    def _worker(self) -> None:
        assert self._sched is not None and self._probe is not None
        session = Session(
            self._probe.url,
            self.headers,
            timeout=self.read_timeout,
            connect_timeout=self.connect_timeout,
        )
        try:
            while True:
                chunk = self._sched.acquire()
                if chunk is None:
                    return
                try:
                    self._download_chunk(session, chunk)
                    self._sched.finish(chunk)
                except Cancelled:
                    self._sched.finish(chunk, completed=False)
                    return
                except (ParallelRefused, RangeUnsupported) as exc:
                    self._sched.finish(chunk, error=exc)
                    return
                except Exception as exc:  # noqa: BLE001 - surface any transport failure
                    self._sched.finish(chunk, error=exc)
                    return
        finally:
            session.close()
            self._sched.worker_exit()

    def _download_chunk(self, session: Session, chunk: Chunk) -> None:
        attempts = 0
        while True:
            try:
                self._stream(session, chunk)
                return
            except (Cancelled, ParallelRefused, RangeUnsupported):
                raise
            except (HttpError, OSError, http.client.HTTPException) as exc:
                attempts += 1
                if attempts > self.max_retries:
                    raise
                session.close()
                time.sleep(min(2.0, 0.15 * (2 ** attempts)))

    def _stream(self, session: Session, chunk: Chunk) -> None:
        assert self._fd is not None
        if self._use_range:
            pos = chunk.progress
            resp = session.request_range(pos, chunk.end)
        else:
            # No Range support: always a single full stream from byte 0.
            pos = 0
            chunk.progress = 0
            resp = session.request_range(None, None)
        try:
            while True:
                if self._cancel.is_set() or (self._sched and self._sched.stop):
                    raise Cancelled()
                end = chunk.end  # may be shrunk by the scheduler at any time
                if end is not None:
                    remaining = end - pos
                    if remaining <= 0:
                        return
                    want = min(self.buffer_size, remaining)
                else:
                    want = self.buffer_size
                data = resp.read(want)
                if not data:
                    break
                os.pwrite(self._fd, data, pos)
                pos += len(data)
                chunk.progress = pos
                with self._stats_lock:
                    self._downloaded += len(data)
                if end is not None and pos >= end:
                    return
            if self._use_range and chunk.end is not None and pos < chunk.end:
                raise HttpError("connection closed before end of range")
        finally:
            try:
                resp.close()
            except Exception:  # noqa: BLE001 - closing a broken socket must not mask errors
                pass

    # ------------------------------------------------------------- bookkeeping
    def _save_journal(self) -> None:
        if self._sched is None or self._probe is None:
            return
        self.journal.save(
            {
                "version": JOURNAL_VERSION,
                "url": self._probe.url,
                "length": self._probe.length,
                "validator": self._probe.validator,
                "chunks": self._sched.snapshot(),
            }
        )

    def _emit_progress(self) -> None:
        if self.progress_cb is None or self._sched is None or self._probe is None:
            return
        total = self._probe.length
        downloaded = self.downloaded + self._resumed_from
        speed = self._speed_ewma
        eta = None
        if total and speed > 0:
            eta = max(0.0, (total - downloaded) / speed)
        snapshot = Progress(
            downloaded=downloaded,
            total=total,
            speed=speed,
            eta=eta,
            connections=self._sched.alive_workers,
            chunks_done=self._sched.done_chunks(),
            chunks_total=len(self._sched.all_chunks),
        )
        try:
            self.progress_cb(snapshot)
        except Exception:  # noqa: BLE001 - never let UI code kill a download
            pass

    @staticmethod
    def _sha256(path: str) -> str:
        import hashlib

        digest = hashlib.sha256()
        with open(path, "rb") as fh:
            for block in iter(lambda: fh.read(1024 * 1024), b""):
                digest.update(block)
        return digest.hexdigest()

    # --------------------------------------------------------------- reporting
    @property
    def controller_history(self) -> list[ControllerSample]:
        return self._controller.history if self._controller else []
