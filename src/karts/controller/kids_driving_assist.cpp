// SuperTuxKart - a fun racing game with go-kart
//
// SPDX-License-Identifier: GPL-3.0-or-later

#include "karts/controller/kids_driving_assist.hpp"

#include <algorithm>
#include <cmath>

namespace
{
    float clamp(float value, float min, float max)
    {
        return std::max(min, std::min(value, max));
    }

    constexpr float STALLED_SPEED = 1.8f; // m/s
    constexpr float STALLED_TIME = 2.5f;
    constexpr float RESCUE_COOLDOWN = 4.0f;
    constexpr float ITEM_DELAY = 0.8f;
}

void KidsDrivingAssist::reset()
{
    m_steer = 0.0f;
    m_stalled = 0.0f;
    m_rescue_cooldown = 0.0f;
    m_item_time = 0.0f;
    m_has_anchor = false;
    m_was_reversing = false;
}

KidsDrivingAssist::Controls KidsDrivingAssist::update(const Frame& f)
{
    Controls out{f.steer, f.accel, f.brake, f.fire, false};
    if (!m_settings.enabled)
        return out;

    if (!f.active || f.dt <= 0.0f)
    {
        m_steer = f.steer;
        m_stalled = 0.0f;
        m_item_time = 0.0f;
        m_has_anchor = false;
        m_was_reversing = false;
        return out;
    }

    m_rescue_cooldown = std::max(0.0f, m_rescue_cooldown - f.dt);
    if (f.brake)
        m_was_reversing = f.speed < -0.5f;
    else if (f.speed >= -0.5f)
        m_was_reversing = false;

    if (f.brake || m_was_reversing)
    {
        out.accel = 0.0f;
        m_steer = f.steer;
        m_has_anchor = false;
        m_stalled = 0.0f;
        m_item_time = 0.0f;
        return out;
    }

    const bool guide = m_settings.steer && f.has_road && f.grounded;
    if (guide)
    {
        // A direction press moves the kart within the corridor. Near the
        // predicted outside edge, blend towards a short inward target.
        const float risk = std::max(std::abs(f.lateral_fraction),
                                    std::abs(f.predicted_fraction));
        const float edge_weight = clamp((risk - 0.55f) / 0.55f, 0.0f, 1.0f);
        const float manual_weight = 0.65f * std::abs(f.steer_intent);
        const float desired = clamp(f.center_steer * (1.0f - manual_weight) +
                                    f.steer * 0.75f, -1.0f, 1.0f);
        const float target = desired * (1.0f - edge_weight) +
                             f.edge_steer * edge_weight;
        m_steer += clamp(target - m_steer, -3.0f * f.dt, 3.0f * f.dt);
        out.steer = m_steer;
    }
    else
    {
        m_steer = f.steer;
    }

    if (m_settings.auto_accelerate && f.grounded && out.accel == 0.0f)
    {
        const float target_speed = guide ? f.safe_speed : 13.0f;
        out.accel = 0.8f * clamp((target_speed - f.speed) / 3.5f, 0.0f, 1.0f);
        // Active assist braking only applies while moving forward at speed.
        out.brake = f.speed > target_speed + 2.0f;
    }

    if (m_settings.rescue && f.can_rescue && f.grounded &&
        m_rescue_cooldown == 0.0f && std::abs(f.speed) < STALLED_SPEED &&
        (f.accel > 0.0f || m_settings.auto_accelerate))
    {
        const float dx = f.x - m_anchor_x;
        const float dy = f.y - m_anchor_y;
        const float dz = f.z - m_anchor_z;
        if (!m_has_anchor || dx * dx + dy * dy + dz * dz >= 1.0f)
        {
            m_anchor_x = f.x;
            m_anchor_y = f.y;
            m_anchor_z = f.z;
            m_has_anchor = true;
            m_stalled = 0.0f;
        }
        m_stalled += f.dt;
        if (m_stalled >= STALLED_TIME)
        {
            out.rescue = true;
            m_rescue_cooldown = RESCUE_COOLDOWN;
            m_has_anchor = false;
            m_stalled = 0.0f;
        }
    }
    else
    {
        m_has_anchor = false;
        m_stalled = 0.0f;
    }

    if (!m_settings.auto_items || !f.grounded || !f.has_item ||
        f.fire || out.rescue)
    {
        m_item_time = 0.0f;
    }
    else
    {
        m_item_time += f.dt;
        if (m_item_time >= ITEM_DELAY)
        {
            out.fire = true;
            m_item_time = 0.0f;
        }
    }
    return out;
}
