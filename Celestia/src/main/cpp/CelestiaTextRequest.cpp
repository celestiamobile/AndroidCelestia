// SPDX-License-Identifier: GPL-2.0-or-later
#include "CelestiaTextRequest.h"
#include "CelestiaJniBytes.h"

namespace
{
using namespace celestia::jni;
using namespace celestia::scripts;

JavaVM *vm;
jmethodID start, dismiss;
jfieldID finished, text;

JNIEnv *currentEnv()
{
    JNIEnv *env = nullptr;
    vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6);
    return env;
}

class Request final : public TextRequest
{
public:
    jobject handle{};

    ~Request() override
    {
        if (!handle) return;
        auto *env = currentEnv();
        const bool detached = !env;
        if (detached && vm->AttachCurrentThread(&env, nullptr) != JNI_OK) return;
        env->CallVoidMethod(handle, dismiss);
        if (env->ExceptionCheck()) env->ExceptionClear();
        env->DeleteGlobalRef(handle);
        if (detached) vm->DetachCurrentThread();
    }

    std::optional<TextResponse> takeResponse() noexcept override
    {
        auto *env = currentEnv();
        try
        {
            if (!env) return TextRequestError::Failed;
            if (!env->GetBooleanField(handle, finished)) return std::nullopt;
            LocalFrame frame(env);
            auto value = env->GetObjectField(handle, text);
            check(env);
            if (!value) return TextRequestError::Cancelled;
            return readBytes(env, value);
        }
        catch (const JniError&) { return TextRequestError::Failed; }
        catch (const std::bad_alloc&) { return TextRequestError::Failed; }
    }
};
} // namespace

bool initCelestiaTextRequest(JavaVM *javaVm, JNIEnv *env, jclass appCore)
{
    vm = javaVm;
    auto type = env->FindClass("space/celestia/celestia/CelxTextRequest");
    if (!type) return false;
    start = env->GetMethodID(appCore, "onTextRequested", "([B[B[B[B[B)Lspace/celestia/celestia/CelxTextRequest;");
    if (!start) return false;
    dismiss = env->GetMethodID(type, "dismiss", "()V");
    if (!dismiss) return false;
    finished = env->GetFieldID(type, "finished", "Z");
    if (!finished) return false;
    text = env->GetFieldID(type, "text", "[B");
    return text != nullptr;
}

std::unique_ptr<celestia::scripts::TextRequest>
startCelestiaTextRequest(jobject core, const celestia::scripts::TextRequestOptions &options) noexcept
{
    auto *env = currentEnv();
    try
    {
        LocalFrame frame(env);
        auto request = std::make_unique<Request>();
        auto local = env->CallObjectMethod(core, start, bytes(env, options.scriptPath),
            bytes(env, options.title), bytes(env, options.message), bytes(env, options.placeholder),
            bytes(env, options.initial));
        check(env);
        if (!local) return nullptr;
        request->handle = env->NewGlobalRef(local);
        if (!request->handle)
        {
            env->ExceptionClear();
            env->CallVoidMethod(local, dismiss);
            check(env);
            return nullptr;
        }
        return request;
    }
    catch (const JniError&) { return nullptr; }
    catch (const std::bad_alloc&) { return nullptr; }
}
