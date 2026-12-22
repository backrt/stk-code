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

        chinese = (("单人竞速", "选车选图 · 立即开跑"), ("故事模式", "闯关冒险 · 轻松上手"),
                   ("游戏设置", "儿童辅助 · 手机手柄"))
        english = (("Single Race", "Pick kart & track"), ("Story Mode", "Story & challenges"),
                   ("Settings", "Kids assist & phone pad"))
        ids = ("single-race", "story-mode", "settings")
        component = "com.backrt.kidskart/org.supertuxkart.stk_dbg.SuperTuxKartActivity"
        lines = output.splitlines()
        self.assertEqual(len(lines), len(locales))
        for locale, payload in zip(locales, lines):
            with self.subTest(locale=locale):
                snapshot = json.loads(payload, object_pairs_hook=self.unique_keys)
                self.assertLess(len(payload.encode("utf-8")), 1024)
                self.assertEqual(snapshot["protocolMajor"], 1)
                self.assertIs(type(snapshot["protocolMajor"]), int)
                self.assertEqual(snapshot["snapshotId"], "minikart-tv-1")
                self.assertEqual(snapshot["template"], "media_row")
                self.assertEqual(snapshot["privacy"], "public")
                self.assertEqual(snapshot["ttlSeconds"], 300)
                self.assertIs(type(snapshot["ttlSeconds"]), int)
                is_chinese = locale.startswith("zh")
                self.assertEqual(snapshot["title"], "萌宠卡丁车" if is_chinese else "Mini Kart TV")
                self.assertEqual(snapshot["items"], [
                    {"id": action, "title": title, "subtitle": subtitle,
                     "activity": component, "actionId": action}
                    for action, (title, subtitle) in zip(ids, chinese if is_chinese else english)
                ])

    def unique_keys(self, pairs):
        result = dict(pairs)
        self.assertEqual(len(result), len(pairs), "Duplicate JSON object keys")
        return result
