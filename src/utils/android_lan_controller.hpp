// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef HEADER_ANDROID_LAN_CONTROLLER_HPP
#define HEADER_ANDROID_LAN_CONTROLLER_HPP

#ifdef ANDROID
namespace AndroidLanController
{
    void showDialog();
    void publishRaceMode(bool racing);
    bool hasConnectedPhone();
}
#endif

#endif
