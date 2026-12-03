// SPDX-License-Identifier: GPL-2.0-or-later
#include "CelestiaHttp.h"

#include <array>
#include <limits>
#include <mutex>
#include <stdexcept>
#include <unordered_map>

#include <celscript/common/httpdownload.h>

namespace
{
using namespace celestia::scripts;

JavaVM *vm;
jclass transport;
jmethodID start, take, cancelRequest;
jfieldID status, headers, body, error;

// Workers receive non-reused tickets, not native pointers. Revocation never
// waits for disk I/O; an in-flight write owns its stage until it returns.
struct Stage
{
    explicit Stage(const std::string &name) : path(name) {}
    std::string path;
    std::shared_ptr<HttpDownload> file;
    bool writing{}, revoked{}, finished{};
};
std::mutex stagesMutex;
std::unordered_map<jlong, std::shared_ptr<Stage>> stages;
jlong lastTicket{};

jlong registerStage(const std::string &path)
{
    auto stage = std::make_shared<Stage>(path);
    std::lock_guard lock(stagesMutex);
    if (lastTicket == std::numeric_limits<jlong>::max())
        throw std::overflow_error("HTTP download tickets exhausted");
    auto id = ++lastTicket;
    stages.emplace(id, std::move(stage));
    return id;
}

std::shared_ptr<Stage> revokeStage(jlong id)
{
    if (!id) return nullptr;
    std::lock_guard lock(stagesMutex);
    auto it = stages.find(id);
    if (it == stages.end()) return nullptr;
    auto stage = it->second;
    if (stage->writing)
    {
        // The worker's finally block closes and unlinks the partial file.
        stage->revoked = true;
        return nullptr;
    }
    stages.erase(it);
    return stage;
}

JNIEnv *currentEnv()
{
    JNIEnv *env = nullptr;
    vm->GetEnv(reinterpret_cast<void **>(&env), JNI_VERSION_1_6);
    return env;
}

struct JniError {};

void check(JNIEnv *env)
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

jsize size(std::size_t n)
{
    if (n > std::numeric_limits<jsize>::max())
        throw JniError{};
    return static_cast<jsize>(n);
}

jbyteArray bytes(JNIEnv *env, const std::string &value)
{
    auto n = size(value.size());
    auto array = env->NewByteArray(n);
    check(env);
    if (n > 0)
        env->SetByteArrayRegion(array, 0, n, reinterpret_cast<const jbyte *>(value.data()));
    check(env);
    return array;
}

std::string readBytes(JNIEnv *env, jobject object)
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

class Request final : public HttpRequest
{
public:
    jobject handle{};
    jlong downloadId{};
    ~Request() override { cancel(); }

    void cancel() noexcept override
    {
        revokeStage(std::exchange(downloadId, 0));
        if (handle == nullptr)
            return;
        // Core only operates on requests on the attached scripting thread.
        auto *env = currentEnv();
        env->CallVoidMethod(handle, cancelRequest);
        if (env->ExceptionCheck())
            env->ExceptionClear();
        env->DeleteGlobalRef(std::exchange(handle, nullptr));
    }

    std::optional<HttpResponse> takeResponse() noexcept override
    {
        if (!handle)
            return std::nullopt;
        auto *env = currentEnv();
        try
        {
            LocalFrame frame(env);
            auto result = env->CallObjectMethod(handle, take);
            check(env);
            if (!result)
                return std::nullopt;
            HttpResponse response;
            response.status = env->GetIntField(result, status);
            response.body = readBytes(env, env->GetObjectField(result, body));
            response.error = readBytes(env, env->GetObjectField(result, error));
            auto fields = static_cast<jobjectArray>(env->GetObjectField(result, headers));
            check(env);
            for (jsize i = 0, count = env->GetArrayLength(fields); i < count; i += 2)
            {
                auto name = readBytes(env, env->GetObjectArrayElement(fields, i));
                auto value = readBytes(env, env->GetObjectArrayElement(fields, i + 1));
                response.headers.emplace_back(std::move(name), std::move(value));
            }
            bool saving = downloadId != 0;
            auto stage = revokeStage(std::exchange(downloadId, 0));
            if (saving && response.error.empty() && response.status >= 200 && response.status < 300)
            {
                if (!stage || !stage->finished)
                    throw JniError{};
                response.download = std::move(stage->file);
            }
            env->DeleteGlobalRef(std::exchange(handle, nullptr));
            return response;
        }
        catch (...)
        {
            cancel();
            HttpResponse response;
            response.error = "HTTP JNI error";
            return response;
        }
    }
};
} // namespace

extern "C" JNIEXPORT jboolean JNICALL
Java_space_celestia_celestia_CelxHttp_writeDownload(JNIEnv *env, jclass, jlong id, jbyteArray bytes, jint count)
{
    try
    {
        std::shared_ptr<Stage> stage;
        {
            std::lock_guard lock(stagesMutex);
            auto it = stages.find(id);
            if (it == stages.end() || it->second->revoked) return JNI_FALSE;
            stage = it->second;
            stage->writing = true;
        }
        if (stage->finished) return JNI_FALSE;
        if (!stage->file) stage->file = HttpDownload::create(stage->path);
        if (!stage->file) return JNI_FALSE;
        if (!bytes)
        {
            if (count != 0 || !stage->file->finish()) return JNI_FALSE;
            stage->finished = true;
            return JNI_TRUE;
        }
        std::array<jbyte, 8192> chunk;
        if (count < 0 || static_cast<std::size_t>(count) > chunk.size() || count > env->GetArrayLength(bytes))
            return JNI_FALSE;
        env->GetByteArrayRegion(bytes, 0, count, chunk.data());
        check(env);
        return stage->file->write(chunk.data(), count);
    }
    catch (...)
    {
        return JNI_FALSE;
    }
}

extern "C" JNIEXPORT void JNICALL
Java_space_celestia_celestia_CelxHttp_releaseDownload(JNIEnv *, jclass, jlong id)
{
    std::shared_ptr<Stage> stage;
    std::lock_guard lock(stagesMutex);
    auto it = stages.find(id);
    if (it == stages.end()) return;
    stage = it->second;
    stage->writing = false;
    if (stage->revoked || !stage->finished)
        stages.erase(it);
}

bool initCelestiaHttp(JavaVM *javaVm, JNIEnv *env)
{
    vm = javaVm;
    auto type = env->FindClass("space/celestia/celestia/CelxHttp");
    if (!type) return false;
    start = env->GetStaticMethodID(type, "startNative", "([B[B[[B[BJIIIIJI)Lspace/celestia/celestia/CelxHttp;");
    if (!start) return false;
    take = env->GetMethodID(type, "take", "()Lspace/celestia/celestia/CelxHttp$Result;");
    if (!take) return false;
    cancelRequest = env->GetMethodID(type, "cancel", "()V");
    if (!cancelRequest) return false;
    auto result = env->FindClass("space/celestia/celestia/CelxHttp$Result");
    if (!result) return false;
    status = env->GetFieldID(result, "status", "I");
    if (!status) return false;
    headers = env->GetFieldID(result, "headers", "[[B");
    if (!headers) return false;
    body = env->GetFieldID(result, "body", "[B");
    if (!body) return false;
    error = env->GetFieldID(result, "error", "[B");
    if (!error) return false;
    transport = static_cast<jclass>(env->NewGlobalRef(type));
    return transport != nullptr;
}

std::unique_ptr<celestia::scripts::HttpRequest>
startCelestiaHttp(const celestia::scripts::HttpRequestOptions &options) noexcept
{
    auto *env = currentEnv();
    try
    {
        LocalFrame frame(env);
        auto request = std::make_unique<Request>();
        auto byteArrayClass = env->FindClass("[B");
        check(env);
        auto fields = env->NewObjectArray(size(options.headers.size() * 2), byteArrayClass, nullptr);
        check(env);
        jsize i = 0;
        for (const auto &[name, value] : options.headers)
        {
            for (auto *s : { &name, &value })
            {
                auto array = bytes(env, *s);
                env->SetObjectArrayElement(fields, i++, array);
                check(env);
                env->DeleteLocalRef(array);
            }
        }
        if (!options.saveTo.empty())
            request->downloadId = registerStage(options.saveTo);
        auto local = env->CallStaticObjectMethod(transport, start, bytes(env, options.url),
            bytes(env, options.method), fields, bytes(env, options.body),
            static_cast<jlong>(options.timeout.count()), size(options.maxResponseBytes),
            size(options.maxRedirects), size(MaxHttpHeaderBytes), size(MaxHttpResponseHeaders),
            request->downloadId, size(MaxHttpDownloadBytes));
        check(env);
        if (!local)
            return nullptr;
        request->handle = env->NewGlobalRef(local);
        if (!request->handle)
        {
            env->ExceptionClear();
            env->CallVoidMethod(local, cancelRequest);
            check(env);
            return nullptr;
        }
        return request;
    }
    catch (...)
    {
        return nullptr;
    }
}
