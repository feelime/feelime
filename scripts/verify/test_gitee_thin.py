"""Offline release policy tests. Never access a repository or real credentials."""
import importlib.util
from pathlib import Path
import unittest
from unittest.mock import patch

spec = importlib.util.spec_from_file_location("mirror", Path(__file__).parents[1] / "publish-gitee-thin.py")
m = importlib.util.module_from_spec(spec)
spec.loader.exec_module(m)


def release(n, **fields):
    tag = f"v1.0.{n}"
    return dict(tag_name=tag, published_at=f"2026-01-{n:02d}", draft=False, prerelease=False,
                assets=[dict(name=f"feelime-{tag}-{kind}.apk", digest="sha256:" + "a" * 64,
                             size=20, state="uploaded", browser_download_url=f"https://example.org/{tag}/{kind}.apk")
                        for kind in ("thin", "full")]) | fields


class MirrorTests(unittest.TestCase):
    def setUp(self):
        self.keep = m.latest([release(9), release(11, draft=True), release(12, prerelease=True),
                              release(13, tag_name="v1.0.13-rc1"), release(8), release(10), release(7)])
        self.old = {"v1.0.7": release(7, id=7, body=m.MARKER), "v1.0.6": release(6, id=6, body=""),
                    "mozc": release(5, id=5, body=m.MARKER), "v1.0.8": release(8, id=8, body=m.MARKER)}
        self.api = self.enterContext(patch.object(m, "api", return_value=[
            {"id": 3, "name": m.filename("v1.0.7")}, {"id": 4, "name": m.filename("v1.0.6")},
            {"id": 5, "name": "feelime-v1.0.7-full.apk"}, {"id": 6, "name": "model.bin"}]))
        self.enterContext(patch.object(m, "gitee_releases", return_value=self.old))
        self.github = self.enterContext(patch.object(m, "github_releases", return_value=self.keep))
        self.mirror = self.enterContext(patch.object(m, "mirror"))

    def test_retention(self):
        self.assertEqual([r["tag_name"] for r in self.keep], ["v1.0.10", "v1.0.9", "v1.0.8"])
        self.assertIn("https://example.org/v1.0.10/full.apk", m.metadata(self.keep[0])[1])
        m.sync(self.keep, None, True)
        self.assertEqual(self.mirror.call_count, 3)
        self.assertEqual([c.args for c in self.api.call_args_list], [
            ("GET", "/7/attach_files"), ("DELETE", "/7/attach_files/3")])

    def test_read_only(self):
        m.sync(self.keep, None, False)
        self.mirror.assert_not_called()
        self.api.assert_called_once_with("GET", "/7/attach_files")

    def test_failed_verification_or_stale_github(self):
        for items, expected in [(self.keep[:2], None), (self.keep, "v1.0.11")]:
            with self.assertRaises(SystemExit):
                m.sync(items, None, True, expected)
        self.mirror.side_effect = [None, None, SystemExit("digest mismatch")]
        with self.assertRaises(SystemExit):
            m.sync(self.keep, None, True)
        self.api.assert_not_called()

    def test_quota_retries_newest_after_rotation(self):
        self.mirror.side_effect = [None, None, m.AttachmentQuotaExceeded(), None]
        with patch.object(m, "gitee_releases", side_effect=[self.old, {}]):
            m.sync(self.keep, None, True)
        self.api.assert_called_with("DELETE", "/7/attach_files/3")
        self.assertEqual(self.mirror.call_count, 4)
        self.assertEqual(self.mirror.call_args.args[0], self.keep[0])

    def test_quota_before_two_verified_does_not_delete(self):
        self.mirror.side_effect = m.AttachmentQuotaExceeded()
        with self.assertRaises(m.AttachmentQuotaExceeded):
            m.sync(self.keep, None, True)
        self.api.assert_not_called()

    def test_concurrent_release_blocks_deletion(self):
        self.github.return_value = [release(11), *self.keep[:2]]
        with self.assertRaises(SystemExit):
            m.sync(self.keep, None, True)
        self.api.assert_called_once_with("GET", "/7/attach_files")


if __name__ == "__main__":
    unittest.main()
