"""Check the physical-device reset guard without contacting a device."""
import os
import unittest
from unittest.mock import patch

with patch.dict(os.environ, {"FEELIME_ADB_SERIAL": "test-device", "FEELIME_PKG": "com.feelime.ime.dev2"}):
    import device_verify as d


class DeviceNoResetTest(unittest.TestCase):
    @patch.dict(os.environ, {"FEELIME_DEVICE_NO_APP_RESET": "1"})
    def test_reset_commands_never_reach_adb(self):
        with patch.object(d.subprocess, "run") as run:
            for command in ["am force-stop com.feelime.ime.dev2", "pm clear com.feelime.ime.dev2"]:
                with self.assertRaises(RuntimeError):
                    d.adb("shell", command)
            with self.assertRaises(RuntimeError):
                d.app_hard_reset()
            run.assert_not_called()

    @patch.dict(os.environ, {"FEELIME_DEVICE_NO_APP_RESET": "1"})
    def test_readonly_commands_still_work(self):
        with patch.object(d.subprocess, "run") as run:
            run.return_value.stdout = b"ok"
            run.return_value.stderr = b""
            self.assertEqual(b"ok", d.adb("shell", "getprop ro.product.model"))
            run.assert_called_once()


if __name__ == "__main__":
    unittest.main()
