"""Run with python3 scripts/verify/test_rime_migration.py. No user data required."""
import base64
import gzip
import importlib.util
import os
from pathlib import Path
import shutil
import subprocess
import tempfile
import unittest
from unittest.mock import patch

script = Path(__file__).resolve().parents[1] / "migrate-rime-selections.py"
spec = importlib.util.spec_from_file_location("migrate", script)
migration = importlib.util.module_from_spec(spec)
spec.loader.exec_module(migration)


class MigrationTest(unittest.TestCase):
    def setUp(self):
        temp = tempfile.TemporaryDirectory()
        self.addCleanup(temp.cleanup)
        self.root = Path(temp.name)
        self.backup = {"kind": "feelime-userdata", "version": 2, "userdb": {"rime": {}}}

    def test_declared_layout_and_capacity(self):
        self.backup["settings"] = {"feelime_engine": {"dp_scheme": "ziguang"}}
        with patch.object(migration, "export", return_value=[
                ("天启", ["tian", "qi"], 500), ("天气", ["tian", "qi"], 1)]):
            result = migration.convert(self.backup, None, self.root)
            scores = {key: int(score) & 0xffffffff for key, score in result["entries"]}
            self.assertEqual({"pinyin|tianqi|天启": 32768, "double_pinyin_ziguang|tfqi|天启": 32768,
                              "pinyin|tianqi|天气": 1024, "double_pinyin_ziguang|tfqi|天气": 1024}, scores)
            original = [["pinyin|tianqi|天启", "1024"]]
            original.extend([f"kb_{i}|ni|你", "1024"] for i in range(migration.LIMIT - 2))
            self.backup["userdb"]["feelime"] = original
            result = migration.convert(self.backup, None, self.root)
            self.assertEqual(["double_pinyin_ziguang|tfqi|天启"], [row[0] for row in result["entries"]])
            original.extend(result["entries"])
            with self.assertRaises(migration.MigrationError):
                migration.convert(self.backup, None, self.root)

    def test_rejects_invalid_paths_and_manifests(self):
        for i, name in enumerate(["../file", "nested/000001.ldb", "MANIFEST-000001"]):
            directory = self.root / str(i)
            directory.mkdir()
            files = {"luna_pinyin.userdb/CURRENT": base64.b64encode(b"../other\n").decode(),
                     "luna_pinyin.userdb/" + name: ""}
            with self.assertRaises(migration.MigrationError):
                migration.unpack(files, "luna_pinyin", directory)

    @unittest.skipUnless(shutil.which("rime_dict_manager"), "requires librime-bin")
    def test_real_rime_export(self):
        (self.root / "seed").write_text("天启\ttian qi\t3\n天\ttian\t1\nABC\ta b c\t2\n", encoding="utf-8")
        subprocess.run(["rime_dict_manager", "-i", "luna_pinyin", "seed"], cwd=self.root,
                       env={**os.environ, "HOME": str(self.root), "TMPDIR": str(self.root)}, check=True)
        db = self.root / "luna_pinyin.userdb"
        for f in db.iterdir():
            if f.name in ("LOCK", "LOG", "LOG.old"):
                continue
            data = f.read_bytes()
            self.backup["userdb"]["rime"][str(f.relative_to(self.root))] = (
                {"gz": base64.b64encode(gzip.compress(data)).decode()} if f.name != "CURRENT"
                else base64.b64encode(data).decode())
        work = self.root / "work"
        work.mkdir()
        result = migration.convert(self.backup, ["pinyin", "t9"], work)
        self.assertEqual({"pinyin|tianqi|天启", "pinyin|tian|天", "t9|842674|天启"},
                         {k for k, _ in result["entries"]})


if __name__ == "__main__":
    unittest.main()
