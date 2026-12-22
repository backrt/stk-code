// SPDX-License-Identifier: GPL-3.0-or-later
package org.stk.controller;

final class LanControllerOverlayState {
    private LanControllerOverlayState() {}

    static boolean visible(String url, int connections, boolean dialogOpen) {
        return url != null && !url.isEmpty() && connections == 0 && !dialogOpen;
    }
}
