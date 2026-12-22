// SPDX-License-Identifier: GPL-3.0-or-later

#include "utils/android_lan_controller.hpp"

#ifdef ANDROID
#include <SDL_system.h>
#include <jni.h>
#include <atomic>

static std::atomic<bool> phone_connected(false);

extern "C" JNIEXPORT void JNICALL setLanControllerConnectedJNI(
    JNIEnv*, jclass, jboolean connected)
{
    phone_connected.store(connected, std::memory_order_relaxed);
}

bool AndroidLanController::hasConnectedPhone()
{
    return phone_connected.load(std::memory_order_relaxed);
}

static void callActivity(const char* name, const char* signature, const jvalue* args)
{
    auto* env = static_cast<JNIEnv*>(SDL_AndroidGetJNIEnv());
    if (!env)
        return;
    auto activity = static_cast<jobject>(SDL_AndroidGetActivity());
    if (!activity)
        return;

    jclass activity_class = env->GetObjectClass(activity);
    if (activity_class)
    {
        const jmethodID method = env->GetMethodID(activity_class, name, signature);
        if (method)
            env->CallVoidMethodA(activity, method, args);
        env->DeleteLocalRef(activity_class);
    }
    if (env->ExceptionCheck())
    {
        env->ExceptionDescribe();
        env->ExceptionClear();
    }
    env->DeleteLocalRef(activity);
}

void AndroidLanController::showDialog()
{
    callActivity("showLanControllerDialog", "()V", nullptr);
}

void AndroidLanController::publishRaceMode(bool racing)
{
    jvalue arg;
    arg.z = racing;
    callActivity("setLanControllerRaceMode", "(Z)V", &arg);
}
#endif
