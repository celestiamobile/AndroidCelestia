// CelestiaRenderer.cpp
//
// Copyright (C) 2025, Celestia Development Team
//
// This program is free software; you can redistribute it and/or
// modify it under the terms of the GNU General Public License
// as published by the Free Software Foundation; either version 2
// of the License, or (at your option) any later version.

#include <jni.h>
#include <android/native_window.h>
#include <android/native_window_jni.h>
#include <array>
#include <cstring>
#include <filesystem>
#include <mutex>
#include <pthread.h>
#include <epoxy/egl.h>
#include <epoxy/gl.h>
#include <swappy/swappyGL.h>
#include <swappy/swappyGL_extra.h>
#include <celengine/render.h>
#include <celestia/celestiacore.h>
#include <celimage/image.h>
#include <celimage/imageformats.h>

#include <android/log.h>

#define LOG_INFO(...) __android_log_print(ANDROID_LOG_INFO, LOG_TAG, __VA_ARGS__)
#define LOG_ERROR(...) __android_log_print(ANDROID_LOG_ERROR, LOG_TAG, __VA_ARGS__)

#define LOG_TAG "Renderer"

#include "CelestiaJNI.h"

#ifndef NDEBUG
static void KHRONOS_APIENTRY CelestiaKHRDebugCallback(GLenum source,
                                                 GLenum type,
                                                 GLuint id,
                                                 GLenum severity,
                                                 GLsizei length,
                                                 const GLchar *message,
                                                 const void *userParam) {
    const char *sourceStr;
    switch (source) {
        case GL_DEBUG_SOURCE_API_KHR:             sourceStr = "API"; break;
        case GL_DEBUG_SOURCE_WINDOW_SYSTEM_KHR:   sourceStr = "WINDOW_SYSTEM"; break;
        case GL_DEBUG_SOURCE_SHADER_COMPILER_KHR: sourceStr = "SHADER_COMPILER"; break;
        case GL_DEBUG_SOURCE_THIRD_PARTY_KHR:     sourceStr = "THIRD_PARTY"; break;
        case GL_DEBUG_SOURCE_APPLICATION_KHR:     sourceStr = "APPLICATION"; break;
        case GL_DEBUG_SOURCE_OTHER_KHR:           sourceStr = "OTHER"; break;
        default:                                  sourceStr = "UNKNOWN"; break;
    }
    const char *typeStr;
    switch (type) {
        case GL_DEBUG_TYPE_ERROR_KHR:               typeStr = "ERROR"; break;
        case GL_DEBUG_TYPE_DEPRECATED_BEHAVIOR_KHR: typeStr = "DEPRECATED"; break;
        case GL_DEBUG_TYPE_UNDEFINED_BEHAVIOR_KHR:  typeStr = "UNDEFINED"; break;
        case GL_DEBUG_TYPE_PORTABILITY_KHR:         typeStr = "PORTABILITY"; break;
        case GL_DEBUG_TYPE_PERFORMANCE_KHR:         typeStr = "PERFORMANCE"; break;
        case GL_DEBUG_TYPE_MARKER_KHR:              typeStr = "MARKER"; break;
        case GL_DEBUG_TYPE_PUSH_GROUP_KHR:          typeStr = "PUSH_GROUP"; break;
        case GL_DEBUG_TYPE_POP_GROUP_KHR:           typeStr = "POP_GROUP"; break;
        case GL_DEBUG_TYPE_OTHER_KHR:               typeStr = "OTHER"; break;
        default:                                    typeStr = "UNKNOWN"; break;
    }
    const char *severityStr;
    switch (severity) {
        case GL_DEBUG_SEVERITY_HIGH_KHR:         severityStr = "HIGH"; break;
        case GL_DEBUG_SEVERITY_MEDIUM_KHR:       severityStr = "MEDIUM"; break;
        case GL_DEBUG_SEVERITY_LOW_KHR:          severityStr = "LOW"; break;
        case GL_DEBUG_SEVERITY_NOTIFICATION_KHR: severityStr = "NOTIFICATION"; break;
        default:                                 severityStr = "UNKNOWN"; break;
    }
    LOG_INFO("[GL_KHR_debug] source=%s type=%s id=%u severity=%s: %.*s",
             sourceStr, typeStr, id, severityStr, static_cast<int>(length), message);
}
#endif

constexpr int CELESTIA_RENDERER_FRAME_MAX = 0;
constexpr int CELESTIA_RENDERER_FRAME_60FPS = 1;
constexpr int CELESTIA_RENDERER_FRAME_30FPS = 2;
constexpr int CELESTIA_RENDERER_FRAME_20FPS = 3;

struct CelestiaSurface
{
    ANativeWindow *window{ nullptr };
    EGLSurface surface{ EGL_NO_SURFACE };
    int windowWidth{ 0 };
    int windowHeight{ 0 };
};

class CelestiaRenderer
{
public:
    CelestiaRenderer() = default;
    ~CelestiaRenderer() = default;

    bool initialize();
    void destroy();
    inline void resizeIfNeeded(int windowWidth, int windowHeight);
    inline void tickAndDraw() const;
    void start();
    void stop();
    inline void lock();
    inline void unlock();
    void pause();
    void resume();
    inline void wait();
    void setSurface(JNIEnv *env, jobject surface, bool presentation);
    void setSize(int width, int height, bool presentation);
    void setCorePointer(CelestiaCore *core);
    void makeContextCurrent();
    void setFrameRateOption(int frameRateOption);
    inline void setHasPendingTasks(bool h);

    // Offscreen rendering helpers
    void setupOffscreenBuffers();
    void cleanupOffscreenBuffers();
    void initQuadShader();
    void drawTextureToScreen(unsigned int texture);

    jobject javaObject = nullptr;

    CelestiaCore *core = nullptr;

    enum class RenderThreadMessage {
        None,
        WindowSet,
        RenderLoopExit,
    };

    RenderThreadMessage msg = RenderThreadMessage::None;

    bool enableMultisample = false;
    bool engineStartedCalled = false;

    EGLDisplay display = EGL_NO_DISPLAY;
    CelestiaSurface surface;
    CelestiaSurface presentationSurface;
    ANativeWindow *swappyWindow{ nullptr };
    EGLContext context{ EGL_NO_CONTEXT };
    EGLConfig config { nullptr };
    EGLint format {};
    int sampleCount { 0 };

    static JavaVM *jvm;
    static jmethodID flushTasksMethod;
    static jmethodID flushScreenshotTasksMethod;
    static jmethodID engineStartedMethod;

private:
    bool suspendedFlag = false;
    pthread_t threadId {};
    pthread_mutex_t msgMutex {};
    pthread_cond_t resumeCond {};

    int currentWindowWidth{ 0 };
    int currentWindowHeight{ 0 };
    bool hasPendingTasks{ false };

    // Offscreen rendering members
    unsigned int offscreenFbo{ 0 };
    unsigned int offscreenTexture{ 0 };
    unsigned int offscreenDepthRb{ 0 };
    int offscreenWidth{ 0 };
    int offscreenHeight{ 0 };

    // MSAA offscreen buffers (ES 3.0+)
    unsigned int msaaFbo{ 0 };
    unsigned int msaaColorRb{ 0 };
    unsigned int msaaDepthRb{ 0 };

    // Quad shader members
    unsigned int quadProgram{ 0 };
    int usTexture{ -1 };
    unsigned int quadVbo{ 0 };
    unsigned int quadVao{ 0 };

    static void *threadCallback(void *self);
};

JavaVM *CelestiaRenderer::jvm = nullptr;
jmethodID CelestiaRenderer::flushTasksMethod = nullptr;
jmethodID CelestiaRenderer::flushScreenshotTasksMethod = nullptr;
jmethodID CelestiaRenderer::engineStartedMethod = nullptr;

bool CelestiaRenderer::initialize()
{
    if (context == EGL_NO_CONTEXT)
    {
        const EGLint multisampleAttribs[] = {
                EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
                EGL_BLUE_SIZE, 8,
                EGL_GREEN_SIZE, 8,
                EGL_RED_SIZE, 8,
                EGL_ALPHA_SIZE, 8,
                EGL_DEPTH_SIZE, 16,
                EGL_SAMPLES, 4,
                EGL_SAMPLE_BUFFERS, 1,
                EGL_NONE
        };
        const EGLint attribs[] = {
                EGL_RENDERABLE_TYPE, EGL_OPENGL_ES3_BIT,
                EGL_BLUE_SIZE, 8,
                EGL_GREEN_SIZE, 8,
                EGL_RED_SIZE, 8,
                EGL_ALPHA_SIZE, 8,
                EGL_DEPTH_SIZE, 16,
                EGL_NONE
        };

        LOG_INFO("Initializing context");

        if ((display = eglGetDisplay(EGL_DEFAULT_DISPLAY)) == EGL_NO_DISPLAY) {
            LOG_ERROR("eglGetDisplay() returned error %d", eglGetError());
            return false;
        }

        if (!eglInitialize(display, nullptr, nullptr)) {
            LOG_ERROR("eglInitialize() returned error %d", eglGetError());
            destroy();
            return false;
        }

        // Try to get EGLConfig with MSAA for single-surface rendering
        // (Dual-surface rendering will use offscreen MSAA instead)
        const EGLint configCount = 64;
        EGLConfig configs[configCount];
        EGLint numConfigs;

        if (enableMultisample) {
            // Try MSAA config first
            if (eglChooseConfig(display, multisampleAttribs, configs, configCount, &numConfigs)) {
                for (EGLint i = 0; i < numConfigs; ++i) {
                    if (eglGetConfigAttrib(display, configs[i], EGL_NATIVE_VISUAL_ID, &format)) {
                        config = configs[i];
                        EGLint numSamples;
                        if (eglGetConfigAttrib(display, config, EGL_SAMPLES, &numSamples) && numSamples > 1)
                            sampleCount = numSamples;
                        break;
                    } else {
                        LOG_ERROR("eglGetConfigAttrib() returned error %d", eglGetError());
                    }
                }
            } else {
                LOG_ERROR("eglChooseConfig() returned error %d", eglGetError());
            }
        }

        // Fallback to non-MSAA config if MSAA not requested or unavailable
        if (config == nullptr) {
            if (!eglChooseConfig(display, attribs, configs, configCount, &numConfigs)) {
                LOG_ERROR("eglChooseConfig() returned error %d", eglGetError());
                destroy();
                return false;
            }

            for (EGLint i = 0; i < numConfigs; ++i) {
                if (eglGetConfigAttrib(display, configs[i], EGL_NATIVE_VISUAL_ID, &format)) {
                    config = configs[i];
                    break;
                } else {
                    LOG_ERROR("eglGetConfigAttrib() returned error %d", eglGetError());
                }
            }
        }

        if (config == nullptr) {
            LOG_ERROR("No suitable EGLConfig found");
            destroy();
            return false;
        }

        // Request ES 3.0 context
        const EGLint contextAttributes[] = {
                EGL_CONTEXT_CLIENT_VERSION, 3,
#ifndef NDEBUG
                EGL_CONTEXT_FLAGS_KHR, EGL_CONTEXT_OPENGL_DEBUG_BIT_KHR,
#endif
                EGL_NONE
        };

        if (!(context = eglCreateContext(display, config, nullptr, contextAttributes))) {
            LOG_ERROR("eglCreateContext() returned error %d", eglGetError());
            destroy();
            return false;
        }
    }

    if (surface.surface != EGL_NO_SURFACE) {
        eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        eglDestroySurface(display, surface.surface);
        surface.surface = EGL_NO_SURFACE;
    }

    if (presentationSurface.surface != EGL_NO_SURFACE) {
        eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        eglDestroySurface(display, presentationSurface.surface);
        presentationSurface.surface = EGL_NO_SURFACE;
    }

    if (surface.window != nullptr) {
        ANativeWindow_setBuffersGeometry(surface.window, 0, 0, format);
        if (!(surface.surface = eglCreateWindowSurface(display, config, surface.window, nullptr))) {
            LOG_ERROR("eglCreateWindowSurface() returned error %d", eglGetError());
            destroy();
            return false;
        }

        if (!eglMakeCurrent(display, surface.surface, surface.surface, context)) {
            LOG_ERROR("eglMakeCurrent() returned error %d", eglGetError());
            destroy();
            return false;
        }

#ifndef NDEBUG
        {
            const char *extensions = reinterpret_cast<const char *>(glGetString(GL_EXTENSIONS));
            if (extensions != nullptr && strstr(extensions, "GL_KHR_debug") != nullptr) {
                glEnable(GL_DEBUG_OUTPUT_KHR);
                glEnable(GL_DEBUG_OUTPUT_SYNCHRONOUS_KHR);
                glDebugMessageCallbackKHR(CelestiaKHRDebugCallback, nullptr);
                glDebugMessageControlKHR(GL_DONT_CARE, GL_DONT_CARE, GL_DONT_CARE, 0, nullptr, GL_TRUE);
            }
        }
#endif
    } else {
        eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
    }

    if (presentationSurface.window != nullptr) {
        ANativeWindow_setBuffersGeometry(presentationSurface.window, 0, 0, format);
        if (!(presentationSurface.surface = eglCreateWindowSurface(display, config, presentationSurface.window, nullptr))) {
            LOG_ERROR("eglCreateWindowSurface() returned error %d", eglGetError());
            destroy();
            return false;
        }

        if (!eglMakeCurrent(display, presentationSurface.surface, presentationSurface.surface, context)) {
            LOG_ERROR("eglMakeCurrent() returned error %d", eglGetError());
            destroy();
            return false;
        }

        
    }
    return true;
}

void CelestiaRenderer::destroy()
{
    LOG_INFO("Destroying context");

    cleanupOffscreenBuffers();

    if (context != EGL_NO_CONTEXT)
    {
        eglMakeCurrent(display, EGL_NO_SURFACE, EGL_NO_SURFACE, EGL_NO_CONTEXT);
        eglDestroyContext(display, context);
        if (surface.surface != EGL_NO_SURFACE)
            eglDestroySurface(display, surface.surface);
        if (presentationSurface.surface != EGL_NO_SURFACE)
            eglDestroySurface(display, presentationSurface.surface);
        eglTerminate(display);
    }
    display = EGL_NO_DISPLAY;
    surface.surface = EGL_NO_SURFACE;
    presentationSurface.surface = EGL_NO_SURFACE;
    context = EGL_NO_CONTEXT;
    currentWindowWidth = 0;
    currentWindowHeight = 0;
}

void CelestiaRenderer::resizeIfNeeded(int newWindowWidth, int newWindowHeight)
{
    if (currentWindowHeight != newWindowHeight || currentWindowWidth != newWindowWidth)
    {
        core->resize(newWindowWidth, newWindowHeight);
        currentWindowWidth = newWindowWidth;
        currentWindowHeight = newWindowHeight;
    }
}

void CelestiaRenderer::tickAndDraw() const
{
    core->tick();
    core->draw();
}

void CelestiaRenderer::start()
{
    pthread_mutex_init(&msgMutex, nullptr);
    pthread_cond_init(&resumeCond, nullptr);
    pthread_create(&threadId, nullptr, threadCallback, this);
}

void CelestiaRenderer::stop()
{
    lock();
    msg = CelestiaRenderer::RenderThreadMessage::RenderLoopExit;
    unlock();

    pthread_join(threadId, nullptr);

    pthread_mutex_destroy(&msgMutex);
    pthread_cond_destroy(&resumeCond);
}

void CelestiaRenderer::lock()
{
    pthread_mutex_lock(&msgMutex);
}

void CelestiaRenderer::unlock()
{
    pthread_mutex_unlock(&msgMutex);
}

void CelestiaRenderer::pause()
{
    lock();
    suspendedFlag = true;
    unlock();
}

void CelestiaRenderer::resume()
{
    lock();
    suspendedFlag = false;
    pthread_cond_signal(&resumeCond);
    unlock();
}

void CelestiaRenderer::wait()
{
    while (suspendedFlag)
        pthread_cond_wait(&resumeCond, &msgMutex);
}

void CelestiaRenderer::setSurface(JNIEnv *env, jobject m_surface, bool presentation)
{
    lock();
    CelestiaSurface &s = presentation ? presentationSurface : surface;
    msg = CelestiaRenderer::RenderThreadMessage::WindowSet;

    if (s.surface != EGL_NO_SURFACE)
    {
        if (!eglDestroySurface(display, s.surface))
            LOG_ERROR("eglDestroySurface() returned error %d", eglGetError());
        else
            s.surface = EGL_NO_SURFACE;
    }

    // Release current window
    if (s.window)
        ANativeWindow_release(s.window);

    if (m_surface)
        s.window = ANativeWindow_fromSurface(env, m_surface);
    else
        s.window = nullptr;

    ANativeWindow *newSwappyWindow = presentationSurface.window != nullptr ? presentationSurface.window : surface.window;
    if (newSwappyWindow != swappyWindow)
    {
        SwappyGL_setWindow(newSwappyWindow);
        swappyWindow = newSwappyWindow;
    }

    unlock();
}

void CelestiaRenderer::setSize(int width, int height, bool presentation)
{
    lock();
    CelestiaSurface &s = presentation ? presentationSurface : surface;
    s.windowWidth = width;
    s.windowHeight = height;
    unlock();
}

void CelestiaRenderer::setCorePointer(CelestiaCore *m_core)
{
    lock();
    core = m_core;
    unlock();
}

void CelestiaRenderer::makeContextCurrent()
{
    EGLSurface s = presentationSurface.surface != EGL_NO_SURFACE ? presentationSurface.surface : surface.surface;
    eglMakeCurrent(display, s, s, context);
}

void CelestiaRenderer::setHasPendingTasks(bool h)
{
    lock();
    hasPendingTasks = h;
    unlock();
}

void CelestiaRenderer::setFrameRateOption(int frameRateOption)
{
    switch (frameRateOption)
    {
        case CELESTIA_RENDERER_FRAME_20FPS:
            SwappyGL_setSwapIntervalNS(SWAPPY_SWAP_20FPS);
            break;
        case CELESTIA_RENDERER_FRAME_30FPS:
            SwappyGL_setSwapIntervalNS(SWAPPY_SWAP_30FPS);
            break;
        case CELESTIA_RENDERER_FRAME_60FPS:
            SwappyGL_setSwapIntervalNS(SWAPPY_SWAP_60FPS);
            break;
        case CELESTIA_RENDERER_FRAME_MAX:
        default:
            SwappyGL_setSwapIntervalNS(SwappyGL_getRefreshPeriodNanos());
            break;
    }
}

static const char* QUAD_VS =
    "#version 300 es\n"
    "layout(location = 0) in vec2 a_Position;\n"
    "layout(location = 1) in vec2 a_TexCoord;\n"
    "out vec2 v_TexCoord;\n"
    "void main() {\n"
    "    gl_Position = vec4(a_Position, 0.0, 1.0);\n"
    "    v_TexCoord = a_TexCoord;\n"
    "}\n";

static const char* QUAD_FS =
    "#version 300 es\n"
    "precision mediump float;\n"
    "in vec2 v_TexCoord;\n"
    "layout(location = 0) out vec4 fragColor;\n"
    "uniform sampler2D u_Texture;\n"
    "void main() {\n"
    "    fragColor = texture(u_Texture, v_TexCoord);\n"
    "}\n";

void CelestiaRenderer::initQuadShader() {
    if (quadProgram != 0) return;

    unsigned int vs = glCreateShader(GL_VERTEX_SHADER);
    glShaderSource(vs, 1, &QUAD_VS, nullptr);
    glCompileShader(vs);

    unsigned int fs = glCreateShader(GL_FRAGMENT_SHADER);
    glShaderSource(fs, 1, &QUAD_FS, nullptr);
    glCompileShader(fs);

    quadProgram = glCreateProgram();
    glAttachShader(quadProgram, vs);
    glAttachShader(quadProgram, fs);
    glLinkProgram(quadProgram);

    glDeleteShader(vs);
    glDeleteShader(fs);

    usTexture = glGetUniformLocation(quadProgram, "u_Texture");

    // Quad covering full screen
    float vertices[] = {
        -1.0f, -1.0f, 0.0f, 0.0f,
         1.0f, -1.0f, 1.0f, 0.0f,
        -1.0f,  1.0f, 0.0f, 1.0f,
         1.0f,  1.0f, 1.0f, 1.0f,
    };
    glGenBuffers(1, &quadVbo);
    glBindBuffer(GL_ARRAY_BUFFER, quadVbo);
    glBufferData(GL_ARRAY_BUFFER, sizeof(vertices), vertices, GL_STATIC_DRAW);

    glGenVertexArrays(1, &quadVao);
    glBindVertexArray(quadVao);
    glEnableVertexAttribArray(0);
    glVertexAttribPointer(0, 2, GL_FLOAT, GL_FALSE, 4 * sizeof(float), nullptr);
    glEnableVertexAttribArray(1);
    glVertexAttribPointer(1, 2, GL_FLOAT, GL_FALSE, 4 * sizeof(float), reinterpret_cast<void*>(2 * sizeof(float)));
    glBindVertexArray(0);
    glBindBuffer(GL_ARRAY_BUFFER, 0);
}

void CelestiaRenderer::setupOffscreenBuffers() {
    int width = presentationSurface.windowWidth;
    int height = presentationSurface.windowHeight;

    if (width == 0 || height == 0) return;

    // Recreate buffers if size changed
    if (offscreenFbo != 0 && (offscreenWidth != width || offscreenHeight != height)) {
        cleanupOffscreenBuffers();
    }

    if (offscreenFbo == 0) {
        offscreenWidth = width;
        offscreenHeight = height;

        // Create regular FBO with texture and depth buffer (for resolve or non-MSAA rendering)
        glGenFramebuffers(1, &offscreenFbo);
        glGenTextures(1, &offscreenTexture);
        glGenRenderbuffers(1, &offscreenDepthRb);

        glBindTexture(GL_TEXTURE_2D, offscreenTexture);
        glTexImage2D(GL_TEXTURE_2D, 0, GL_RGBA8, width, height, 0, GL_RGBA, GL_UNSIGNED_BYTE, nullptr);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MIN_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_MAG_FILTER, GL_LINEAR);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_S, GL_CLAMP_TO_EDGE);
        glTexParameteri(GL_TEXTURE_2D, GL_TEXTURE_WRAP_T, GL_CLAMP_TO_EDGE);

        glBindRenderbuffer(GL_RENDERBUFFER, offscreenDepthRb);
        glRenderbufferStorage(GL_RENDERBUFFER, GL_DEPTH_COMPONENT24, width, height);

        glBindFramebuffer(GL_FRAMEBUFFER, offscreenFbo);
        glFramebufferTexture2D(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_TEXTURE_2D, offscreenTexture, 0);
        glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, offscreenDepthRb);

        if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
            LOG_ERROR("Resolve framebuffer incomplete");
        }

        // Create MSAA framebuffer if ES 3.0+ and multisample enabled
        if (enableMultisample) {
            glGenFramebuffers(1, &msaaFbo);
            glGenRenderbuffers(1, &msaaColorRb);
            glGenRenderbuffers(1, &msaaDepthRb);

            // Create multisample color renderbuffer
            glBindRenderbuffer(GL_RENDERBUFFER, msaaColorRb);
            glRenderbufferStorageMultisample(GL_RENDERBUFFER, 4, GL_RGBA8, width, height);

            // Create multisample depth renderbuffer
            glBindRenderbuffer(GL_RENDERBUFFER, msaaDepthRb);
            glRenderbufferStorageMultisample(GL_RENDERBUFFER, 4, GL_DEPTH_COMPONENT24, width, height);

            // Attach to MSAA framebuffer
            glBindFramebuffer(GL_FRAMEBUFFER, msaaFbo);
            glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_COLOR_ATTACHMENT0, GL_RENDERBUFFER, msaaColorRb);
            glFramebufferRenderbuffer(GL_FRAMEBUFFER, GL_DEPTH_ATTACHMENT, GL_RENDERBUFFER, msaaDepthRb);

            if (glCheckFramebufferStatus(GL_FRAMEBUFFER) != GL_FRAMEBUFFER_COMPLETE) {
                LOG_ERROR("MSAA framebuffer incomplete");
            } else {
                LOG_INFO("MSAA framebuffer created successfully with 4x samples");
            }
        }

        glBindFramebuffer(GL_FRAMEBUFFER, 0);
    }
}

void CelestiaRenderer::cleanupOffscreenBuffers() {
    if (msaaFbo != 0) {
        glDeleteFramebuffers(1, &msaaFbo);
        msaaFbo = 0;
    }
    if (msaaColorRb != 0) {
        glDeleteRenderbuffers(1, &msaaColorRb);
        msaaColorRb = 0;
    }
    if (msaaDepthRb != 0) {
        glDeleteRenderbuffers(1, &msaaDepthRb);
        msaaDepthRb = 0;
    }
    if (offscreenFbo != 0) {
        glDeleteFramebuffers(1, &offscreenFbo);
        offscreenFbo = 0;
    }
    if (offscreenTexture != 0) {
        glDeleteTextures(1, &offscreenTexture);
        offscreenTexture = 0;
    }
    if (offscreenDepthRb != 0) {
        glDeleteRenderbuffers(1, &offscreenDepthRb);
        offscreenDepthRb = 0;
    }
    if (quadProgram != 0) {
        glDeleteProgram(quadProgram);
        quadProgram = 0;
    }
    if (quadVbo != 0) {
        glDeleteBuffers(1, &quadVbo);
        quadVbo = 0;
    }
    if (quadVao != 0) {
        glDeleteVertexArrays(1, &quadVao);
        quadVao = 0;
    }
    offscreenWidth = 0;
    offscreenHeight = 0;
}

void CelestiaRenderer::drawTextureToScreen(unsigned int texture) {
    if (quadProgram == 0) initQuadShader();

    GLboolean depthTestEnabled = glIsEnabled(GL_DEPTH_TEST);
    if (depthTestEnabled) glDisable(GL_DEPTH_TEST);
    glUseProgram(quadProgram);
    glBindVertexArray(quadVao);

    glActiveTexture(GL_TEXTURE0);
    glBindTexture(GL_TEXTURE_2D, texture);
    glUniform1i(usTexture, 0);

    glDrawArrays(GL_TRIANGLE_STRIP, 0, 4);

    glBindVertexArray(0);
    glUseProgram(0);
    if (depthTestEnabled) glEnable(GL_DEPTH_TEST);
}

void *CelestiaRenderer::threadCallback(void *self)
{
    auto renderer = static_cast<CelestiaRenderer *>(self);

    // Create ENV for the native thread
    JNIEnv *newEnv;
    JavaVMAttachArgs args;
    args.version = JNI_VERSION_1_6;
    args.name = nullptr;
    args.group = nullptr;
    if (CelestiaRenderer::jvm->AttachCurrentThread(&newEnv, &args) != JNI_OK)
        __android_log_assert(nullptr, LOG_TAG, "Could not attach renderer thread to JVM");
    renderThreadEnv = newEnv;

    bool renderingEnabled = true;

    while (renderingEnabled)
    {
        if (renderer->surface.surface != EGL_NO_SURFACE && !renderer->engineStartedCalled)
        {
            bool started = static_cast<bool>(newEnv->CallBooleanMethod(renderer->javaObject, CelestiaRenderer::engineStartedMethod, static_cast<jint>(renderer->sampleCount)));
            if (!started)
                break;
            renderer->engineStartedCalled = true;
        }

        renderer->lock();
        renderer->wait();

        switch (renderer->msg)
        {
            case CelestiaRenderer::RenderThreadMessage::WindowSet:
                renderer->initialize();
                break;
            case CelestiaRenderer::RenderThreadMessage::RenderLoopExit:
                renderingEnabled = false;
                break;
            default:
                break;
        }
        renderer->msg = CelestiaRenderer::RenderThreadMessage::None;

        bool needsDrawn = false;
        bool hasPendingTasks = renderer->hasPendingTasks;
        CelestiaSurface &s = renderer->presentationSurface.surface != EGL_NO_SURFACE ? renderer->presentationSurface : renderer->surface;
        int newWindowWidth  = s.windowWidth;
        int newWindowHeight = s.windowHeight;
        if (renderingEnabled && renderer->engineStartedCalled && s.surface != EGL_NO_SURFACE &&
            renderer->core && newWindowWidth > 0 && newWindowHeight > 0)
            needsDrawn = true;
        EGLSurface renderSurface = s.surface;
        renderer->unlock();

        bool hasPendingScreenshots = false;
        if (renderer->engineStartedCalled && hasPendingTasks)
            hasPendingScreenshots = static_cast<bool>(newEnv->CallBooleanMethod(renderer->javaObject, CelestiaRenderer::flushTasksMethod));

        if (needsDrawn)
        {
            bool hasBothSurfaces = (renderer->surface.surface != EGL_NO_SURFACE && 
                                   renderer->presentationSurface.surface != EGL_NO_SURFACE);

            // Cleanup offscreen resources if we transition from dual-surface to single-surface
            if (!hasBothSurfaces && renderer->offscreenFbo != 0) {
                renderer->cleanupOffscreenBuffers();
            }

            if (hasBothSurfaces) {
                // Both surfaces active: render to offscreen texture, then blit to both
                renderer->setupOffscreenBuffers();
                
                // Determine which FBO to render to
                unsigned int renderFbo = renderer->offscreenFbo;
                if (renderer->enableMultisample && renderer->msaaFbo != 0) {
                    renderFbo = renderer->msaaFbo;
                }

                // Render to MSAA buffer (if available) or directly to texture
                glBindFramebuffer(GL_FRAMEBUFFER, renderFbo);
                glViewport(0, 0, renderer->presentationSurface.windowWidth, renderer->presentationSurface.windowHeight);
                renderer->resizeIfNeeded(renderer->presentationSurface.windowWidth, renderer->presentationSurface.windowHeight);
                renderer->tickAndDraw();
                
                // Resolve MSAA to texture if using MSAA
                if (renderer->enableMultisample && renderer->msaaFbo != 0) {
                    glBindFramebuffer(GL_READ_FRAMEBUFFER, renderer->msaaFbo);
                    glBindFramebuffer(GL_DRAW_FRAMEBUFFER, renderer->offscreenFbo);
                    glBlitFramebuffer(
                        0, 0, renderer->presentationSurface.windowWidth, renderer->presentationSurface.windowHeight,
                        0, 0, renderer->presentationSurface.windowWidth, renderer->presentationSurface.windowHeight,
                        GL_COLOR_BUFFER_BIT,
                        GL_NEAREST
                    );
                }

                if (hasPendingScreenshots) {
                    // Read the resolved frame, not the multisample buffer or a swapped window.
                    glBindFramebuffer(GL_FRAMEBUFFER, renderer->offscreenFbo);
                    newEnv->CallVoidMethod(renderer->javaObject, CelestiaRenderer::flushScreenshotTasksMethod,
                                          renderer->offscreenFbo != 0 ? JNI_TRUE : JNI_FALSE);
                    hasPendingScreenshots = false;
                }
                glBindFramebuffer(GL_FRAMEBUFFER, 0);
                
                // Blit to main surface
                if (!eglMakeCurrent(renderer->display, renderer->surface.surface, renderer->surface.surface, renderer->context)) {
                    LOG_ERROR("eglMakeCurrent() for surface failed: %d", eglGetError());
                } else {
                    glViewport(0, 0, renderer->surface.windowWidth, renderer->surface.windowHeight);
                    glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
                    renderer->drawTextureToScreen(renderer->offscreenTexture);
                    if (!SwappyGL_swap(renderer->display, renderer->surface.surface))
                        LOG_ERROR("SwappyGL_swap() for surface returned error %d", eglGetError());
                }
                
                // Blit to presentation surface
                if (!eglMakeCurrent(renderer->display, renderer->presentationSurface.surface, renderer->presentationSurface.surface, renderer->context)) {
                    LOG_ERROR("eglMakeCurrent() for presentationSurface failed: %d", eglGetError());
                } else {
                    glViewport(0, 0, renderer->presentationSurface.windowWidth, renderer->presentationSurface.windowHeight);
                    glClear(GL_COLOR_BUFFER_BIT | GL_DEPTH_BUFFER_BIT);
                    renderer->drawTextureToScreen(renderer->offscreenTexture);
                    if (!SwappyGL_swap(renderer->display, renderer->presentationSurface.surface))
                        LOG_ERROR("SwappyGL_swap() for presentationSurface returned error %d", eglGetError());
                }
            } else {
                // Single surface: render directly to window surface
                // MSAA comes from EGLConfig if enabled
                renderer->resizeIfNeeded(newWindowWidth, newWindowHeight);
                renderer->tickAndDraw();
                if (hasPendingScreenshots) {
                    newEnv->CallVoidMethod(renderer->javaObject, CelestiaRenderer::flushScreenshotTasksMethod, JNI_TRUE);
                    hasPendingScreenshots = false;
                }
                if (!SwappyGL_swap(renderer->display, renderSurface))
                    LOG_ERROR("SwappyGL_swap() returned error %d", eglGetError());
            }
        }
        if (hasPendingScreenshots)
            newEnv->CallVoidMethod(renderer->javaObject, CelestiaRenderer::flushScreenshotTasksMethod, JNI_FALSE);
    }
    renderer->destroy();

    // Detach
    renderThreadEnv = nullptr;
    CelestiaRenderer::jvm->DetachCurrentThread();
    pthread_exit(nullptr);
}

extern "C"
JNIEXPORT void JNICALL
Java_space_celestia_celestia_Renderer_c_1initialize(JNIEnv *env, jobject thiz, jlong ptr) {
    auto renderer = fromHandle<CelestiaRenderer>(ptr);
    renderer->javaObject = env->NewGlobalRef(thiz);
    jclass clazz = env->GetObjectClass(thiz);
    CelestiaRenderer::engineStartedMethod = env->GetMethodID(clazz, "engineStarted", "(I)Z");
    CelestiaRenderer::flushTasksMethod = env->GetMethodID(clazz, "flushTasks", "()Z");
    CelestiaRenderer::flushScreenshotTasksMethod = env->GetMethodID(clazz, "flushScreenshotTasks", "(Z)V");

    env->GetJavaVM(&CelestiaRenderer::jvm);
}

extern "C"
JNIEXPORT void JNICALL
Java_space_celestia_celestia_Renderer_c_1destroy(JNIEnv *env, jobject thiz, jlong ptr) {

    auto renderer = fromHandle<CelestiaRenderer>(ptr);
    env->DeleteGlobalRef(renderer->javaObject);
    delete renderer;
}

extern "C"
JNIEXPORT void JNICALL
Java_space_celestia_celestia_Renderer_c_1start(JNIEnv *env, jobject thiz,
                                               jlong ptr,
                                               jobject activity,
                                               jboolean enable_multisample) {
    SwappyGL_init(env, activity);
    // By default, Swappy will adjust the swap interval based on actual frame rendering time.
    SwappyGL_setAutoSwapInterval(false);

    LOG_INFO("Creating renderer thread");

    auto renderer = fromHandle<CelestiaRenderer>(ptr);
    renderer->enableMultisample = static_cast<bool>(enable_multisample);

    renderer->start();
}

extern "C"
JNIEXPORT void JNICALL
Java_space_celestia_celestia_Renderer_c_1stop(JNIEnv *env, jobject thiz, jlong ptr) {
    auto renderer = fromHandle<CelestiaRenderer>(ptr);

    LOG_INFO("Stopping renderer thread");
    renderer->stop();
    LOG_INFO("Renderer thread stopped");

    SwappyGL_destroy();
}

extern "C"
JNIEXPORT void JNICALL
Java_space_celestia_celestia_Renderer_c_1pause(JNIEnv *env, jobject thiz, jlong ptr) {
    auto renderer = fromHandle<CelestiaRenderer>(ptr);

    renderer->pause();
}

extern "C"
JNIEXPORT void JNICALL
Java_space_celestia_celestia_Renderer_c_1resume(JNIEnv *env, jobject thiz, jlong ptr) {
    auto renderer = fromHandle<CelestiaRenderer>(ptr);

    renderer->resume();
}

extern "C"
JNIEXPORT void JNICALL
Java_space_celestia_celestia_Renderer_c_1setSurface(JNIEnv *env, jobject thiz,
                                                    jlong ptr,
                                                    jobject surface) {
    auto renderer = fromHandle<CelestiaRenderer>(ptr);

    renderer->setSurface(env, surface, false);
}

extern "C"
JNIEXPORT void JNICALL
Java_space_celestia_celestia_Renderer_c_1setPresentationSurface(JNIEnv *env, jobject thiz,
                                                                jlong ptr,
                                                                jobject surface) {
    auto renderer = fromHandle<CelestiaRenderer>(ptr);

    renderer->setSurface(env, surface, true);
}

extern "C"
JNIEXPORT void JNICALL
Java_space_celestia_celestia_Renderer_c_1setCorePointer(JNIEnv *env,
                                                        jobject thiz,
                                                        jlong ptr,
                                                        jlong core_ptr) {
    auto renderer = fromHandle<CelestiaRenderer>(ptr);

    renderer->setCorePointer(fromHandle<CelestiaCore>(core_ptr));
}

extern "C"
JNIEXPORT void JNICALL
Java_space_celestia_celestia_Renderer_c_1setSurfaceSize(JNIEnv *env,
                                                        jobject thiz,
                                                        jlong ptr,
                                                        jint width,
                                                        jint height) {
    auto renderer = fromHandle<CelestiaRenderer>(ptr);

    renderer->setSize(width, height, false);
}

extern "C"
JNIEXPORT void JNICALL
Java_space_celestia_celestia_Renderer_c_1setPresentationSurfaceSize(JNIEnv *env,
                                                                    jobject thiz,
                                                                    jlong ptr,
                                                                    jint width,
                                                                    jint height) {
    auto renderer = fromHandle<CelestiaRenderer>(ptr);

    renderer->setSize(width, height, true);
}

extern "C"
JNIEXPORT void JNICALL
Java_space_celestia_celestia_Renderer_c_1makeContextCurrent(JNIEnv *env,
                                                            jobject thiz,
                                                            jlong ptr) {
    auto renderer = fromHandle<CelestiaRenderer>(ptr);
    renderer->makeContextCurrent();
}

extern "C"
JNIEXPORT void JNICALL
Java_space_celestia_celestia_Renderer_c_1setFrameRateOption(JNIEnv *env,
                                                            jobject thiz,
                                                            jlong ptr,
                                                            jint frame_rate_option) {
    auto renderer = fromHandle<CelestiaRenderer>(ptr);

    renderer->setFrameRateOption(frame_rate_option);
}

extern "C"
JNIEXPORT jlong JNICALL
Java_space_celestia_celestia_Renderer_c_1createNativeRenderObject(JNIEnv *env,
                                                                  jclass clazz) {
    return toHandle(new CelestiaRenderer);
}

extern "C"
JNIEXPORT void JNICALL
Java_space_celestia_celestia_Renderer_c_1setHasPendingTasks(JNIEnv *env, jobject thiz,
                                                            jlong pointer,
                                                            jboolean has_pending_tasks) {
    auto renderer = fromHandle<CelestiaRenderer>(pointer);
    renderer->setHasPendingTasks(static_cast<bool>(has_pending_tasks));
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_space_celestia_celestia_Renderer_c_1saveScreenshot(JNIEnv *env, jobject thiz,
                                                       jlong pointer, jstring file_path,
                                                       jint image_type, jboolean transparent) {
    const char *c_path = env->GetStringUTFChars(file_path, nullptr);
    if (c_path == nullptr)
        return JNI_FALSE;
    std::filesystem::path path(c_path);
    env->ReleaseStringUTFChars(file_path, c_path);
    auto type = static_cast<ContentType>(image_type);
    if (type == ContentType::Unknown)
        type = DetermineFileType(path);
    if (!celestia::engine::Image::canSave(type))
    {
        LOG_ERROR("Unable to capture screenshot: unsupported image type");
        return JNI_FALSE;
    }
    if (transparent && type != ContentType::PNG)
    {
        LOG_ERROR("Unable to capture transparent screenshot: PNG is required");
        return JNI_FALSE;
    }

    auto renderer = fromHandle<CelestiaRenderer>(pointer);
    std::unique_lock<CelestiaRenderer> guard(*renderer);
    EGLSurface readSurface = eglGetCurrentSurface(EGL_READ);
    if (renderer->core == nullptr || renderer->core->getRenderer() == nullptr ||
        renderer->context == EGL_NO_CONTEXT ||
        eglGetCurrentContext() != renderer->context || readSurface == EGL_NO_SURFACE ||
        (readSurface != renderer->surface.surface && readSurface != renderer->presentationSurface.surface) ||
        renderer->msg == CelestiaRenderer::RenderThreadMessage::WindowSet)
    {
        LOG_ERROR("Unable to capture screenshot: render context or surface is unavailable");
        return JNI_FALSE;
    }

    GLenum status = glCheckFramebufferStatus(GL_READ_FRAMEBUFFER);
    if (status != GL_FRAMEBUFFER_COMPLETE)
    {
        LOG_ERROR("Unable to capture screenshot: incomplete read framebuffer (%u)", status);
        return JNI_FALSE;
    }

    std::array<int, 4> viewport{};
    celestia::engine::PixelFormat format;
    renderer->core->getCaptureInfo(viewport, format);
    if (viewport[2] <= 0 || viewport[3] <= 0 ||
        viewport[2] > celestia::engine::Image::MAX_DIMENSION ||
        viewport[3] > celestia::engine::Image::MAX_DIMENSION)
    {
        LOG_ERROR("Unable to capture screenshot: invalid viewport (%d x %d)", viewport[2], viewport[3]);
        return JNI_FALSE;
    }

    if (transparent)
        format = celestia::engine::PixelFormat::RGBA;
    celestia::engine::Image image(format, viewport[2], viewport[3]);
    const bool wasTransparent = renderer->core->getRenderer()->getTransparentBackground();
    if (transparent)
    {
        renderer->core->getRenderer()->setTransparentBackground(true);
        renderer->core->draw();
    }
    const bool captured = renderer->core->captureImage(image.getPixels(), viewport, format);
    if (transparent)
    {
        renderer->core->getRenderer()->setTransparentBackground(wasTransparent);
        renderer->core->draw();
    }
    if (!captured)
        return JNI_FALSE;
    guard.unlock();
    if (transparent)
    {
        celestia::engine::unpremultiplyRGBA(image);
        return celestia::engine::SavePNGImage(path, image, true) ? JNI_TRUE : JNI_FALSE;
    }
    bool result = image.save(path, type);
    return result ? JNI_TRUE : JNI_FALSE;
}

extern "C"
JNIEXPORT jfloat JNICALL
Java_space_celestia_celestia_Renderer_c_1getRenderingScaleX(JNIEnv *env, jobject thiz,
                                                             jlong pointer) {
    auto renderer = fromHandle<CelestiaRenderer>(pointer);
    // Return width ratio (presentationSurface / surface) if both surfaces exist, otherwise 1.0
    if (renderer->presentationSurface.surface != EGL_NO_SURFACE && 
        renderer->surface.surface != EGL_NO_SURFACE &&
        renderer->surface.windowWidth > 0) {
        return static_cast<jfloat>(renderer->presentationSurface.windowWidth) / 
               static_cast<jfloat>(renderer->surface.windowWidth);
    }
    return 1.0f;
}

extern "C"
JNIEXPORT jfloat JNICALL
Java_space_celestia_celestia_Renderer_c_1getRenderingScaleY(JNIEnv *env, jobject thiz,
                                                             jlong pointer) {
    auto renderer = fromHandle<CelestiaRenderer>(pointer);
    // Return height ratio (presentationSurface / surface) if both surfaces exist, otherwise 1.0
    if (renderer->presentationSurface.surface != EGL_NO_SURFACE && 
        renderer->surface.surface != EGL_NO_SURFACE &&
        renderer->surface.windowHeight > 0) {
        return static_cast<jfloat>(renderer->presentationSurface.windowHeight) / 
               static_cast<jfloat>(renderer->surface.windowHeight);
    }
    return 1.0f;
}

extern "C"
JNIEXPORT jboolean JNICALL
Java_space_celestia_celestia_Renderer_c_1hasPresentationSurface(JNIEnv *env, jobject thiz,
                                                                 jlong pointer) {
    auto renderer = fromHandle<CelestiaRenderer>(pointer);
    return renderer->presentationSurface.surface != EGL_NO_SURFACE;
}