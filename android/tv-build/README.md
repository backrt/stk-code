# Mini Kart TV Android build

From the STK checkout:

```bash
bash android/tv-build/docker-build.sh
```

The default produces `MiniKart-TV-1.5-arm64-v8a-full-debug.apk` and `SHA256SUMS.txt` in the sibling `dist/` directory. Put official downloads in the sibling `downloads/` directory or let the builder fetch and check them. Both Docker and the **Mini Kart TV APK** GitHub Actions workflow use the same Linux build entry point.

The launcher reuses the existing Docker image and native dependency cache. The default base for a new image is Canonical's Ubuntu 24.04 image on AWS Public ECR, `public.ecr.aws/ubuntu/ubuntu:24.04`. Set `BASE_IMAGE` to override it and `TV_SKIP_IMAGE_BUILD=0` to rebuild an existing image.

- Set `ABIS=arm64-v8a,armeabi-v7a` for one dual-ABI APK or `ABIS=all` to also support x86 and x86_64.
- Set `ASSETS_MODE=source-tarball` to regenerate assets from the pinned 1.5 media. The default `official-apk` mode imports optimized assets, overlays the checkout's options UI and Chinese PO, and regenerates the runtime extraction index.
- Set `ASSET_PROFILE=zh-en` to keep built-in English and the Simplified Chinese catalog, keep their UI fonts, and regenerate the font config and extraction index. The default `full` keeps all official languages and fonts. Both profiles carry the same game media from the selected source. Switching profiles triggers fresh asset extraction and preserves the player profile.
- `BUILD_TYPE=release` uses NDK Release and `-O3`. The default `RELEASE_SIGNING_MODE=keystore` requires `STK_KEYSTORE`, `STK_STOREPASS` and `STK_ALIAS`, with optional `STK_KEYPASS`. GitHub Actions always uses this mode for Release.
- Run `bash android/tv-build/build-android-tv-apk.sh --dry-run` to print the build selection without Docker or downloads. Add an APK fixture path to verify the chosen asset profile, overlays, extraction index and version marker in a temporary directory.

To build a locally installable Release APK using the debug key in the writable Gradle volume:

```bash
OFFLINE=1 TV_SKIP_IMAGE_BUILD=1 ABIS=arm64-v8a,armeabi-v7a \
  ASSETS_MODE=official-apk ASSET_PROFILE=zh-en BUILD_TYPE=release RELEASE_SIGNING_MODE=debug \
  bash android/tv-build/docker-build.sh
adb install -r ../dist/MiniKart-TV-1.5-arm64-v8a_armeabi-v7a-zh-en-release-devsigned.apk
```

All variants use application ID `com.backrt.kidskart`. An APK signed with a different key cannot update an existing install with this ID. Android treats this ID as a separate app from earlier packages and gives it its own app data. To launch the main activity with ADB, use `adb shell am start -n com.backrt.kidskart/org.supertuxkart.stk_dbg.SuperTuxKartActivity`.

## LAN phone controller

Scan the top-right pairing card with the phone camera or WeChat on the same network. It hides when a phone connects and returns when all phones disconnect. To enlarge the QR code, use **Use phone as controller** in the main menu, pause menu, or general options, or press **Menu** or **Info** on the remote. Press **OK** or **Back** on the TV remote or phone to dismiss the dialog.

Both asset profiles package the approved page and the controller JavaScript in Android raw resources. `/` and `/index.html` return the exact approved HTML. The QR opens `/play`, which uses the same HTML and CSS with background release and heartbeat handling. The server starts while the game is in the foreground and binds to the selected private IPv4 address on ports 8765–8775. It shares the TV's 1P keyboard input and works offline over the local network.

The build checks the package ID, Leanback activity and all three TV banner sizes. It also checks the approved SHA-256, the APK bytes of both raw resources, the options UI and Simplified Chinese overlays, and the marker that refreshes the menu on existing installs.

Run the host overlay, QR and socket tests from the STK checkout with JDK 17 or 21.

```bash
test_dir=$(mktemp -d)
javac --release 17 -d "$test_dir" \
  android/src/main/java/{QrCodeEncoder,QrModuleLayout,LanControllerOverlayState,LanControllerControls,LanInputBridge,LanControllerServer}.java tests/android/*.java
java -cp "$test_dir" org.stk.controller.QrCodeEncoderTest
java -cp "$test_dir" org.stk.controller.LanControllerOverlayTest
java -cp "$test_dir" org.stk.controller.LanControllerServerTest .
```

In a sandbox that blocks TCP listening, append `--in-memory` to run the HTTP and WebSocket handlers over paired Java streams.

For device validation, scan with both a phone camera and WeChat. Navigate the menu, race with both phone layouts, skip the results animation, then hold a control while closing the page, locking the phone, disconnecting Wi-Fi, or sending the TV game to the background. Check that the game releases the control, reconnects after returning, and still responds to the physical remote and Bluetooth controller.

The [workspace guide](../../../README_ANDROID_TV.md) covers cache options, signing, ADB remote testing, and GPL distribution. If this checkout is standalone, keep [COPYING](../../COPYING) and provide the corresponding source and build scripts when distributing APKs.
