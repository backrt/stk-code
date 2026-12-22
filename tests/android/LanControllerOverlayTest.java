// SPDX-License-Identifier: GPL-3.0-or-later
package org.stk.controller;

import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;

public final class LanControllerOverlayTest {
    private static final String URL = "http://192.168.100.123:8765/play";

    public static void main(String[] args) {
        connectionListenersAndOverlayVisibility();
        takeoverAndModeBindings();
        integerModulesAndQuietZone();
        System.out.println("LAN overlay: connection observers, visibility, and sharp QR pixels passed");
    }

    private static void takeoverAndModeBindings() {
        check(LanControllerControls.dismissPairing(true, 0, 1, false), "Auto-dismiss on connection");
        check(LanControllerControls.dismissPairing(true, 1, 1, true), "Input dismisses an open dialog");
        check(!LanControllerControls.dismissPairing(true, 1, 1, false), "Connected user may reopen QR");
        check(!LanControllerControls.dismissPairing(false, 0, 1, true), "No dialog to dismiss");
        check(!LanControllerControls.dismissPairing(true, 1, 0, false), "Disconnect keeps dialog");
        for (LanInputBridge.Command cmd : LanInputBridge.Command.values()) {
            LanInputBridge.Command race = cmd, menu = cmd;
            switch (cmd) {
                case DPAD_OK: race = LanInputBridge.Command.FIRE; break;
                case FIRE: menu = LanInputBridge.Command.DPAD_OK; break;
                case NITRO: case DRIFT: case RESCUE: case LOOK_BACK: menu = null; break;
                default: break;
            }
            check(race == LanControllerControls.forMode(cmd, true), "Race mapping " + cmd);
            check(menu == LanControllerControls.forMode(cmd, false), "Menu mapping " + cmd);
        }
        check(LanInputBridge.Command.fromWire("menu") == LanInputBridge.Command.PAUSE, "Menu alias");
    }

    private static void connectionListenersAndOverlayVisibility() {
        List<Integer> original = new ArrayList<>();
        LanInputBridge bridge = new LanInputBridge(new LanInputBridge.Listener() {
            @Override public void onInput(LanInputBridge.Command command, boolean down) {}
            @Override public void onConnectionsChanged(int count) { original.add(count); }
        });
        List<Boolean> overlay = new ArrayList<>();
        List<Integer> dialog = new ArrayList<>();
        LanInputBridge.ConnectionListener overlayListener =
                count -> overlay.add(LanControllerOverlayState.visible(URL, count, false));
        LanInputBridge.ConnectionListener dialogListener = dialog::add;
        bridge.addConnectionListener(overlayListener);
        bridge.addConnectionListener(dialogListener);
        bridge.addConnectionListener(overlayListener); // Registration is idempotent.
        Object phone = new Object();
        check(bridge.connect(phone), "First connection");
        bridge.disconnect(phone);
        check(overlay.equals(Arrays.asList(true, false, true)), "Overlay states for 0 -> 1 -> 0");
        check(dialog.equals(Arrays.asList(0, 1, 0)), "Parallel dialog subscription");

        check(!LanControllerOverlayState.visible(null, 0, false), "No LAN address");
        check(!LanControllerOverlayState.visible("", 0, false), "Empty address");
        check(!LanControllerOverlayState.visible(URL, 0, true), "Opening the dialog hides the overlay");
        check(LanControllerOverlayState.visible(URL, 0, false), "Closing the dialog restores an idle overlay");
        check(!LanControllerOverlayState.visible(URL, 1, false), "Closing the dialog while connected keeps it hidden");

        Object second = new Object();
        check(bridge.connect(phone) && bridge.connect(second), "Concurrent phone connections");
        bridge.removeConnectionListener(dialogListener);
        bridge.disconnect(phone);
        bridge.close();
        check(!bridge.connect(phone), "Closed bridge");
        check(overlay.equals(Arrays.asList(true, false, true, false, false, false, true)),
                "Overlay waits for the last phone and reappears at zero");
        check(dialog.equals(Arrays.asList(0, 1, 0, 1, 2)), "Removed observer receives no more updates");
        check(original.equals(Arrays.asList(1, 0, 1, 2, 1, 0)), "Existing listener still receives every change");
    }

    private static void integerModulesAndQuietZone() {
        boolean[][] code = QrCodeEncoder.encode(URL);
        int scale = 3;
        int gridSide = (code.length + 8) * scale;
        int width = gridSide + 5, height = gridSide + 1;
        int originX = 2 + 4 * scale, originY = 4 * scale;
        boolean[][] black = new boolean[height][width];
        QrModuleLayout.draw(code, width, height, (left, top, right, bottom) -> {
            check(right - left == scale && bottom - top == scale, "Uniform integer modules");
            check((left - originX) % scale == 0 && (top - originY) % scale == 0,
                    "Pixel grid alignment");
            for (int y = top; y < bottom; y++) {
                for (int x = left; x < right; x++) black[y][x] = true;
            }
        });
        for (int y = 0; y < height; y++) {
            for (int x = 0; x < width; x++) {
                int dx = x - originX, dy = y - originY;
                boolean expected = dx >= 0 && dy >= 0 && dx < code.length * scale &&
                        dy < code.length * scale && code[dy / scale][dx / scale];
                check(black[y][x] == expected, "Exact pixels and four-module quiet zone");
            }
        }
        QrModuleLayout.draw(code, code.length, code.length,
                (left, top, right, bottom) -> { throw new AssertionError("Partial module drawn"); });
    }

    private static void check(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }
}
