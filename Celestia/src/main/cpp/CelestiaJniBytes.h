// SPDX-License-Identifier: GPL-2.0-or-later
#pragma once

#include <jni.h>
#include <limits>
#include <string>
#include <string_view>

namespace celestia::jni
{
struct JniError {};

inline void check(JNIEnv *env)
{
    if (env->ExceptionCheck())
    {
        env->ExceptionClear();
        throw JniError{};
    }
}

class LocalFrame
{
public:
    explicit LocalFrame(JNIEnv *e) : env(e)
    {
        if (env == nullptr)
            throw JniError{};
        if (env->PushLocalFrame(16) < 0)
        {
            env->ExceptionClear();
            throw JniError{};
        }
    }
    ~LocalFrame() { env->PopLocalFrame(nullptr); }
private:
    JNIEnv *env;
};

inline jsize size(std::size_t n)
{
    if (n > std::numeric_limits<jsize>::max())
        throw JniError{};
    return static_cast<jsize>(n);
}

inline jbyteArray bytes(JNIEnv *env, std::string_view value)
{
    auto n = size(value.size());
    auto array = env->NewByteArray(n);
    check(env);
    if (n > 0)
        env->SetByteArrayRegion(array, 0, n, reinterpret_cast<const jbyte *>(value.data()));
    check(env);
    return array;
}

inline std::string readBytes(JNIEnv *env, jobject object)
{
    check(env);
    auto array = static_cast<jbyteArray>(object);
    auto n = env->GetArrayLength(array);
    std::string value(n, '\0');
    if (n > 0)
        env->GetByteArrayRegion(array, 0, n, reinterpret_cast<jbyte *>(value.data()));
    check(env);
    env->DeleteLocalRef(array);
    return value;
}
} // namespace celestia::jni
