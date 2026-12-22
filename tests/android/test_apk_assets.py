# SPDX-License-Identifier: GPL-3.0-or-later

import importlib.util
from pathlib import Path
import re
import subprocess
import tempfile
import unittest
from unittest.mock import patch
import xml.etree.ElementTree as ET
from zipfile import ZIP_DEFLATED, ZIP_STORED, ZipFile


CHECKOUT = Path(__file__).resolve().parents[2]
SPEC = importlib.util.spec_from_file_location(
    "tv_assets", CHECKOUT / "android/tv-build/assets.py")
assets = importlib.util.module_from_spec(SPEC)
SPEC.loader.exec_module(assets)

MENU_PATHS = (
    "data/gui/screens/main_menu.stkgui",
    "data/gui/screens/options/options_general.stkgui",
    "data/gui/dialogs/race_paused_dialog.stkgui",
    "data/gui/dialogs/online/network_ingame_dialog.stkgui",
    "data/gui/dialogs/overworld_dialog.stkgui",
)

RESOURCE_DUMP = """\
Binary APK
Package name=com.backrt.kidskart id=7f
  type raw id=02 entryCount=2
    resource 0x7f020000 raw/tv_controller
      () (file) res/a0.html
    resource 0x7f020001 raw/tv_controller_transport
      () (file) res/b1.js
  type string id=03 entryCount=1
    resource 0x7f030000 string/app_name
      () "Mini Kart TV"
"""
TV_BADGING = """\
package: name='com.backrt.kidskart' versionCode='3' versionName='1.5'
leanback-launchable-activity: name='org.supertuxkart.stk_dbg.SuperTuxKartActivity' label='Mini Kart TV' icon='' banner='res/tv1.png'
"""
TV_RESOURCES = RESOURCE_DUMP + """\
  type drawable id=04 entryCount=1
    resource 0x7f040000 drawable/banner
      (xhdpi) (file) res/tv1.png type=PNG
      (xxhdpi) (file) res/tv2.png type=PNG
      (xxxhdpi) (file) res/tv3.png type=PNG
"""


class GentvArtworkApkTest(unittest.TestCase):
    def setUp(self):
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.archive = Path(scratch.name) / "artwork.apk"
        self.paths = {name: f"res/{index}.png" for index, name in enumerate(assets.GHCP_DRAWABLES)}

    def verify(self, omit=None, compressed=None, oversized=None):
        dump = "\n".join(f"resource 0x{0x7f020100 + index:08x} drawable/{name}\n"
                         f"  (nodpi) (file) {path} type=PNG"
                         for index, (name, path) in enumerate(self.paths.items()))
        with ZipFile(self.archive, "w") as apk:
            for name, path in self.paths.items():
                if name != omit:
                    data = bytes(assets.GHCP_IMAGE_LIMIT + 1) if name == oversized else b"image fixture"
                    apk.writestr(path, data, ZIP_DEFLATED if name == compressed else ZIP_STORED)
        with ZipFile(self.archive) as apk, patch.object(assets, "aapt_dump", return_value=dump):
            assets.verify_gentv_artwork(apk, self.archive, "aapt2")

    def test_accepts_all_artwork_with_shortened_paths(self):
        self.verify()

    def test_rejects_missing_compressed_or_oversized_artwork(self):
        name = "ghcp_card_story_mode"
        for option, message in (("omit", "Missing GHCP drawable"),
                                ("compressed", "stored uncompressed"), ("oversized", "2 MiB")):
            with self.subTest(option=option), self.assertRaisesRegex(ValueError, message):
                self.verify(**{option: name})


class TvLauncherApkTest(unittest.TestCase):
    def setUp(self):
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.archive = Path(scratch.name) / "launcher.apk"
        res = CHECKOUT / "android/src/main/res"
        self.banners = {f"res/tv{index}.png": (res / f"drawable-{density}/banner.png").read_bytes()
                        for index, density in enumerate(("xhdpi", "xxhdpi", "xxxhdpi"), 1)}

    def verify(self, badging=TV_BADGING, aapt2="aapt2"):
        with ZipFile(self.archive, "w") as apk:
            for path, data in self.banners.items():
                apk.writestr(path, data)
        outputs = [subprocess.CompletedProcess([], 0, output, "")
                   for output in (badging, TV_RESOURCES)]
        with ZipFile(self.archive) as apk, patch.object(assets.subprocess, "run", side_effect=outputs):
            assets.verify_tv_launcher(apk, self.archive, aapt2)

    def test_mapped_banner_at_all_three_densities(self):
        self.verify()

    def test_rejects_wrong_package_and_requires_aapt2(self):
        with self.assertRaisesRegex(ValueError, "Packaged application ID"):
            self.verify(TV_BADGING.replace("com.backrt.kidskart", "com.backrt.kidskart.debug"))
        with self.assertRaisesRegex(ValueError, "AAPT2 is required"):
            self.verify(aapt2=None)

    def test_rejects_missing_leanback_or_wrong_component_or_banner(self):
        for badging, error in (
            (TV_BADGING.replace("leanback-launchable", "launchable"), "Leanback launcher"),
            (TV_BADGING.replace("org.supertuxkart.stk_dbg", "com.backrt.kidskart"), "Leanback launcher"),
            (TV_BADGING.replace("res/tv1.png", "res/other.png"), "drawable/banner"),
        ):
            with self.subTest(badging=badging), self.assertRaisesRegex(ValueError, error):
                self.verify(badging)

    def test_rejects_missing_or_incorrect_banner_size(self):
        del self.banners["res/tv3.png"]
        with self.assertRaisesRegex(ValueError, "Missing TV banner for xxxhdpi"):
            self.verify()
        self.banners["res/tv3.png"] = self.banners["res/tv2.png"]
        with self.assertRaisesRegex(ValueError, "960x540 PNG"):
            self.verify()


GHCP_MANIFEST_DUMP = """
N: android=http://schemas.android.com/apk/res/android (line=2)
  E: manifest (line=2)
    A: android:versionCode(0x0101021b)=3
      E: queries (line=5)
          E: package (line=6)
            A: android:name(0x01010003)="com.gentv.tv" (Raw: "com.gentv.tv")
          E: intent (line=7)
              E: action (line=8)
                A: android:name(0x01010003)="android.intent.action.MAIN"
              E: category (line=9)
                A: android:name(0x01010003)="android.intent.category.HOME"
          E: intent (line=11)
              E: action (line=12)
                A: android:name(0x01010003)="android.intent.action.MAIN"
              E: category (line=13)
                A: android:name(0x01010003)="android.intent.category.COMMON_HOME"
          E: intent (line=15)
              E: action (line=16)
                A: android:name(0x01010003)="android.intent.action.MAIN"
              E: category (line=17)
                A: android:name(0x01010003)="android.intent.category.HOME.CC"
      E: application (line=21)
          E: activity (line=33)
            A: android:name(0x01010003)="org.supertuxkart.stk_dbg.SuperTuxKartActivity"
            A: android:exported(0x01010010)=true
            A: android:launchMode(0x0101001d)=2
              E: meta-data (line=49)
                A: android:name(0x01010003)="com.gentv.tv.home.PROTOCOL_MAJOR"
                A: android:value(0x01010024)=1
              E: meta-data (line=50)
                A: android:name(0x01010003)="com.gentv.tv.home.CONTENT_SERVICE"
                A: android:value(0x01010024)="org.supertuxkart.stk_dbg.GentvHomeContentService"
          E: service (line=58)
            A: android:name(0x01010003)="org.supertuxkart.stk_dbg.GentvHomeContentService"
            A: android:enabled(0x0101000e)=true
            A: android:exported(0x01010010)=true
              E: intent-filter (line=60)
                  E: action (line=61)
                    A: android:name(0x01010003)="com.gentv.tv.home.BIND_CONTENT"
"""


class GentvManifestTest(unittest.TestCase):
    @staticmethod
    def verify(dump, version_code=3):
        with patch.object(assets.subprocess, "run",
                          return_value=subprocess.CompletedProcess([], 0, dump, "")) as run:
            assets.verify_gentv_manifest("app.apk", "aapt2", version_code)
            run.assert_called_once_with(
                ["aapt2", "dump", "xmltree", "app.apk", "--file", "AndroidManifest.xml"],
                capture_output=True, text=True, encoding="utf-8",
            )

    def test_checks_typed_meta_data_and_version_code(self):
        self.verify(GHCP_MANIFEST_DUMP.replace("android:", assets.ANDROID_NS + ":"))
        self.verify(GHCP_MANIFEST_DUMP.replace("versionCode(0x0101021b)=3", "versionCode(0x0101021b)=57"), 57)
        for old, new, error in (
            ("versionCode(0x0101021b)=3", "versionCode(0x0101021b)=2", "versionCode"),
            ("value(0x01010024)=1", 'value(0x01010024)="1"', "PROTOCOL_MAJOR"),
            ('value(0x01010024)="org.', 'value(0x01010024)="wrong.', "CONTENT_SERVICE"),
            ("launchMode(0x0101001d)=2", "launchMode(0x0101001d)=1", "singleTask"),
            ("enabled(0x0101000e)=true", "enabled(0x0101000e)=false", "service"),
            ("com.gentv.tv.home.BIND_CONTENT", "com.example.BIND", "BIND_CONTENT"),
            ('"com.gentv.tv"', '"com.example.launcher"', "query com.gentv.tv"),
            ("android.intent.category.COMMON_HOME", "android.intent.category.HOME", "COMMON_HOME"),
            ("android.intent.category.HOME.CC", "android.intent.category.HOME", "HOME.CC"),
        ):
            with self.subTest(error=error), self.assertRaisesRegex(ValueError, error):
                self.verify(GHCP_MANIFEST_DUMP.replace(old, new))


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
            with self.assertRaisesRegex(ValueError, "AAPT2 dump resources failed"):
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


class ControllerMenuOverlayTest(unittest.TestCase):
    def setUp(self):
        scratch = tempfile.TemporaryDirectory()
        self.addCleanup(scratch.cleanup)
        self.root = Path(scratch.name)
        self.archive = self.root / "controller.apk"
        self.staged = self.root / "assets"
        self.controller = assets.controller_resources(CHECKOUT)

    def stage(self, profile):
        files = {
            "data/tracks/fixture/track.xml": b"<track/>",
            "data/karts/fixture/kart.xml": b"<kart/>",
            assets.CONFIG: (CHECKOUT / assets.CONFIG).read_bytes(),
            **{path: b"upstream asset" for path in (*MENU_PATHS, assets.CHINESE_PO)},
        }
        for font in (*assets.NORMAL_FONTS, assets.DIGIT_FONT):
            files[f"data/ttf/{font}"] = b"font fixture"
        for relative, data in files.items():
            path = self.staged / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes(data)
        assets.overlay(self.staged, CHECKOUT, "1.5", profile)

    def package(self, profile, overrides=None):
        overrides = overrides or {}
        with ZipFile(self.archive, "w") as apk:
            for path in self.staged.rglob("*"):
                if path.is_file():
                    relative = path.relative_to(self.staged).as_posix()
                    apk.writestr("assets/" + relative, overrides.get(relative, path.read_bytes()))
            for name, original in self.controller.items():
                apk.writestr("res/raw/" + name, original)
            apk.writestr("lib/arm64-v8a/libmain.so", b"native fixture")
        with patch.object(assets, "verify_tv_launcher"), patch.object(assets, "verify_gentv_manifest"), \
                patch.object(assets, "verify_gentv_artwork"):
            assets.verify_apk(self.archive, CHECKOUT, "1.5", "arm64-v8a", profile, self.staged, None)

    def test_packages_all_menu_entries_in_both_profiles(self):
        for profile in ("full", "zh-en"):
            with self.subTest(profile=profile):
                self.staged = self.root / profile
                self.stage(profile)
                self.package(profile)
                with ZipFile(self.archive) as apk:
                    for path in MENU_PATHS:
                        data = apk.read("assets/" + path)
                        self.assertEqual(data, (CHECKOUT / path).read_bytes())
                        button, = ET.fromstring(data).findall(".//*[@id='lan_controller']")
                        self.assertEqual(button.attrib["text"], "Use phone as controller")
                    self.assertIn('msgstr "手机扫码当手柄"'.encode(),
                                  apk.read("assets/" + assets.CHINESE_PO))

    def test_rejects_tampered_menu_and_translation_overlays(self):
        self.stage("zh-en")
        for path in (*MENU_PATHS, assets.CHINESE_PO):
            with self.subTest(path=path):
                with self.assertRaisesRegex(ValueError, f"Incorrect asset overlay: {re.escape(path)}"):
                    self.package("zh-en", {path: b"upstream asset"})

    def test_same_version_marker_changes_with_overlay_content(self):
        copy = self.root / "checkout"
        for relative in assets.OVERLAYS:
            path = copy / relative
            path.parent.mkdir(parents=True, exist_ok=True)
            path.write_bytes((CHECKOUT / relative).read_bytes())
        original = assets.overlay_marker(CHECKOUT)
        self.assertEqual(assets.overlay_marker(copy), original)
        for relative in (*MENU_PATHS, assets.CHINESE_PO):
            with self.subTest(path=relative):
                path = copy / relative
                contents = path.read_bytes()
                path.write_bytes(contents + b"\n")
                self.assertNotEqual(assets.overlay_marker(copy), original)
                path.write_bytes(contents)
        self.stage("zh-en")
        self.assertTrue((self.staged / "data/supertuxkart.1.5").exists())
        self.assertEqual((self.staged / assets.LAN_MARKER).read_bytes(), original)
        with self.assertRaisesRegex(ValueError, "incorrect LAN controller overlay marker"):
            self.package("zh-en", {assets.LAN_MARKER: b"1\n"})


if __name__ == "__main__":
    unittest.main()
