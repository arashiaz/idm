"""Chunk planning: ranges, progress tracking and live splitting."""
from __future__ import annotations

import threading
from dataclasses import dataclass, field


@dataclass
class Chunk:
    start: int
    end: int | None  # exclusive; None means "until EOF" (unknown length)
    progress: int = 0
    done: bool = False
    _lock: threading.Lock = field(default_factory=threading.Lock, repr=False, compare=False)

    def __post_init__(self) -> None:
        if self.progress == 0:
            self.progress = self.start

    @property
    def remaining(self) -> int | None:
        if self.end is None:
            return None
        return max(0, self.end - self.progress)

    def snapshot(self) -> dict:
        return {"start": self.start, "end": self.end, "progress": self.progress, "done": self.done}

    def shrink(self, new_end: int) -> "Chunk | None":
        """Trim this chunk so its tail can be downloaded by another worker.

        Safe to call while a worker is streaming: the worker re-reads ``end``
        before every read and stops once ``progress`` reaches it. A worker may
        write at most one buffer past the new boundary (identical bytes at the
        same offsets), which is harmless with positional writes.
        """
        with self._lock:
            if self.end is None or new_end <= self.progress or new_end >= self.end:
                return None
            tail = Chunk(start=new_end, end=self.end)
            self.end = new_end
            return tail


def plan_chunks(length: int, parts: int) -> list[Chunk]:
    """Split ``length`` into ``parts`` contiguous, roughly equal chunks."""
    parts = max(1, min(parts, max(1, length)))
    base = length // parts
    chunks: list[Chunk] = []
    offset = 0
    for i in range(parts):
        size = base + (1 if i < length % parts else 0)
        chunks.append(Chunk(start=offset, end=offset + size))
        offset += size
    return chunks


def chunk_count_for(length: int, target_connections: int, min_chunk: int) -> int:
    """Do not create more chunks than the size allows; tiny files stay single."""
    if length <= min_chunk:
        return 1
    by_size = max(1, length // min_chunk)
    return max(1, min(target_connections, by_size))
