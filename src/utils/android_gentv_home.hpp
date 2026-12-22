// SPDX-License-Identifier: GPL-3.0-or-later
#ifndef HEADER_ANDROID_GENTV_HOME_HPP
#define HEADER_ANDROID_GENTV_HOME_HPP

#include <atomic>

namespace AndroidGentvHome
{
enum class Action { None, SingleRace, StoryMode, Settings };

// The Activity produces requests, but only the game thread consumes them.
class PendingAction
{
    std::atomic<Action> m_action { Action::None };

public:
    void enqueue(const char* action);
    bool pending() const { return m_action.load() != Action::None; }
    Action take(bool ready)
    {
        return ready ? m_action.exchange(Action::None) : Action::None;
    }
};

#ifdef ANDROID
bool hasPendingAction();
void clearPendingAction();
void dispatch();
#endif
}

#endif
