// SPDX-License-Identifier: GPL-3.0-or-later

#include "utils/android_lan_controller.hpp"

#ifdef ANDROID
#include <SDL_system.h>
#include <jni.h>

void AndroidLanController::showDialog()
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
        jmethodID show_dialog = env->GetMethodID(activity_class,
            "showLanControllerDialog", "()V");
        if (show_dialog)
            env->CallVoidMethod(activity, show_dialog);
        env->DeleteLocalRef(activity_class);
    }
    if (env->ExceptionCheck())
    {
        env->ExceptionDescribe();
        env->ExceptionClear();
    }
    env->DeleteLocalRef(activity);
}
#endif
