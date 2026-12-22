// SPDX-License-Identifier: GPL-3.0-or-later
#include "utils/android_gentv_home.hpp"

#include <cstring>

void AndroidGentvHome::PendingAction::enqueue(const char* action)
{
    if (!action) return;
    if (std::strcmp(action, "single-race") == 0)
        m_action.store(Action::SingleRace);
    else if (std::strcmp(action, "story-mode") == 0)
        m_action.store(Action::StoryMode);
    else if (std::strcmp(action, "settings") == 0)
        m_action.store(Action::Settings);
}

#ifdef ANDROID
#include "challenges/story_mode_timer.hpp"
#include "config/player_manager.hpp"
#include "config/player_profile.hpp"
#include "graphics/central_settings.hpp"
#include "graphics/irr_driver.hpp"
#include "graphics/sp/sp_texture_manager.hpp"
#include "guiengine/engine.hpp"
#include "guiengine/modaldialog.hpp"
#include "guiengine/screen_keyboard.hpp"
#include "modes/world.hpp"
#include "network/network_config.hpp"
#include "network/stk_host.hpp"
#include "race/race_manager.hpp"
#include "states_screens/main_menu_screen.hpp"
#include "states_screens/options/options_screen_general.hpp"
#include "states_screens/state_manager.hpp"
#include "utils/string_utils.hpp"
#include "utils/translation.hpp"

#include <jni.h>

namespace
{
AndroidGentvHome::PendingAction pending_action;

void returnToMainMenu()
{
    // A paused-race dialog uses World in its destructor.
    GUIEngine::ScreenKeyboard::dismiss();
    if (GUIEngine::ModalDialog::isADialogActive())
        GUIEngine::ModalDialog::dismiss();

    const bool was_networking = NetworkConfig::get()->isNetworking();
    if (STKHost::existHost())
        STKHost::get()->shutdown();

    auto* race = RaceManager::get();
    if (World::getWorld())
    {
        if (CVS->isGLSL())
        {
            // As in MainLoop shutdown, finish outstanding texture commands
            // before destroying the world and reset the minimap's viewport.
            SP::SPTextureManager::get()->checkForGLCommand(true);
            const auto& size = irr_driver->getActualScreenSize();
            glViewport(0, 0, size.Width, size.Height);
        }
        if (was_networking)
            race->clearNetworkGrandPrixResult();
        race->exitRace(true /* delete world */, false /* no results cutscene */);
        race->setAIKartOverride("");
        race->setBenchmarking(false);
        story_mode_timer->pauseTimer(false);
        PlayerManager::getCurrentPlayer()->setCurrentChallenge("");
    }
    NetworkConfig::get()->unsetNetworking();

    auto* menu = MainMenuScreen::getInstance();
    auto* state = StateManager::get();
    if (GUIEngine::getCurrentScreen() != menu || state->getGameState() != GUIEngine::MENU)
    {
        state->resetAndGoToScreen(menu);
        // MainMenuScreen::init can open an important-news dialog.
        if (GUIEngine::ModalDialog::isADialogActive())
            GUIEngine::ModalDialog::dismiss();
    }
}
} // namespace

extern "C" JNIEXPORT void JNICALL queueGentvHomeActionJNI(JNIEnv* env, jclass,
                                                        jstring action)
{
    if (!action) return;
    const char* value = env->GetStringUTFChars(action, nullptr);
    if (!value) return;
    pending_action.enqueue(value);
    env->ReleaseStringUTFChars(action, value);
}

bool AndroidGentvHome::hasPendingAction()
{
    return pending_action.pending();
}

void AndroidGentvHome::clearPendingAction()
{
    pending_action.take(true);
}

void AndroidGentvHome::dispatch()
{
    if (!pending_action.pending()) return;
    const bool ready = World::getWorld() || GUIEngine::getCurrentScreen();
    const Action action = pending_action.take(ready);
    if (action == Action::None) return;

    // A warm request can also arrive while the profile picker is open.
    auto* players = PlayerManager::get();
    if (players->getNumPlayers() == 0)
    {
        players->setCurrentPlayer(players->addNewPlayer(_("Player")));
        players->save();
    }
    players->enforceCurrentPlayer();

    returnToMainMenu();
    switch (action)
    {
    case Action::SingleRace:
        MainMenuScreen::openSingleRace();
        break;
    case Action::StoryMode:
        MainMenuScreen::openStoryMode();
        break;
    case Action::Settings:
        OptionsScreenGeneral::getInstance()->push();
        break;
    case Action::None:
        break;
    }
}
#endif
