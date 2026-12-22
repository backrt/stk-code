# SPDX-License-Identifier: GPL-3.0-or-later
"""Check the Android-free GHCP protocol data with a stock JDK and an independent JSON parser."""
import json
from pathlib import Path
import re
import subprocess
import tempfile
import unittest
import xml.etree.ElementTree as ET

CHECKOUT = Path(__file__).resolve().parents[2]
ANDROID = CHECKOUT / "android"
RESOURCE = ANDROID / "src/main/res"


class GentvHomeTest(unittest.TestCase):
    def test_bilingual_wire_snapshots_and_host_activity_policy(self):
        protocol = CHECKOUT / "android/src/main/java/GentvHomeProtocol.java"
        smoke = Path(__file__).with_name("gentv") / "GentvHomeProtocolTest.java"
        locales = ("zh", "zh-CN", "zh-Hans-SG", "en", "en-US", "fr", "")
        keys = self.read_resources("values").keys()
        with tempfile.TemporaryDirectory() as directory:
            stub = Path(directory) / "R.java"
            ids = "\n".join(f"public static final int {name} = {i};" for i, name in enumerate(keys))
            stub.write_text("package org.supertuxkart.stk_dbg;\n"
                            f"final class R {{ public static final class string {{ {ids} }} }}",
                            encoding="utf-8")
            subprocess.run(["javac", "--release", "8", "-encoding", "UTF-8", "-d", directory,
                            str(protocol), str(smoke), str(stub)], check=True)
            output = subprocess.check_output(
                ["java", "-cp", directory, "org.supertuxkart.stk_dbg.GentvHomeProtocolTest",
                 str(RESOURCE), *locales],
                encoding="utf-8",
            )

        chinese = (("单人竞速", "选车即跑"), ("故事模式", "闯关冒险"), ("游戏设置", "辅助与手柄"))
        english = (("Single Race", "Pick a kart and race"), ("Story Mode", "Take on story challenges"),
                   ("Settings", "Driving assists & controls"))
        ids = ("single-race", "story-mode", "settings")
        component = "com.backrt.kidskart/org.supertuxkart.stk_dbg.SuperTuxKartActivity"
        uri = "android.resource://com.backrt.kidskart/"
        lines = output.splitlines()
        cases = [(locale, grid) for locale in locales for grid in (True, False)]
        self.assertEqual(len(lines), len(cases))
        for (locale, grid), payload in zip(cases, lines):
            with self.subTest(locale=locale, grid=grid):
                snapshot = json.loads(payload, object_pairs_hook=self.unique_keys)
                self.assertLess(len(payload.encode("utf-8")), 1024)
                self.assertEqual(snapshot["protocolMajor"], 1)
                self.assertIs(type(snapshot["protocolMajor"]), int)
                self.assertEqual(snapshot["snapshotId"], "minikart-tv-1")
                self.assertEqual(snapshot["template"], "media_grid" if grid else "media_row")
                self.assertNotIn("background", snapshot)
                self.assertEqual(snapshot["privacy"], "public")
                self.assertEqual(snapshot["ttlSeconds"], 300)
                self.assertIs(type(snapshot["ttlSeconds"]), int)
                is_chinese = locale.startswith("zh")
                self.assertEqual(snapshot["title"], "快速开始" if is_chinese else "Quick Start")
                expected_items = []
                covers = (0x7f020100 if grid else 0x7f020101, 0x7f020102, 0x7f020103)
                for index, (action, (title, subtitle), cover) in enumerate(
                        zip(ids, chinese if is_chinese else english, covers)):
                    item = {"id": action, "title": title, "image": f"{uri}{cover}",
                            "activity": component, "actionId": action, "subtitle": subtitle}
                    if grid and index:
                        item["showCaption"] = True
                    expected_items.append(item)
                self.assertEqual(snapshot["items"], expected_items)

    def test_android_localized_resources_and_hardcoded_text(self):
        en = self.read_resources("values")
        zh = self.read_resources("values-zh")
        self.assertEqual(en.keys(), zh.keys())
        han = re.compile(r"[\u3400-\u9fff]")
        placeholder = re.compile(r"%\d+\$[a-zA-Z]")
        for key, english in en.items():
            with self.subTest(key=key):
                self.assertTrue(english.strip())
                self.assertTrue(zh[key].strip())
                self.assertNotRegex(english, han)
                self.assertRegex(zh[key], han)
                self.assertEqual(placeholder.findall(english), placeholder.findall(zh[key]))
        for source in (*sorted((ANDROID / "src/main/java").rglob("*.java")),
                       *sorted((ANDROID / "src").rglob("*.kt")), ANDROID / "AndroidManifest.xml",
                       RESOURCE / "raw/tv_controller_transport.js"):
            with self.subTest(source=source.name):
                self.assertNotRegex(source.read_text(encoding="utf-8"), han)

    @staticmethod
    def read_resources(directory):
        strings = ET.parse(RESOURCE / directory / "strings.xml").getroot()
        return {element.attrib["name"]: element.text for element in strings}

    def unique_keys(self, pairs):
        result = dict(pairs)
        self.assertEqual(len(result), len(pairs), "Duplicate JSON object keys")
        return result
