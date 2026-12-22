# SPDX-License-Identifier: GPL-3.0-or-later
"""Prepare Android assets and inspect the corresponding entries in a built APK."""

import argparse
import hashlib
import os
from pathlib import Path, PurePosixPath
import re
import shutil
import stat
import struct
import subprocess
import tarfile
import xml.etree.ElementTree as ET
import zipfile


OVERLAYS = (
    "data/gui/screens/main_menu.stkgui",
    "data/gui/screens/options/options_general.stkgui",
    "data/gui/dialogs/race_paused_dialog.stkgui",
    "data/gui/dialogs/online/network_ingame_dialog.stkgui",
    "data/gui/dialogs/overworld_dialog.stkgui",
    "data/po/zh_CN.po",
)
METADATA = {"files.txt", "has_assets.txt", ".nomedia"}
PROFILES = ("full", "zh-en")
LEAN_MARKER = "data/stk-asset-profile.zh-en"
LAN_MARKER = "data/stk-tv-lan-controller"
APPLICATION_ID = "com.backrt.kidskart"
LAUNCHER_ACTIVITY = "org.supertuxkart.stk_dbg.SuperTuxKartActivity"
BANNER_SIZES = {"xhdpi": (320, 180), "xxhdpi": (640, 360), "xxxhdpi": (960, 540)}
CONTROLLER_RAW = ("tv_controller.html", "tv_controller_transport.js")
APPROVED_CONTROLLER_SHA = "5a0c3783b168b08e991e70bbaf56ec048e53eba200a442e73704178f556bedd4"
CONFIG = "data/stk_config.xml"
CHINESE_PO = "data/po/zh_CN.po"
NORMAL_FONTS = ("Cantarell-Regular.otf", "wqy-microhei.ttf")
DIGIT_FONT = "SigmarOne.otf"
REMOVED_FONTS = {
    "NotoColorEmoji.ttf",
    "NotoNaskhArabicUI-Regular.ttf",
    "NotoSansBengali-Regular.ttf",
    "NotoSansDevanagari-Regular.ttf",
    "NotoSansGeorgian-Regular.ttf",
    "NotoSansHebrew-Regular.ttf",
    "NotoSansMalayalam-Regular.ttf",
    "NotoSansThai-Regular.ttf",
}
LEAN_FONT_ATTRIBUTES = {
    "normal-ttf": " ".join(NORMAL_FONTS),
    "digit-ttf": DIGIT_FONT,
}


def safe_parts(name):
    path = PurePosixPath(name)
    if path.is_absolute() or ".." in path.parts or re.search(r"[\\\x00-\x1f]", name):
        raise ValueError(f"Unsafe archive path: {name!r}")
    return path.parts


def extract_apk(archive, dest):
    with zipfile.ZipFile(archive) as apk:
        for member in apk.infolist():
            if not member.filename.startswith("assets/"):
                continue
            parts = safe_parts(member.filename)
            if stat.S_ISLNK(member.external_attr >> 16):
                raise ValueError(f"Unexpected symlink in assets: {member.filename}")
            path = dest.joinpath(*parts[1:])
            if member.is_dir():
                path.mkdir(parents=True, exist_ok=True)
            else:
                path.parent.mkdir(parents=True, exist_ok=True)
                with apk.open(member) as source, path.open("xb") as target:
                    shutil.copyfileobj(source, target)


def extract_source(archive, dest):
    with tarfile.open(archive, mode="r:gz") as tar:
        members = [(entry, safe_parts(entry.name)) for entry in tar.getmembers()]
        roots = {
            parts[:index]
            for entry, parts in members if entry.isfile()
            for index, name in enumerate(parts[:-1])
            if name == "tracks" and index and parts[index - 1] in ("stk-assets", "data")
            and len(parts) == index + 3 and parts[-1] == "track.xml"
        }
        asset_roots = [root for root in roots if root[-1] == "stk-assets"]
        if not asset_roots:
            asset_roots = list(roots)
        if len(asset_roots) != 1:
            raise ValueError("Expected one media tree with tracks in the release tarball")
        root = asset_roots[0]
        for member, parts in members:
            if parts[:len(root)] != root:
                continue
            path = dest.joinpath(*parts[len(root):])
            if member.isdir():
                path.mkdir(parents=True, exist_ok=True)
            elif member.isfile():
                path.parent.mkdir(parents=True, exist_ok=True)
                with tar.extractfile(member) as source, path.open("xb") as target:
                    shutil.copyfileobj(source, target)
            else:
                raise ValueError(f"Unexpected special file in media: {member.name}")


def font_config(xml):
    fonts = ET.fromstring(xml).findall("fonts-list")
    if len(fonts) != 1:
        raise ValueError(f"Expected one fonts-list in {CONFIG}")
    return fonts[0]


def apply_profile(dest, profile):
    marker = dest / LEAN_MARKER
    if profile == "full":
        if marker.exists():
            raise ValueError("The full profile requires a fresh, unpruned asset tree")
        return

    config = dest / CONFIG
    xml = config.read_bytes()
    font_config(xml)
    # Replace only the font declaration to preserve the rest of the asset XML.
    declaration = ET.tostring(ET.Element("fonts-list", LEAN_FONT_ATTRIBUTES))
    updated, replacements = re.subn(rb"<fonts-list\s+[^<>]*/>", declaration, xml)
    if replacements != 1 or font_config(updated).attrib != LEAN_FONT_ATTRIBUTES:
        raise ValueError(f"Could not update the fonts-list in {CONFIG}")
    config.write_bytes(updated)

    for font in REMOVED_FONTS:
        (dest / "data/ttf" / font).unlink(missing_ok=True)
    for catalog in (dest / "data/po").rglob("*.po"):
        if catalog != dest / CHINESE_PO:
            catalog.unlink()
    marker.touch()


def asset_index(files):
    entries = files - METADATA
    directories = {
        parent.as_posix() + "/"
        for name in entries for parent in PurePosixPath(name).parents
        if parent != PurePosixPath(".")
    }
    return ("\n".join(sorted(entries | directories)) + "\n").encode("utf-8")


def overlay_marker(checkout):
    digest = hashlib.sha256()
    for relative in OVERLAYS:
        digest.update(relative.encode("utf-8") + b"\0")
        digest.update(hashlib.sha256((checkout / relative).read_bytes()).digest())
    return (digest.hexdigest() + "\n").encode("ascii")


def verify_assets(files, read, checkout, version, profile):
    if read("files.txt") != asset_index(files):
        raise ValueError("Asset index does not exactly match the packaged files and directories")
    for relative in OVERLAYS:
        if relative not in files or read(relative) != (checkout / relative).read_bytes():
            raise ValueError(f"Incorrect asset overlay: {relative}")
    marker = f"data/supertuxkart.{version}"
    if marker not in files or read("has_assets.txt") != b"has_assets\n":
        raise ValueError("Missing asset version or extraction marker")
    if LAN_MARKER not in files or read(LAN_MARKER) != overlay_marker(checkout):
        raise ValueError("Missing or incorrect LAN controller overlay marker")

    fonts = font_config(read(CONFIG))
    if profile == "full":
        if LEAN_MARKER in files:
            raise ValueError("Found the zh-en marker in full assets")
        return

    required = {"data/ttf/" + font for font in (*NORMAL_FONTS, DIGIT_FONT)}
    catalogs = {path for path in files if path.startswith("data/po/") and path.endswith(".po")}
    fonts_on_disk = {path for path in files if path.startswith("data/ttf/")
                     and PurePosixPath(path).suffix.lower() in {".ttf", ".otf"}}
    if fonts_on_disk != required or catalogs != {CHINESE_PO}:
        raise ValueError("The zh-en font or PO inventory is incorrect")
    if fonts.attrib != LEAN_FONT_ATTRIBUTES or LEAN_MARKER not in files:
        raise ValueError("Missing zh-en marker or incorrect font configuration")


def controller_resources(checkout):
    raw = checkout / "android/src/main/res/raw"
    resources = {name: (raw / name).read_bytes() for name in CONTROLLER_RAW}
    if hashlib.sha256(resources["tv_controller.html"]).hexdigest() != APPROVED_CONTROLLER_SHA:
        raise ValueError("LAN controller HTML differs from the approved SHA-256")
    if not resources["tv_controller_transport.js"].strip():
        raise ValueError("Missing LAN controller transport script")
    return resources


def aapt_dump(aapt2, section, archive):
    dump = subprocess.run([aapt2, "dump", section, str(archive)],
                          capture_output=True, text=True, encoding="utf-8")
    if dump.returncode:
        detail = dump.stderr.strip() or dump.stdout.strip() or f"exit {dump.returncode}"
        raise ValueError(f"AAPT2 dump {section} failed: {detail}")
    return dump.stdout


def resource_files(dump):
    name = None
    for line in dump.splitlines():
        entry = re.match(r"\s*resource\s+0x[0-9a-fA-F]+\s+(\S+)", line)
        if entry:
            name = entry[1].rsplit(":", 1)[-1]
        elif name:
            value = re.fullmatch(r"\s*\(([^)]*)\)\s+\(file\)\s+(res/\S+)(?:\s+.*)?", line)
            if value:
                yield name, value[1], value[2]


def verify_tv_launcher(apk, archive, aapt2):
    if not aapt2:
        raise ValueError("AAPT2 is required to verify the APK package and TV launcher")
    badging = aapt_dump(aapt2, "badging", archive)
    package = re.search(r"^package: name='([^']+)'", badging, re.MULTILINE)
    if package is None or package[1] != APPLICATION_ID:
        actual = package[1] if package else "missing"
        raise ValueError(f"Packaged application ID {actual} must be {APPLICATION_ID}")
    launcher = re.search(r"^leanback-launchable-activity: name='([^']+)'[^\n]*\bbanner='([^']+)'",
                         badging, re.MULTILINE)
    if launcher is None or launcher[1] != LAUNCHER_ACTIVITY:
        raise ValueError("Leanback launcher or its activity banner is missing or incorrect")

    banners = {density: path for name, density, path in
               resource_files(aapt_dump(aapt2, "resources", archive)) if name == "drawable/banner"}
    if launcher[2] not in banners.values():
        raise ValueError("Leanback launcher must use drawable/banner")
    for density, dimensions in BANNER_SIZES.items():
        path = banners.get(density)
        if not path or path not in apk.namelist():
            raise ValueError(f"Missing TV banner for {density}")
        with apk.open(path) as stream:
            header = stream.read(24)
        if (len(header) != 24 or header[:8] != b"\x89PNG\r\n\x1a\n" or header[12:16] != b"IHDR"
                or struct.unpack(">II", header[16:24]) != dimensions):
            width, height = dimensions
            raise ValueError(f"TV banner for {density} must be a {width}x{height} PNG")


def controller_resource_paths(archive, resources, aapt2):
    if not aapt2:
        return None
    try:
        files = aapt_dump(aapt2, "resources", archive)
    except FileNotFoundError:
        return None

    names = {f"raw/{Path(name).stem}": name for name in resources}
    paths = {name: set() for name in resources}
    defaults = set()
    for label, config, path in resource_files(files):
        if label in names:
            name = names[label]
            paths[name].add(path)
            if config in ("", "default"):
                defaults.add(name)
    for label, name in names.items():
        if name not in defaults:
            raise ValueError(f"Missing LAN controller resource mapping: {label}")
    return paths


def verify_controller_resources(apk, archive, checkout, aapt2):
    resources = controller_resources(checkout)
    mapped = controller_resource_paths(archive, resources, aapt2)
    entries = {}
    for member in apk.infolist():
        if member.filename.startswith("res/") and not member.is_dir():
            safe_parts(member.filename)
            entries.setdefault(member.filename, []).append(member)

    for name, expected in resources.items():
        label = f"raw/{Path(name).stem}"
        canonical = f"res/raw/{name}"
        expected_digest = hashlib.sha256(expected).digest()

        def matches(path):
            members = entries.get(path, ())
            if len(members) != 1 or members[0].file_size != len(expected):
                return False
            data = apk.read(members[0])
            return hashlib.sha256(data).digest() == expected_digest and data == expected

        if mapped is not None:
            candidates = sorted(mapped[name])
        elif canonical in entries:
            candidates = [canonical]
        else:
            # In the absence of AAPT2, only the contents can be verified.
            if any(matches(path) for path in entries):
                continue
            raise ValueError(f"Missing or altered LAN controller resource: {label} (no SHA-256 match)")
        for path in candidates:
            if not matches(path):
                raise ValueError(f"Missing or altered LAN controller resource: {label} ({path})")


def overlay(dest, checkout, version, profile):
    controller_resources(checkout)
    data = dest / "data"
    if not any((data / "tracks").glob("*/track.xml")):
        raise ValueError("No playable track metadata in assets/data/tracks")
    if not any((data / "karts").glob("*/kart.xml")):
        raise ValueError("No playable kart metadata in assets/data/karts")
    for relative in OVERLAYS:
        path = dest / relative
        path.parent.mkdir(parents=True, exist_ok=True)
        shutil.copyfile(checkout / relative, path)
    # The source asset generator copies Git metadata that Android packaging ignores.
    for name in (".gitattributes", ".gitignore"):
        (data / "po" / name).unlink(missing_ok=True)
    for marker in data.glob("supertuxkart.*"):
        if re.fullmatch(r"supertuxkart\.\d[\w.-]*", marker.name) and marker.is_file():
            marker.unlink()
    (data / f"supertuxkart.{version}").touch()
    (dest / LAN_MARKER).write_bytes(overlay_marker(checkout))
    apply_profile(dest, profile)
    (dest / "has_assets.txt").write_text("has_assets\n", encoding="utf-8")
    (dest / ".nomedia").touch()
    files = {path.relative_to(dest).as_posix() for path in dest.rglob("*") if path.is_file()}
    files.add("files.txt")
    (dest / "files.txt").write_bytes(asset_index(files))
    verify_assets(files, lambda path: (dest / path).read_bytes(), checkout, version, profile)


def verify_apk(archive, checkout, version, abis, profile, staged_assets, aapt2):
    with zipfile.ZipFile(archive) as apk:
        entries = set(apk.namelist())
        files = {path[len("assets/"):] for path in entries
                 if path.startswith("assets/") and not path.endswith("/")}
        verify_assets(files, lambda path: apk.read("assets/" + path), checkout, version, profile)
        verify_tv_launcher(apk, archive, aapt2)
        verify_controller_resources(apk, archive, checkout, aapt2)
        if staged_assets is not None:
            for relative in (CONFIG, "files.txt"):
                if apk.read("assets/" + relative) != (staged_assets / relative).read_bytes():
                    raise ValueError(f"APK asset differs from staging: {relative}")
        native = {
            path.split("/")[1] for path in entries
            if re.fullmatch(r"lib/[^/]+/libmain\.so", path)
        }
        if native != set(abis.split(",")):
            raise ValueError(f"Packaged ABIs {sorted(native)} do not match {abis}")


def main():
    parser = argparse.ArgumentParser(description=__doc__)
    parser.add_argument("operation", choices=("extract-apk", "extract-source", "overlay", "verify-apk"))
    parser.add_argument("path", type=Path)
    parser.add_argument("other", type=Path)
    parser.add_argument("--version", default="1.5")
    parser.add_argument("--abis", default="arm64-v8a")
    parser.add_argument("--asset-profile", choices=PROFILES, default=os.getenv("ASSET_PROFILE") or "full")
    parser.add_argument("--staged-assets", type=Path)
    parser.add_argument("--aapt2", default=shutil.which("aapt2"),
                        help="AAPT2 executable for verifying package, launcher and resource mappings")
    args = parser.parse_args()
    if args.asset_profile not in PROFILES:
        parser.error("ASSET_PROFILE must be full or zh-en")
    if not re.fullmatch(r"[a-zA-Z0-9][a-zA-Z0-9._-]*", args.version):
        parser.error("Invalid asset version")
    try:
        if args.operation == "extract-apk":
            extract_apk(args.path, args.other)
        elif args.operation == "extract-source":
            extract_source(args.path, args.other)
        elif args.operation == "overlay":
            overlay(args.path, args.other, args.version, args.asset_profile)
        else:
            verify_apk(args.path, args.other, args.version, args.abis, args.asset_profile,
                       args.staged_assets, args.aapt2)
    except (OSError, KeyError, ValueError, ET.ParseError, tarfile.TarError, zipfile.BadZipFile) as error:
        parser.exit(1, f"Assets: {error}\n")


if __name__ == "__main__":
    main()
