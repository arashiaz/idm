"""Adaptive concurrency control (reference implementation).

Why this exists: the number of parallel connections that maximises throughput
depends on the server (per-connection throttle? range support?) and on the
network (latency, loss, radio state). A fixed number is wrong in at least one of
those cases, so we measure and adapt.

The search is an explicit hill climb rather than a pure gain test, because a
throughput *gain* only means something after the width changed:

  * steady state  -> probe one connection wider (once, then measure)
  * right after a widening the next window is a *settle* window: a fresh socket
    still pays for DNS/TLS, so its first window under-reports and judging it made
    the climb stall below the cap
  * after the settle -> keep the new width if throughput improved measurably,
                        otherwise revert to the width that was fastest and wait
  * a sudden collapse -> shrink immediately and adopt the new reality

The controller is pure logic: no I/O, no threads, time is passed in. The Kotlin
port in `android/core` follows the same rules line by line.
"""
from __future__ import annotations

import time
from dataclasses import dataclass


@dataclass
class ControllerConfig:
    min_connections: int = 1
    max_connections: int = 8
    initial_connections: int = 3
    window_seconds: float = 0.3
    # A window must beat the previous one by this fraction for a probe to be kept.
    gain_threshold: float = 0.05
    # A gain this large means the server scales linearly: jump two connections.
    aggressive_gain: float = 0.25
    # A collapse this large (e.g. cell handover) shrinks immediately.
    drop_threshold: float = 0.15
    # How long to stop probing after a probe failed.
    cooldown_windows_after_drop: int = 5
    # Steady windows to wait before probing again; 1 = probe at the next window.
    probe_every_windows: int = 1
    # Ignore the first window: connection setup and TLS skew the numbers.
    warmup_windows: int = 1
    # Windows to skip after widening: same reason, one connection at a time.
    settle_windows: int = 1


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
        self._previous_width = self.target
        self._pending_evaluation = False
        self._settle = 0
        # Start ready to probe so the first steady window can explore.
        self._since_probe = self.cfg.probe_every_windows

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

        if self._settle > 0:
            # Keep _prev_avg: the comparison that follows must be settled window
            # against the pre-probe steady state, not against a diluted one.
            self._settle -= 1
            return ControllerSample(self.target, avg, None, "settle")

        gain = None if not self._prev_avg else (avg / self._prev_avg - 1.0)
        action = self._decide(avg, gain)
        self._prev_avg = avg
        sample = ControllerSample(self.target, avg, gain, action)
        self.history.append(sample)
        return sample

    def freeze(self, target: int) -> None:
        """Pin the target (used when the server refuses parallelism)."""
        self.target = max(1, min(target, self.cap))
        self._best_target = self.target
        self._previous_width = self.target
        self._pending_evaluation = False
        self._settle = 0
        self._cooldown = self.cfg.cooldown_windows_after_drop

    # ----------------------------------------------------------------- private
    def _decide(self, avg: float, gain: float | None) -> str:
        if avg > self._best_avg:
            self._best_avg = avg
            self._best_target = self.target

        if self._pending_evaluation:
            self._pending_evaluation = False
            if gain is not None and gain > self.cfg.gain_threshold:
                # The wider width pays off: keep it and keep climbing.
                self._best_target = self.target
                self._best_avg = max(self._best_avg, avg)
                if gain > self.cfg.aggressive_gain and self.target < self.cap:
                    # Clear linear scaling (a per-connection throttle): jump two.
                    self._previous_width = self.target
                    self.target = min(self.cap, self.target + 2)
                    self._pending_evaluation = True
                    self._settle = self.cfg.settle_windows
                    return "increase"
                self._since_probe = self.cfg.probe_every_windows
                return "increase"
            # The probe did not help: go back to the width that was fastest.
            revert_to = max(self.cfg.min_connections, self._previous_width)
            if revert_to < self.target:
                self.target = revert_to
                self._cooldown = self.cfg.cooldown_windows_after_drop
                self._since_probe = 0
                return "decrease"
            return "hold"

        self._since_probe += 1

        if (
            gain is not None
            and gain < -self.cfg.drop_threshold
            and self.target > self.cfg.min_connections
            and self._best_avg > 0
        ):
            # The link got noticeably worse: shrink now, don't cling to an old best.
            self.target = max(self.cfg.min_connections, self.target - 1)
            self._best_avg = avg
            self._best_target = self.target
            self._cooldown = self.cfg.cooldown_windows_after_drop
            self._since_probe = 0
            return "decrease"

        if self._cooldown > 0:
            self._cooldown -= 1
            return "cooldown"

        if self.target < self.cap and self._since_probe >= self.cfg.probe_every_windows:
            self._previous_width = self.target
            self.target += 1
            self._since_probe = 0
            self._pending_evaluation = True
            self._settle = self.cfg.settle_windows
            return "probe"

        return "hold"
