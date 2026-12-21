//
//  SuperTuxKart - a fun racing game with go-kart
//  Copyright (C) 2004-2015 Steve Baker <sjbaker1@airmail.net>
//  Copyright (C) 2006-2015 Joerg Henrichs, Steve Baker
//
//  This program is free software; you can redistribute it and/or
//  modify it under the terms of the GNU General Public License
//  as published by the Free Software Foundation; either version 3
//  of the License, or (at your option) any later version.
//
//  This program is distributed in the hope that it will be useful,
//  but WITHOUT ANY WARRANTY; without even the implied warranty of
//  MERCHANTABILITY or FITNESS FOR A PARTICULAR PURPOSE.  See the
//  GNU General Public License for more details.
//
//  You should have received a copy of the GNU General Public License
//  along with this program; if not, write to the Free Software
//  Foundation, Inc., 59 Temple Place - Suite 330, Boston, MA  02111-1307, USA.

#include "karts/controller/player_controller.hpp"

#include "config/user_config.hpp"
#include "input/input_manager.hpp"
#include "items/attachment.hpp"
#include "items/item.hpp"
#include "items/powerup.hpp"
#include "karts/abstract_kart.hpp"
#include "karts/controller/kids_driving_assist.hpp"
#include "karts/kart_properties.hpp"
#include "karts/skidding.hpp"
#include "karts/rescue_animation.hpp"
#include "modes/linear_world.hpp"
#include "modes/world.hpp"
#include "network/game_setup.hpp"
#include "network/rewind_manager.hpp"
#include "network/network_config.hpp"
#include "network/network_player_profile.hpp"
#include "network/network_string.hpp"
#include "race/history.hpp"
#include "states_screens/race_gui_base.hpp"
#include "tracks/drive_graph.hpp"
#include "tracks/drive_node.hpp"
#include "tracks/track.hpp"
#include "tracks/track_sector.hpp"
#include "utils/constants.hpp"
#include "utils/log.hpp"
#include "utils/string_utils.hpp"
#include "utils/translation.hpp"

#include <algorithm>
#include <cmath>
#include <cstdlib>

namespace
{
    const DriveNode* getDriveNode(const DriveGraph& graph, int index)
    {
        if (index < 0 || static_cast<unsigned int>(index) >= graph.getNumNodes())
            return nullptr;
        const auto* node = graph.getNode(index);
        return node->isIgnored() ? nullptr : node;
    }

    void readRoad(const AbstractKart& kart, const LinearWorld& world,
                  KidsDrivingAssist::Frame& frame)
    {
        const auto* graph = DriveGraph::get();
        if (!graph)
            return;

        const auto* sector = world.getTrackSector(kart.getWorldKartId());
        const auto* last = getDriveNode(*graph, sector->getLastValidGraphNode());
        const auto* node = getDriveNode(*graph, sector->getCurrentGraphNode());
        if (!node)
            node = last;
        const auto* track = Track::getCurrentTrack();
        const auto* rescue_node = last ? last : node;
        const auto* rescue_predecessor = rescue_node &&
            rescue_node->getNumberOfPredecessors() > 0
            ? getDriveNode(*graph, rescue_node->getPredecessor(0)) : nullptr;
        frame.can_rescue = track && track->isAutoRescueEnabled() &&
            rescue_predecessor && rescue_predecessor->getNumberOfPredecessors() > 0 &&
            getDriveNode(*graph, rescue_predecessor->getPredecessor(0));
        if (!node)
            return;

        const btVector3& lower = node->getLowerCenter();
        const btVector3& upper = node->getUpperCenter();
        const btVector3 segment = upper - lower;
        const float length = segment.length();
        if (length < 0.1f)
            return;
        const btVector3 forward = segment / length;
        btVector3 right = node->getNormal().cross(forward);
        if (right.length2() < 0.01f)
            return;
        right.normalize();

        const btVector3& origin = kart.getXYZ();
        const float along = std::max(0.0f, std::min(length,
            static_cast<float>((origin - lower).dot(forward))));
        const btVector3 closest = lower + forward * along;
        const float half_width = node->getPathWidth() * 0.5f -
                                 kart.getKartWidth() * 0.5f - 0.25f;
        if (half_width <= 0.1f)
            return;
        const float lateral = (origin - closest).dot(right);
        frame.lateral_fraction = lateral / half_width;
        frame.predicted_fraction =
            (lateral + 0.32f * kart.getVelocity().dot(right)) / half_width;

        float remaining = std::min(17.0f, 4.0f + 0.60f * std::max(0.0f, frame.speed));
        float lane_length = length - along;
        btVector3 start = closest;
        btVector3 target = upper;
        // Keep a deterministic choice at forks using the track's ordered
        // successors. Cap the search for degenerate or cyclic drivelines.
        for (int step = 0; step < 24; ++step)
        {
            if (lane_length >= remaining)
            {
                target = start.lerp(target, remaining / lane_length);
                break;
            }
            const DriveNode* next = nullptr;
            for (unsigned int i = 0; i < node->getNumberOfSuccessors(); ++i)
            {
                const auto* candidate = getDriveNode(*graph, node->getSuccessor(i));
                if (candidate && !candidate->letAIIgnore())
                {
                    next = candidate;
                    break;
                }
            }
            if (!next)
                break;
            remaining -= lane_length;
            start = target;
            node = next;
            target = node->getUpperCenter();
            lane_length = (target - start).length();
        }

        const btTransform to_local = kart.getTrans().inverse();
        const btVector3 aim = to_local(target);
        const btVector3 inward = to_local(closest + forward * 3.5f);
        const float wheel_base = kart.getKartProperties()->getWheelBase();
        const float max_steer = std::max(0.1f, kart.getMaxSteerAngle());
        const auto steer_to = [wheel_base, max_steer](const btVector3& p)
        {
            if (p.z() < 0.25f)
                return p.x() < 0.0f ? -1.0f : 1.0f;
            const float distance2 = p.x() * p.x() + p.z() * p.z();
            const float sine = 2.0f * wheel_base * p.x() / distance2;
            return std::asin(std::max(-1.0f, std::min(1.0f, sine))) / max_steer;
        };
        frame.center_steer = std::max(-1.0f, std::min(1.0f, steer_to(aim)));
        frame.edge_steer = std::max(-1.0f, std::min(1.0f, steer_to(inward)));
        const float heading_error = std::abs(std::atan2(aim.x(), aim.z()));
        frame.safe_speed = std::max(7.0f, 17.0f - 13.0f * heading_error);
        frame.has_road = true;
    }
}

PlayerController::PlayerController(AbstractKart *kart)
                : Controller(kart)
{
    m_penalty_ticks = 0;
}   // PlayerController

//-----------------------------------------------------------------------------
/** Destructor for a player kart.
 */
PlayerController::~PlayerController()
{
}   // ~PlayerController

//-----------------------------------------------------------------------------
void PlayerController::enableKidsAssist(bool keyboard_only, bool keyboard_active)
{
    KidsDrivingAssist::Settings settings;
    settings.enabled = true;
    settings.auto_accelerate = UserConfigParams::m_kids_auto_accelerate;
    settings.steer = UserConfigParams::m_kids_steer_assist;
    settings.rescue = UserConfigParams::m_kids_auto_rescue;
    settings.auto_items = UserConfigParams::m_kids_auto_items;
    m_kids_assist.reset(new KidsDrivingAssist(settings));
    m_kids_keyboard_only = keyboard_only;
    m_kids_keyboard_active = keyboard_active;
    setControls(&m_manual_controls);
}

//-----------------------------------------------------------------------------
bool PlayerController::acceptKidsInputDevice(PlayerAction action, bool keyboard,
                                             int value)
{
    if (!m_kids_assist || !m_kids_keyboard_only ||
        m_kids_keyboard_active == keyboard ||
        (action != PA_STEER_LEFT && action != PA_STEER_RIGHT &&
         action != PA_ACCEL && action != PA_BRAKE && action != PA_FIRE &&
         action != PA_DRIFT && action != PA_NITRO &&
         action != PA_RESCUE && action != PA_LOOK_BACK))
        return true;

    // A release from the previous device must not clear current controls.
    // SDL already applies its deadzone; require a deliberate input to switch.
    if (value <= Input::MAX_VALUE / 8)
        return false;
    resetInputState();
    m_kids_keyboard_active = keyboard;
    return true;
}

//-----------------------------------------------------------------------------
/** Resets the player kart for a new or restarted race.
 */
void PlayerController::reset()
{
    m_steer_val_l   = 0;
    m_steer_val_r   = 0;
    m_steer_val     = 0;
    m_prev_brake    = 0;
    m_prev_accel    = 0;
    m_prev_nitro    = false;
    m_penalty_ticks = 0;
    if (m_kids_assist)
    {
        m_kids_assist->reset();
        m_manual_controls.reset();
    }
}   // reset

// ----------------------------------------------------------------------------
/** Resets the state of control keys. This is used after the in-game menu to
 *  avoid that any keys pressed at the time the menu is opened are still
 *  considered to be pressed.
 */
void PlayerController::resetInputState()
{
    m_steer_val_l           = 0;
    m_steer_val_r           = 0;
    m_steer_val             = 0;
    m_prev_brake            = 0;
    m_prev_accel            = 0;
    m_prev_nitro            = false;
    m_controls->reset();
    if (m_kids_assist)
    {
        m_kids_assist->reset();
        m_kart->getControls().reset();
    }
}   // resetInputState

// ----------------------------------------------------------------------------
/** This function interprets a kart action and value, and set the corresponding
 *  entries in the kart control data structure. This function handles esp.
 *  cases like 'press left, press right, release right' - in this case after
 *  releasing right, the steering must switch to left again. Similarly it
 *  handles 'press left, press right, release left' (in which case still
 *  right must be selected). Similarly for braking and acceleration.
 *  This function can be run in two modes: first, if 'dry_run' is set,
 *  it will return true if this action will cause a state change. This
 *  is sued in networking to avoid sending events to the server (and then
 *  to other clients) if they are just (e.g. auto) repeated events/
 *  \param action  The action to be executed.
 *  \param value   If 32768, it indicates a digital value of 'fully set'
 *                 if between 1 and 32767, it indicates an analog value,
 *                 and if it's 0 it indicates that the corresponding button
 *                 was released.
 *  \param dry_run If set, it will only test if the parameter will trigger
 *                 a state change. If not set, the appropriate actions
 *                 (i.e. input state change) will be done.
 *  \return        If dry_run is set, will return true if this action will
 *                 cause a state change. If dry_run is not set, will return
 *                 false.
 */
bool PlayerController::action(PlayerAction action, int value, bool dry_run)
{
    /** If dry_run (parameter) is true, this macro tests if this action would
     *  trigger a state change in the specified variable (without actually
     *  doing it). If it will trigger a state change, the macro will
     *  immediatley return to the caller. If dry_run is false, it will only
     *  assign the new value to the variable (and not return to the user
     *  early). The do-while(0) helps using this macro e.g. in the 'then'
     *  clause of an if statement. */
#define SET_OR_TEST(var, value)                \
    do                                         \
    {                                          \
        if(dry_run)                            \
        {                                      \
            if (var != (value) ) return true;  \
        }                                      \
        else                                   \
        {                                      \
            var = value;                       \
        }                                      \
    } while(0)

    /** Basically the same as the above macro, but is uses getter/setter
     *  functions. The name of the setter/getter is set'name'(value) and
     *  get'name'(). */
#define SET_OR_TEST_GETTER(name, value)                           \
    do                                                            \
    {                                                             \
        if(dry_run)                                               \
        {                                                         \
            if (m_controls->get##name() != (value) ) return true; \
        }                                                         \
        else                                                      \
        {                                                         \
            m_controls->set##name(value);                         \
        }                                                         \
    } while(0)

    switch (action)
    {
    case PA_STEER_LEFT:
        SET_OR_TEST(m_steer_val_l, value);
        if (value)
        {
            SET_OR_TEST(m_steer_val, value);
            if (m_controls->getSkidControl() == KartControl::SC_NO_DIRECTION)
                SET_OR_TEST_GETTER(SkidControl, KartControl::SC_LEFT);
        }
        else
            SET_OR_TEST(m_steer_val, m_steer_val_r);
        break;
    case PA_STEER_RIGHT:
        SET_OR_TEST(m_steer_val_r, -value);
        if (value)
        {
            SET_OR_TEST(m_steer_val, -value);
            if (m_controls->getSkidControl() == KartControl::SC_NO_DIRECTION)
                SET_OR_TEST_GETTER(SkidControl, KartControl::SC_RIGHT);
        }
        else
            SET_OR_TEST(m_steer_val, m_steer_val_l);

        break;
    case PA_ACCEL:
    {
        uint16_t v16 = (uint16_t)value;
        SET_OR_TEST(m_prev_accel, v16);
        if (v16)
        {
            SET_OR_TEST_GETTER(Accel, v16 / 32768.0f);
            SET_OR_TEST_GETTER(Brake, false);
            SET_OR_TEST_GETTER(Nitro, m_prev_nitro);
        }
        else
        {
            SET_OR_TEST_GETTER(Accel, 0.0f);
            SET_OR_TEST_GETTER(Brake, m_prev_brake);
            SET_OR_TEST_GETTER(Nitro, false);
        }
        break;
    }
    case PA_BRAKE:
        SET_OR_TEST(m_prev_brake, value!=0);
        // let's consider below that to be a deadzone
        if(value > 32768/2)
        {
            SET_OR_TEST_GETTER(Brake, true);
            SET_OR_TEST_GETTER(Accel, 0.0f);
            SET_OR_TEST_GETTER(Nitro, false);
        }
        else
        {
            SET_OR_TEST_GETTER(Brake, false);
            SET_OR_TEST_GETTER(Accel, m_prev_accel/32768.0f);
            // Nitro still depends on whether we're accelerating
            SET_OR_TEST_GETTER(Nitro, m_prev_nitro && m_prev_accel);
        }
        break;
    case PA_NITRO:
        // This basically keeps track whether the button still is being pressed
        SET_OR_TEST(m_prev_nitro, value != 0 );
        // Enable nitro only when also accelerating
        SET_OR_TEST_GETTER(Nitro, ((value!=0) && m_controls->getAccel()) );
        break;
    case PA_RESCUE:
        SET_OR_TEST_GETTER(Rescue, value!=0);
        break;
    case PA_FIRE:
        SET_OR_TEST_GETTER(Fire, value!=0);
        break;
    case PA_LOOK_BACK:
        SET_OR_TEST_GETTER(LookBack, value!=0);
        break;
    case PA_DRIFT:
        if (value == 0)
        {
            SET_OR_TEST_GETTER(SkidControl, KartControl::SC_NONE);
        }
        else if (m_controls->getSkidControl() == KartControl::SC_NONE)
        {
            if (m_steer_val == 0)
            {
                SET_OR_TEST_GETTER(SkidControl, KartControl::SC_NO_DIRECTION);
            }
            else
            {
                SET_OR_TEST_GETTER(SkidControl, m_steer_val<0
                                                ? KartControl::SC_RIGHT
                                                : KartControl::SC_LEFT  );
            }
        }
        break;
    case PA_PAUSE_RACE:
        if (value != 0) StateManager::get()->escapePressed();
        break;
    default:
       break;
    }
    if (dry_run) return false;
    return true;
#undef SET_OR_TEST
#undef SET_OR_TEST_GETTER
}   // action

//-----------------------------------------------------------------------------
void PlayerController::actionFromNetwork(PlayerAction p_action, int value,
                                         int value_l, int value_r)
{
    m_steer_val_l = value_l;
    m_steer_val_r = value_r;
    PlayerController::action(p_action, value, /*dry_run*/false);
}   // actionFromNetwork

//-----------------------------------------------------------------------------
/** Handles steering for a player kart.
 */
void PlayerController::steer(int ticks, int steer_val)
{
    // Get the old value, compute the new steering value,
    // and set it at the end of this function
    float steer = m_controls->getSteer();
    if(stk_config->m_disable_steer_while_unskid &&
        m_controls->getSkidControl()==KartControl::SC_NONE &&
       m_kart->getSkidding()->getVisualSkidRotation()!=0)
    {
        steer = 0;
    }

    // Amount the steering is changed for digital devices.
    // If the steering is 'back to straight', a different steering
    // change speed is used.
    float dt = stk_config->ticks2Time(ticks);
    const float STEER_CHANGE = ( (steer_val<=0 && steer<0) ||
                                 (steer_val>=0 && steer>0)   )
                     ? dt/m_kart->getKartProperties()->getTurnTimeResetSteer()
                     : dt/m_kart->getTimeFullSteer(fabsf(steer));
    if (steer_val < 0)
    {
        steer += STEER_CHANGE;
        steer = std::min(steer, -steer_val/32767.0f);
    }
    else if(steer_val > 0)
    {
        steer -= STEER_CHANGE;
        steer = std::max(steer, -steer_val/32767.0f);
    }
    else
    {   // no key is pressed
        if(steer>0.0f)
        {
            steer -= STEER_CHANGE;
            if(steer<0.0f) steer=0.0f;
        }
        else
        {   // steer<=0.0f;
            steer += STEER_CHANGE;
            if(steer>0.0f) steer=0.0f;
        }   // if steer<=0.0f
    }   // no key is pressed
    m_controls->setSteer(std::min(1.0f, std::max(-1.0f, steer)) );

}   // steer

//-----------------------------------------------------------------------------
/** Callback when the skidding bonus is triggered. The player controller
 *  resets the current steering to 0, which makes the kart easier to control.
 */
void PlayerController::skidBonusTriggered()
{
    m_controls->setSteer(0);
}   // skidBonusTriggered

//-----------------------------------------------------------------------------
/** Updates the player kart, called once each timestep.
 */
void PlayerController::update(int ticks)
{
    updateManualControls(ticks);
    if (m_kids_assist)
        applyKidsAssist(ticks);
}

//-----------------------------------------------------------------------------
void PlayerController::updateManualControls(int ticks)
{
    steer(ticks, m_steer_val);

    if (World::getWorld()->isStartPhase())
    {
        if ((m_controls->getAccel() || m_controls->getBrake()||
            m_controls->getNitro()) && !NetworkConfig::get()->isNetworking())
        {
            // Only give penalty time in READY_PHASE.
            // Penalty time check makes sure it doesn't get rendered on every
            // update.
            if (m_penalty_ticks == 0 &&
                World::getWorld()->getPhase() == WorldStatus::READY_PHASE)
            {
                displayPenaltyWarning();
            }   // if penalty_time = 0
            m_controls->setBrake(false);
        }   // if key pressed

        return;
    }   // if isStartPhase

    if (m_penalty_ticks != 0 &&
        World::getWorld()->getTicksSinceStart() < m_penalty_ticks)
    {
        m_controls->setBrake(false);
        m_controls->setAccel(0.0f);
        return;
    }

    // Only accept rescue if there is no kart animation is already playing
    // (e.g. if an explosion happens, wait till the explosion is over before
    // starting any other animation).
    if ( m_controls->getRescue() && !m_kart->getKartAnimation() )
    {
        RescueAnimation::create(m_kart);
        m_controls->setRescue(false);
    }
}   // update

//-----------------------------------------------------------------------------
void PlayerController::applyKidsAssist(int ticks)
{
    auto& controls = m_kart->getControls();
    controls = m_manual_controls;
    auto* world = dynamic_cast<LinearWorld*>(World::getWorld());
    KidsDrivingAssist::Frame frame;
    frame.active = world && world->isActiveRacePhase() &&
        !m_kart->getKartAnimation() && !m_kart->hasFinishedRace() &&
        !NetworkConfig::get()->isNetworking() &&
        (!history || !history->replayHistory()) &&
        (!m_kids_keyboard_only || m_kids_keyboard_active) &&
        world->getTicksSinceStart() >= m_penalty_ticks;
    frame.dt = stk_config->ticks2Time(ticks);
    frame.steer = m_manual_controls.getSteer();
    frame.steer_intent = -m_steer_val / 32768.0f;
    frame.accel = m_manual_controls.getAccel();
    frame.brake = m_manual_controls.getBrake();
    frame.fire = m_manual_controls.getFire();
    if (frame.active)
    {
        frame.brake = frame.brake || m_prev_brake;
        frame.speed = m_kart->getSpeed();
        frame.grounded = m_kart->isOnGround();
        frame.x = m_kart->getXYZ().getX();
        frame.y = m_kart->getXYZ().getY();
        frame.z = m_kart->getXYZ().getZ();
        const auto* powerup = m_kart->getPowerup();
        frame.has_item = powerup && powerup->getNum() > 0;
        if (frame.grounded)
            readRoad(*m_kart, *world, frame);
    }

    const auto out = m_kids_assist->update(frame);
    if (frame.active && (out.steer != frame.steer || out.accel != frame.accel ||
        out.brake != frame.brake || out.fire != frame.fire || out.rescue))
        world->markKidsAssistanceUsed();
    controls.setSteer(out.steer);
    controls.setAccel(out.accel);
    controls.setBrake(out.brake);
    controls.setFire(out.fire);
    if (out.brake)
        controls.setNitro(false);
    else if (frame.active && out.accel > 0.0f && m_prev_nitro)
        // The kids layout has no manual throttle. Use the effective assisted
        // throttle to honor a held nitro key while the kart is accelerating.
        controls.setNitro(true);
    if (out.rescue)
        RescueAnimation::create(m_kart, /*is_auto_rescue*/true);
}

//-----------------------------------------------------------------------------
/** Called when a kart hits or uses a zipper.
 */
void PlayerController::handleZipper(bool play_sound)
{
    m_kart->showZipperFire();
}   // handleZipper

//-----------------------------------------------------------------------------
bool PlayerController::saveState(BareNetworkString *buffer) const
{
    // NOTE: when the size changes, the AIBaseController::saveState and
    // restore state MUST be adjusted!!
    int steer_abs = std::abs(m_steer_val);
    buffer->addUInt16((uint16_t)steer_abs).addUInt16(m_prev_accel)
        .addUInt8((m_prev_brake ? 1 : 0) | (m_prev_nitro ? 2 : 0));
    return m_steer_val < 0;
}   // copyToBuffer

//-----------------------------------------------------------------------------
void PlayerController::rewindTo(BareNetworkString *buffer)
{
    // NOTE: when the size changes, the AIBaseController::saveState and
    // restore state MUST be adjusted!!
    m_steer_val  = buffer->getUInt16();
    m_prev_accel = buffer->getUInt16();
    uint8_t c = buffer->getUInt8();
    m_prev_brake = (c & 1) != 0;
    m_prev_nitro = (c & 2) != 0;
}   // rewindTo

// ----------------------------------------------------------------------------
core::stringw PlayerController::getName(bool include_handicap_string) const
{
    core::stringw name = m_kart->getName();
    if (NetworkConfig::get()->isNetworking())
    {
        const RemoteKartInfo& rki = RaceManager::get()->getKartInfo(
            m_kart->getWorldKartId());
        name = rki.getPlayerName();
        if (include_handicap_string && rki.getHandicap() == HANDICAP_MEDIUM)
        {
#ifdef SERVER_ONLY
            name += L" (handicapped)";
#else
            name = _("%s (handicapped)", name);
#endif
        }
    }
    return name;
}   // getName

// ----------------------------------------------------------------------------
void PlayerController::displayPenaltyWarning()
{
    m_penalty_ticks = stk_config->m_penalty_ticks;
}   // displayPenaltyWarning
