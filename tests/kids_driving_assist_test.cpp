// SuperTuxKart - a fun racing game with go-kart
//
// SPDX-License-Identifier: GPL-3.0-or-later

#include "karts/controller/kids_driving_assist.hpp"

#include <cassert>
#include <cstdio>
#include <initializer_list>

namespace
{
    using Assist = KidsDrivingAssist;

    Assist::Frame racing()
    {
        Assist::Frame frame;
        frame.dt = 0.1f;
        frame.active = true;
        frame.grounded = true;
        frame.has_road = true;
        frame.can_rescue = true;
        return frame;
    }

    void testAccelerateAndBrake()
    {
        Assist assist({true, true, true, true, false});
        auto f = racing();
        assert(assist.update(f).accel > 0.5f);
        f.safe_speed = 8.0f;
        f.speed = 12.0f;
        const auto corner = assist.update(f);
        assert(corner.accel == 0.0f && corner.brake);

        f.accel = 1.0f;
        f.speed = 0.0f;
        f.brake = true;
        auto controls = assist.update(f);
        assert(controls.accel == 0.0f && controls.brake);
        f.speed = -1.0f;
        controls = assist.update(f);
        assert(controls.accel == 0.0f && controls.brake);
        f.brake = false;
        f.accel = 0.0f;
        controls = assist.update(f);
        assert(controls.accel == 0.0f && !controls.brake);
        f.speed = 0.0f;
        assert(assist.update(f).accel > 0.5f);

        f.active = false;
        assert(assist.update(f).accel == 0.0f);
    }

    void testSteering()
    {
        for (const float dir : {-1.0f, 1.0f})
        {
            Assist assist({true, false, true, false, false});
            auto f = racing();
            f.steer_intent = dir;
            f.steer = dir;
            const auto first = assist.update(f);
            assert(first.steer * dir > 0.0f && first.steer * dir <= 0.31f);
            for (int i = 0; i < 4; ++i)
                assert(assist.update(f).steer * dir > 0.0f);
            f.lateral_fraction = dir * 0.75f;
            f.predicted_fraction = dir * 1.2f;
            f.edge_steer = -dir * 0.8f;
            for (int i = 0; i < 8; ++i)
                assist.update(f);
            assert(assist.update(f).steer * dir < 0.0f);

            f.grounded = false;
            assert(assist.update(f).steer == f.steer);
            f.grounded = true;
            f.has_road = false;
            assert(assist.update(f).steer == f.steer);
        }
    }

    void testRescue()
    {
        Assist assist({true, true, true, true, false});
        auto f = racing();
        for (int i = 0; i < 60; ++i)
        {
            f.x += 0.12f;
            assert(!assist.update(f).rescue);
        }
        f.brake = true;
        for (int i = 0; i < 35; ++i)
            assert(!assist.update(f).rescue);
        f.brake = false;
        for (int i = 0; i < 24; ++i)
            assert(!assist.update(f).rescue);
        bool rescued = false;
        for (int i = 0; i < 4; ++i)
            rescued = assist.update(f).rescue || rescued;
        assert(rescued);

        // A recovery animation is inactive and must preserve the cooldown.
        f.active = false;
        assert(!assist.update(f).rescue);
        f.active = true;
        for (int i = 0; i < 40; ++i)
            assert(!assist.update(f).rescue);
        f.can_rescue = false;
        for (int i = 0; i < 80; ++i)
            assert(!assist.update(f).rescue);
    }

    void testItemsAndDisabled()
    {
        Assist assist({true, false, false, false, true});
        auto f = racing();
        f.has_item = true;
        for (int i = 0; i < 7; ++i)
            assert(!assist.update(f).fire);
        assert(assist.update(f).fire);
        assert(!assist.update(f).fire);
        f.fire = true;
        assert(assist.update(f).fire);
        f.fire = false;
        f.has_item = false;
        for (int i = 0; i < 10; ++i)
            assert(!assist.update(f).fire);

        Assist items_off({true, false, false, false, false});
        Assist all_off({false, true, true, true, true});
        f.has_item = true;
        f.steer = 0.4f;
        f.accel = 0.3f;
        for (int i = 0; i < 40; ++i)
        {
            assert(!items_off.update(f).fire);
            const auto controls = all_off.update(f);
            assert(controls.steer == f.steer && controls.accel == f.accel &&
                   controls.brake == f.brake && controls.fire == f.fire &&
                   !controls.rescue);
        }
    }
}

int main()
{
    testAccelerateAndBrake();
    testSteering();
    testRescue();
    testItemsAndDisabled();
    std::puts("Kids driving assistance: 4 test groups passed.");
}
