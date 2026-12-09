"""Adaptive concurrency control.

Why this exists: the number of parallel connections that maximises throughput
depends on the server (per-connection throttle? range support?) and on the
network (latency, loss, radio state). A fixed number is wrong in at least one
of those cases, so we measure and adapt with a small AIMD-style loop:

  * every window, compare throughput with the previous window
  * a clear win  -> add a connection (aggressive ramp when the gain is large,
                    because a throttled server scales linearly)
  * no real win  -> go back to the best known width and stop probing for a while
  * a loss       -> go back to the best known width immediately

The controller is pure logic: no I/O, no threads. Same rules can be ported to
Kotlin unchanged.
"""
from __future__ import annotations

import time
from dataclasses import dataclass, field


@dataclass
class ControllerConfig:
    min_connections: int = 1
    max_connections: int = 8
    initial_connections: int = 3
    window_seconds: float = 0.3
    # A window must beat the previous one by this fraction to justify a new
    # connection. Below it we treat the link as saturated.
    gain_threshold: float = 0.05
    # Gain above this means "clearly scaling" -> ramp faster.
    aggressive_gain: float = 0.25
    cooldown_windows_after_drop: int = 5
    # A one-step probe is retried at most this often once we look saturated.
    probe_every_windows: int = 5
    # Ignore the first window: connection setup and TLS skew the numbers.
    warmup_windows: int = 1


@dataclass
class ControllerSample:
    target: int
    throughput: float
    gain: float | None
    action: str


class AdaptiveController:
    def __init__(self, config: ControllerConfig | None = None, max_available: int | None = None):
        self.cfg = config or ControllerConfig()
        cap = min(self.cfg.max_connections, max_available or self.cfg.max_connections)
        self.cap = max(1, cap)
        self.target = max(1, min(self.cfg.initial_connections, self.cap))
        self.history: list[ControllerSample] = []
        self._window_start: float | None = None
        self._acc = 0.0
        self._count = 0
        self._prev_avg: float | None = None
        self._best_avg = 0.0
        self._best_target = self.target
        self._windows = 0
        self._cooldown = 0
        self._since_probe = 0

    # ------------------------------------------------------------------ public
    def tick(self, throughput: float, now: float | None = None) -> ControllerSample:
        """Feed an instantaneous throughput sample (bytes/s); returns the target."""
        now = time.monotonic() if now is None else now
        if self._window_start is None:
            self._window_start = now
        self._acc += throughput
        self._count += 1
        if now - self._window_start < self.cfg.window_seconds:
            return ControllerSample(self.target, throughput, None, "hold")

        avg = self._acc / max(1, self._count)
        self._acc = 0.0
        self._count = 0
        self._window_start = now
        self._windows += 1

        if self._windows <= self.cfg.warmup_windows:
            self._prev_avg = avg
            return ControllerSample(self.target, avg, None, "warmup")

        gain = None if not self._prev_avg else (avg / self._prev_avg - 1.0)
        action = self._decide(avg, gain)
        self._prev_avg = avg
        sample = ControllerSample(self.target, avg, gain, action)
        self.history.append(sample)
        return sample

    def freeze(self, target: int) -> None:
        """Pin the target (used when the server refuses parallelism)."""
        self.target = max(1, min(target, self.cap))

    # ----------------------------------------------------------------- private
    def _decide(self, avg: float, gain: float | None) -> str:
        if avg > self._best_avg:
            self._best_avg = avg
            self._best_target = self.target

        self._since_probe += 1
        if self._cooldown > 0:
            self._cooldown -= 1
            return "cooldown"

        if gain is not None and gain > self.cfg.gain_threshold and self.target < self.cap:
            step = 2 if gain > self.cfg.aggressive_gain else 1
            self.target = min(self.cap, self.target + step)
            return "increase"

        if gain is not None and gain <= self.cfg.gain_threshold and self.target > self.cfg.min_connections:
            # Saturated: fall back to the width that was actually fastest.
            new_target = max(self.cfg.min_connections, min(self._best_target, self.cap))
            if new_target < self.target:
                self.target = new_target
                self._cooldown = self.cfg.cooldown_windows_after_drop
                self._since_probe = 0
                return "decrease"

        if self.target < self.cap and self._best_avg > 0 and self._since_probe >= self.cfg.probe_every_windows:
            # Periodic one-step probe in case the network improved.
            self.target += 1
            self._since_probe = 0
            self._cooldown = 2
            return "probe"

        return "hold"
