#!/usr/bin/env python3
"""CDP forward allocation must isolate devices without touching real adb."""
import importlib.util
import os
from pathlib import Path
from types import SimpleNamespace
import unittest
from unittest.mock import patch


def driver(serial, port=""):
    spec = importlib.util.spec_from_file_location("driver_" + serial, Path(__file__).with_name("device_verify.py"))
    module = importlib.util.module_from_spec(spec)
    with patch.dict(os.environ, FEELIME_ADB_SERIAL=serial, FEELIME_PKG="com.feelime.ime.dev2", FEELIME_DEVTOOLS_PORT=port):
        spec.loader.exec_module(module)
    return module


class DevtoolsPortsTest(unittest.TestCase):
    def test_devices_and_channels_reserve_distinct_ports_and_clean_up_only_their_own(self):
        allocated = []
        def run(argv, **_):
            if argv[4] == "tcp:0":
                allocated.append(str(42000 + len(allocated)))
                return SimpleNamespace(returncode=0, stdout=(allocated[-1] + "\n").encode(), stderr=b"")
            return SimpleNamespace(returncode=0, stdout=b"", stderr=b"")
        with patch("subprocess.run", side_effect=run) as command:
            a, b = driver("device_a"), driver("device_b")
            ports = [a._forward_devtools(11), a._forward_devtools(11, True),
                     b._forward_devtools(22), b._forward_devtools(22, True)]
            self.assertEqual(len(set(ports)), 4)
            self.assertEqual(a._forward_devtools(33), ports[0])
            self.assertEqual(len(allocated), 4, "PID replacement reuses the reserved port")
            command.reset_mock()
            a._cleanup_devtools_forwards()
            self.assertEqual({call.args[0][-1] for call in command.call_args_list}, {"tcp:" + p for p in ports[:2]})
            b._cleanup_devtools_forwards()

    def test_explicit_port_override_keeps_its_adjacent_settings_port(self):
        with patch("subprocess.run", return_value=SimpleNamespace(returncode=0, stdout=b"", stderr=b"")) as command:
            d = driver("explicit", "9393")
            self.assertEqual(d._forward_devtools(11), "9393")
            self.assertEqual(d._forward_devtools(11, True), "9394")
            self.assertEqual([c.args[0][4] for c in command.call_args_list], ["tcp:9393", "tcp:9394"])
            command.reset_mock()
            d._cleanup_devtools_forwards()
            command.assert_not_called()


if __name__ == "__main__":
    unittest.main()
