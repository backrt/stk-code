// SPDX-License-Identifier: GPL-3.0-or-later
package org.stk.controller;

import org.stk.controller.LanInputBridge.Command;

public final class LanControllerControls {
    private LanControllerControls() {}

    public static boolean dismissPairing(boolean dialogOpen, int previousCount, int count,
                                         boolean validPress) {
        return dialogOpen && ((previousCount == 0 && count > 0) || validPress);
    }

    public static Command forMode(Command command, boolean racing) {
        if (racing) return command == Command.DPAD_OK ? Command.FIRE : command;

        switch (command) {
            case FIRE: return Command.DPAD_OK;
            case NITRO: case DRIFT: case RESCUE: case LOOK_BACK: return null;
            default: return command;
        }
    }
}
