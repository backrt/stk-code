# SPDX-License-Identifier: GPL-3.0-or-later
"""Check the Android-free GHCP protocol data with a stock JDK and an independent JSON parser."""
import json
from pathlib import Path
import subprocess
import tempfile
import unittest

CHECKOUT = Path(__file__).resolve().parents[2]


class GentvHomeTest(unittest.TestCase):
    def test_bilingual_wire_snapshots_and_host_activity_policy(self):
        protocol = CHECKOUT / "android/src/main/java/GentvHomeProtocol.java"
        smoke = Path(__file__).with_name("gentv") / "GentvHomeProtocolTest.java"
        locales = ("zh-CN", "zh-Hans-SG", "en-US", "fr", "")
        with tempfile.TemporaryDirectory() as directory:
            subprocess.run(["javac", "--release", "8", "-encoding", "UTF-8", "-d", directory,
                            str(protocol), str(smoke)], check=True)
            output = subprocess.check_output(
                ["java", "-cp", directory, "org.supertuxkart.stk_dbg.GentvHomeProtocolTest", *locales],
                encoding="utf-8",
            )

        chinese = (("单人竞速", "选车即跑"), ("故事模式", "闯关冒险"), ("游戏设置", "辅助与手柄"))
        english = (("Single Race", "Pick & Race"), ("Story Mode", "Story Challenges"),
                   ("Settings", "Assist & Controls"))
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
                self.assertEqual(snapshot["background"], f"{uri}{0x7f020104}")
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
                            "activity": component, "actionId": action}
                    if grid and index:
                        item["showCaption"] = True
                    else:
                        item["subtitle"] = subtitle
                    expected_items.append(item)
                self.assertEqual(snapshot["items"], expected_items)

    def unique_keys(self, pairs):
        result = dict(pairs)
        self.assertEqual(len(result), len(pairs), "Duplicate JSON object keys")
        return result
