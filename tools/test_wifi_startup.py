"""Regression guard for the Android sender LAN watchdog's thread affinity.

A source-level guard supplements the JVM tests: a real unpinned socket and
Android StrictMode/BlockGuard require device testing.
"""
from pathlib import Path
import unittest


class WifiStartupWatchdogTest(unittest.TestCase):
    def setUp(self):
        root = Path(__file__).resolve().parents[1]
        self.code = (root / "sender/src/main/kotlin/com/udprdp/sender/StreamService.kt").read_text(encoding="utf-8")

    def test_ui_watchdog_does_not_probe_peer_route(self):
        ui_watch = self.code.split("private val sourceWatch=object:Runnable {", 1)[1].split("private val sourceBlockedSince", 1)[0]
        self.assertIn("main.postDelayed(this,250)", ui_watch)
        self.assertNotIn(".valid(", ui_watch)
        self.assertNotIn("InetAddress.getByName", ui_watch)
        self.assertIn("codecCallStartedMs", ui_watch)
        self.assertIn("UsbSenderBridge.connectionId()", ui_watch)

    def test_route_watchdog_runs_on_lifecycle_handler(self):
        self.assertIn('private val owner=HandlerThread("stream-lifecycle")', self.code)
        self.assertIn("private val handler=Handler(owner.looper)", self.code)
        watch = self.code.split("private val routeWatch=object:Runnable {", 1)[1].split("private val sourceWatch", 1)[0]
        self.assertIn("if(!active.get() || usbSession)return", watch)
        self.assertIn("if(!route.valid(target))", watch)
        self.assertIn("handler.postDelayed(this,1000L)", watch)
        self.assertNotIn("main.post", watch)
        self.assertEqual(self.code.count("handler.postDelayed(routeWatch,1000L)"), 1)
        self.assertNotIn("main.postDelayed(routeWatch", self.code)
        self.assertIn("handler.removeCallbacks(routeWatch)", self.code)
        start = self.code.split("private fun startCapture", 1)[1].split("private fun foreground", 1)[0]
        self.assertIn("mediaRoute()?.valid(host)==true", start)


if __name__ == "__main__":
    unittest.main()
