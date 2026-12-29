"""首次打开设置时下载日语词库。仅限持锁的专用 AVD，会清空调试包数据。

在仓库根目录执行，指定 FEELIME_ADB_SERIAL 和 --reset-debug-app。
使用 adb reverse 连接只监听本机的测试源，无需公网。与其他设备脚本
一样，调用方须先持有 /tmp/feelime-gate-<serial>.lock。
"""
import argparse
import hashlib
import http.server
from pathlib import Path
import re
import sys
import threading
import time

sys.path.insert(0, str(Path(__file__).resolve().parents[1]))
import device_verify as dev
import fv_common as shared


class Mirror(http.server.BaseHTTPRequestHandler):
    corrupt = True
    data = Path("app/src/main/assets/engine-data/mozc/mozc.data").read_bytes()

    def do_GET(self):
        if self.path != "/mozc.data":
            self.send_error(404)
            return
        self.send_response(200)
        self.send_header("Content-Length", str(len(self.data)))
        self.end_headers()
        if self.corrupt:
            self.wfile.write(bytes([self.data[0] ^ 1]) + self.data[1:])
        else:
            self.wfile.write(self.data)


def settings(expression):
    return dev.devtools_eval_target("settings", expression)


def expect_status(expected):
    deadline = time.monotonic() + 60
    while time.monotonic() < deadline:
        current = settings("call('japaneseStatus')")
        if current == expected:
            return
        time.sleep(0.5)
    raise AssertionError(f"expected {expected}, got {current}")


def download():
    settings("window.FeelimeSettings.showPage('keyboards'); true")
    time.sleep(1)
    assert settings("document.querySelector('#kbMode_japanese').closest('.keyboard-choice-row')"
                    ".querySelector(':scope > button').click(); true")
    assert settings("document.querySelector('#kbConfirmMessage').textContent.includes('18 MiB')")
    assert settings("document.querySelector('#transferSource').value === 'auto'")
    settings("document.querySelector('#transferSource').value = 'custom'; document.querySelector('#kbConfirmOk').click(); true")


def verify(port):
    pkg = dev.PKG
    assert "Success" in dev.shell(f"pm clear {pkg}")
    assert shared.launch_settings()
    expect_status("missing")
    settings("call('setAsrEngine','default'); true")
    time.sleep(1)
    settings(f"call('setModelDownloadSource','custom','http://127.0.0.1:{port}/'); true")
    time.sleep(1)
    download()
    expect_status("error")
    Mirror.corrupt = False
    download()
    expect_status("ready")
    digest = hashlib.sha256(Mirror.data).hexdigest()
    assert dev.shell(f"run-as {pkg} sha256sum files/models/mozc/mozc.data").startswith(digest)
    assert dev.shell(f"run-as {pkg} ls files/models/mozc/INSTALL.json").strip().endswith("INSTALL.json")
    dev.shell(f"am force-stop {pkg}")
    assert shared.launch_settings()
    expect_status("ready")
    settings("call('setModelDownloadSource','auto',''); true")
    print("PASS Japanese settings download, corruption rejection, retry, SHA-256 and restart")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("--reset-debug-app", action="store_true", required=True)
    parser.parse_args()
    if not re.fullmatch(r"emulator-\d+", dev.SERIAL) or not re.fullmatch(r"com\.feelime\.ime\.dev\d*", dev.PKG):
        raise SystemExit("Only disposable emulator debug installs are supported")
    if not __debug__ or dev.shell("getprop ro.kernel.qemu").strip() != "1":
        raise SystemExit("Requires assertions and an Android emulator")
    with http.server.ThreadingHTTPServer(("127.0.0.1", 0), Mirror) as host:
        port = f"tcp:{host.server_port}"
        dev.adb("reverse", "--no-rebind", port, port)
        threading.Thread(target=host.serve_forever, daemon=True).start()
        try:
            verify(host.server_port)
        finally:
            host.shutdown()
            dev.adb("reverse", "--remove", port)


if __name__ == "__main__":
    main()
