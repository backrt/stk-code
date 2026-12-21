// SuperTuxKart - a fun racing game with go-kart
//
// SPDX-License-Identifier: GPL-3.0-or-later

#ifndef HEADER_KIDS_DRIVING_ASSIST_HPP
#define HEADER_KIDS_DRIVING_ASSIST_HPP

/** Fixed-step driving assistance. The caller supplies game state and applies
 *  the resulting controls to the kart. */
class KidsDrivingAssist
{
public:
    struct Settings
    {
        bool enabled = false;
        bool auto_accelerate = true;
        bool steer = true;
        bool rescue = true;
        bool auto_items = false;
    };

    struct Frame
    {
        float dt = 0.0f;
        float speed = 0.0f;
        float x = 0.0f, y = 0.0f, z = 0.0f;
        float steer = 0.0f;
        float steer_intent = 0.0f;
        float accel = 0.0f;
        bool brake = false;
        bool fire = false;
        bool active = false;
        bool grounded = false;
        bool has_item = false;
        bool can_rescue = false;

        bool has_road = false;
        float center_steer = 0.0f;
        float edge_steer = 0.0f;
        float lateral_fraction = 0.0f;
        float predicted_fraction = 0.0f;
        float safe_speed = 15.0f;
    };

    struct Controls
    {
        float steer;
        float accel;
        bool brake;
        bool fire;
        bool rescue;
    };

    explicit KidsDrivingAssist(const Settings& settings) : m_settings(settings) {}
    Controls update(const Frame& frame);
    void reset();

private:
    Settings m_settings;
    float m_steer = 0.0f;
    float m_stalled = 0.0f;
    float m_rescue_cooldown = 0.0f;
    float m_item_time = 0.0f;
    float m_anchor_x = 0.0f, m_anchor_y = 0.0f, m_anchor_z = 0.0f;
    bool m_has_anchor = false;
    bool m_was_reversing = false;
};

#endif
