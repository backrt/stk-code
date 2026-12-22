// SPDX-License-Identifier: GPL-3.0-or-later
#include "utils/android_gentv_home.hpp"

#include <cassert>

int main()
{
    using AndroidGentvHome::Action;
    AndroidGentvHome::PendingAction queue;
    assert(!queue.pending());
    assert(queue.take(true) == Action::None);

    queue.enqueue("single-race");
    assert(queue.take(false) == Action::None);
    assert(queue.pending());
    assert(queue.take(true) == Action::SingleRace);
    assert(queue.take(true) == Action::None);

    queue.enqueue("story-mode");
    queue.enqueue("settings");
    queue.enqueue("Settings");
    queue.enqueue("settings ");
    queue.enqueue(nullptr);
    assert(queue.take(true) == Action::Settings);
    assert(!queue.pending());

    queue.enqueue("story-mode");
    assert(queue.take(true) == Action::StoryMode);
}
