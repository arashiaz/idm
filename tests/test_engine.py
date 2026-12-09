"""Behavioural tests for the download engine.

Run with:  python3 -m unittest discover -s tests -v
"""
from __future__ import annotations

import hashlib
import os
import shutil
import tempfile
import threading
import time
import unittest

from core.engine import Downloader
from tools.throttle_server import serve

KB = 1024


class EngineTestCase(unittest.TestCase):
    def setUp(self) -> None:
        self.tmp = tempfile.mkdtemp(prefix="idm-test-")
        self.addCleanup(shutil.rmtree, self.tmp, True)
        self._servers = []

    def tearDown(self) -> None:
        for handle in self._servers:
            try:
                handle.stop()
            except Exception:  # noqa: BLE001 - already stopped
                pass

    # ------------------------------------------------------------------ helpers
    def server(self, **kwargs):
        handle = serve(**kwargs)
        self._servers.append(handle)
        return handle

    def dest(self, name: str = "out.bin") -> str:
        return os.path.join(self.tmp, name)

    def assert_payload(self, path: str, payload: bytes) -> None:
        with open(path, "rb") as fh:
            data = fh.read()
        self.assertEqual(len(data), len(payload))
        self.assertEqual(hashlib.sha256(data).hexdigest(), hashlib.sha256(payload).hexdigest())

    def download(self, handle, name="out.bin", **kwargs):
        return Downloader(handle.url, self.dest(name), **kwargs).run()


class IntegrityTests(EngineTestCase):
    def test_single_connection_download(self):
        handle = self.server(size=512 * KB, seed=1)
        result = self.download(handle, fixed_connections=1)
        self.assertEqual(result.state, "complete")
        self.assert_payload(result.path, handle.cfg.payload)
        self.assertFalse(os.path.exists(self.dest() + ".part"))
        self.assertFalse(os.path.exists(self.dest() + ".idmmeta"))

    def test_adaptive_download_uses_more_than_one_connection(self):
        handle = self.server(size=2 * 1024 * KB, rate=200 * KB, seed=2)
        result = self.download(handle, max_connections=6)
        self.assert_payload(result.path, handle.cfg.payload)
        self.assertGreaterEqual(result.peak_connections, 2)

    def test_tiny_file_stays_single_connection(self):
        handle = self.server(size=64 * KB, seed=3)
        result = self.download(handle, max_connections=8)
        self.assert_payload(result.path, handle.cfg.payload)
        self.assertEqual(result.peak_connections, 1)

    def test_unknown_length_stream(self):
        handle = self.server(size=192 * KB, seed=4, chunked=True)
        result = self.download(handle, max_connections=4)
        self.assert_payload(result.path, handle.cfg.payload)
        self.assertEqual(result.peak_connections, 1)


class SpeedTests(EngineTestCase):
    def test_adaptive_beats_single_connection_on_throttled_server(self):
        handle = self.server(size=2 * 1024 * KB, rate=256 * KB, seed=5)
        single = self.download(handle, name="single.bin", fixed_connections=1)
        adaptive = self.download(handle, name="adaptive.bin", max_connections=8)

        self.assert_payload(single.path, handle.cfg.payload)
        self.assert_payload(adaptive.path, handle.cfg.payload)
        self.assertLess(
            adaptive.seconds,
            0.6 * single.seconds,
            f"adaptive took {adaptive.seconds:.2f}s vs single {single.seconds:.2f}s",
        )
        self.assertGreaterEqual(adaptive.peak_connections, 3)


class ResumeTests(EngineTestCase):
    def _start_and_cancel(self, handle, target_fraction=0.35, **kwargs):
        downloader = Downloader(handle.url, self.dest(), **kwargs)
        result: dict = {}

        def run():
            result["value"] = downloader.run()

        thread = threading.Thread(target=run, daemon=True)
        thread.start()
        deadline = time.monotonic() + 20
        length = handle.cfg.length
        while time.monotonic() < deadline:
            if downloader.downloaded >= length * target_fraction:
                break
            time.sleep(0.02)
        downloader.cancel()
        thread.join(timeout=15)
        self.assertIn("value", result, "run() did not return after cancel")
        return result["value"]

    def test_resume_after_cancel_keeps_partial_data(self):
        handle = self.server(size=1536 * KB, rate=300 * KB, seed=6)
        cancelled = self._start_and_cancel(handle, max_connections=4)
        self.assertEqual(cancelled.state, "cancelled")
        self.assertTrue(os.path.exists(self.dest() + ".part"))
        self.assertTrue(os.path.exists(self.dest() + ".idmmeta"))

        served_before = handle.stats["bytes_served"]
        resumed = Downloader(handle.url, self.dest(), max_connections=4).run()
        self.assertEqual(resumed.state, "complete")
        self.assertGreater(resumed.resumed_from, 0)
        self.assert_payload(resumed.path, handle.cfg.payload)

        # A real resume must not re-fetch the whole file.
        served_total = handle.stats["bytes_served"]
        self.assertLess(served_total, served_before + handle.cfg.length * 1.4)

    def test_changed_etag_invalidates_partial_download(self):
        handle = self.server(size=1024 * KB, rate=200 * KB, seed=7)
        port = handle._server.server_address[1]  # noqa: SLF001 - test-only introspection
        cancelled = self._start_and_cancel(handle, max_connections=4)
        self.assertEqual(cancelled.state, "cancelled")

        handle.stop()
        self._servers.remove(handle)
        replacement = serve(
            size=1024 * KB,
            rate=200 * KB,
            seed=999,  # different content -> different ETag
            port=port,
        )
        self._servers.append(replacement)
        self.assertEqual(replacement.url, handle.url)

        resumed = Downloader(replacement.url, self.dest(), max_connections=4).run()
        self.assertEqual(resumed.state, "complete")
        self.assertEqual(resumed.resumed_from, 0)
        self.assert_payload(resumed.path, replacement.cfg.payload)

    def test_cancel_before_start_returns_cancelled(self):
        handle = self.server(size=256 * KB, seed=8)
        downloader = Downloader(handle.url, self.dest())
        downloader.cancel()
        result = downloader.run()
        self.assertEqual(result.state, "cancelled")


class FallbackTests(EngineTestCase):
    def test_server_that_advertises_ranges_but_ignores_them(self):
        handle = self.server(size=256 * KB, seed=9, lie_after_probe=True)
        result = self.download(handle, max_connections=4)
        self.assertEqual(result.state, "complete")
        self.assertIsNotNone(result.fallback_reason)
        self.assert_payload(result.path, handle.cfg.payload)

    def test_429_when_parallel_falls_back_to_single_connection(self):
        handle = self.server(size=1024 * KB, rate=1024 * KB, seed=10, max_concurrent=2)
        result = self.download(handle, fixed_connections=4)
        self.assertEqual(result.state, "complete")
        self.assertIsNotNone(result.fallback_reason)
        self.assertIn("429", result.fallback_reason or "")
        self.assert_payload(result.path, handle.cfg.payload)

    def test_long_retry_on_dropped_connection(self):
        handle = self.server(size=512 * KB, seed=11, drop_after=128 * KB)
        result = self.download(handle, fixed_connections=1, max_retries=6)
        self.assertEqual(result.state, "complete")
        self.assert_payload(result.path, handle.cfg.payload)


if __name__ == "__main__":
    unittest.main()
