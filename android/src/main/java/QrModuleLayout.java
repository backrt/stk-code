// SPDX-License-Identifier: GPL-3.0-or-later
package org.stk.controller;

/** Places the dark modules on whole pixels, reserving a four-module quiet zone. */
final class QrModuleLayout {
    private static final int QUIET_MODULES = 4;

    interface RectSink {
        void fill(int left, int top, int right, int bottom);
    }

    private QrModuleLayout() {}

    static void draw(boolean[][] code, int width, int height, RectSink ink) {
        int modules = code.length + 2 * QUIET_MODULES;
        int scale = Math.min(width, height) / modules;
        if (scale < 1) return;
        int left = (width - modules * scale) / 2 + QUIET_MODULES * scale;
        int top = (height - modules * scale) / 2 + QUIET_MODULES * scale;
        for (int y = 0; y < code.length; y++) {
            for (int x = 0; x < code.length; x++) {
                if (code[y][x]) {
                    int px = left + x * scale, py = top + y * scale;
                    ink.fill(px, py, px + scale, py + scale);
                }
            }
        }
    }
}
