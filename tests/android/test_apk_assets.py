# SPDX-License-Identifier: GPL-3.0-or-later

import importlib.util
from pathlib import Path
import subprocess
import tempfile
import unittest
from unittest.mock import patch
from zipfile import ZipFile


CHECKOUT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location(
    "tv_assets", CHECKOUT / "android/tv-build/assets.py")
assets = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(assets)

RESOURCE_DUMP = """+Binary APK
Package name=org.stktvkids.game.devsigned id=7f
  type raw id=02 entryCount=2
    resource 0x7f020000 raw/tv_controller
      () (file) res/a0.html
    resource 0x7f020001 raw/tv_controller_transport
      () (file) res/b1.js
  type string id=03 entryCount=1
    resource 0x7f030000 string/app_name
      () "SuperTuxKart TV Kids"
"""


class ControllerApkTest(unittest.TestCase):
    def setUp(self):
        resource = assets.controller_resources(CHECKOUT)
        self.debug = {"res/raw/" + name: data for name, data in resource.items()}
        self.release = {
            "res/a0.html": resource["tv_controller.html"],
            "res/b1.js": resource["tv_controller_transport.js"],
        }
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.archive = Path(scratch.name) / "controller.apk"

    def verify(self, entries, aapt2=None):
        with ZipFile(self.archive, "w") as apk:
            for path, data in entries.items():
                apk.writestr(path, data)
        with ZipFile(self.archive) as apk:
            assets.verify_controller_resources(apk, self.archive, CHECKOUT, aapt2)

    def test_debug_paths(self):
        dump = RESOURCE_DUMP.replace("res/a0.html", "res/raw/tv_controller.html").replace(
            "res/b1.js", "res/raw/tv_controller_transport.js")
        with patch.object(assets.subprocess, "run", return_value=self.dump(dump)):
            self.verify(self.debug, "aapt2")
        self.verify(self.debug)

    def test_shortened_paths(self):
        with patch.object(assets.subprocess, "run",
                          return_value=self.dump(RESOURCE_DUMP)) as run:
            self.verify(self.release, "/sdk/aapt2")
            self.assertEqual(run.call_args.args[0],
                             ["/sdk/aapt2", "dump", "resources", str(self.archive)])

    def test_missing_aapt2_falls_back_to_exact_content(self):
        self.verify(self.release)
        with patch.object(assets.subprocess, "run", side_effect=FileNotFoundError):
            self.verify(self.release, "/sdk/aapt2")

    def test_mapped_tampering_cannot_be_hidden_by_an_unmapped_copy(self):
        for label, path in (("raw/tv_controller", "res/a0.html"),
                            ("raw/tv_controller_transport", "res/b1.js")):
            with self.subTest(label=label):
                tampered = {**self.release, **self.debug}
                original = tampered[path]
                tampered[path] = bytes([original[0] ^ 1]) + original[1:]
                with patch.object(assets.subprocess, "run",
                                  return_value=self.dump(RESOURCE_DUMP)):
                    with self.assertRaisesRegex(ValueError, f"{label} .*{path}"):
                        self.verify(tampered, "aapt2")

    def test_missing_mapped_file_and_missing_resource_name(self):
        with patch.object(assets.subprocess, "run",
                          return_value=self.dump(RESOURCE_DUMP)):
            with self.assertRaisesRegex(ValueError, r"raw/tv_controller_transport .*res/b1.js"):
                self.verify({"res/a0.html": self.release["res/a0.html"]}, "aapt2")
        dump = RESOURCE_DUMP.replace("raw/tv_controller_transport", "raw/other")
        with patch.object(assets.subprocess, "run", return_value=self.dump(dump)):
            with self.assertRaisesRegex(ValueError, "Missing LAN controller resource mapping"):
                self.verify(self.release, "aapt2")

    def test_failed_aapt2_dump_does_not_use_fallback(self):
        failure = subprocess.CompletedProcess([], 1, "", "invalid resource table")
        with patch.object(assets.subprocess, "run", return_value=failure):
            with self.assertRaisesRegex(ValueError, "AAPT2 resource dump failed"):
                self.verify(self.release, "aapt2")

    def test_fallback_rejects_tampering_or_missing_contents(self):
        for entries in ({**self.release, "res/a0.html": b"altered"},
                        {**self.release, "res/b1.js": b"altered"},
                        {"assets/a0.html": self.release["res/a0.html"]}):
            with self.subTest(entries=list(entries)):
                with self.assertRaisesRegex(ValueError, "no SHA-256 match"):
                    self.verify(entries)
        tampered = {**self.debug, **self.release, "res/raw/tv_controller.html": b"altered"}
        with self.assertRaisesRegex(ValueError, "raw/tv_controller.html"):
            self.verify(tampered)

    @staticmethod
    def dump(output):
        return subprocess.CompletedProcess([], 0, output, "")


if __name__ == "__main__":
    unittest.main()
