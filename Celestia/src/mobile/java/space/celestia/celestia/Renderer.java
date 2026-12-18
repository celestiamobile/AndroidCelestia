// Renderer.java
//
// Copyright (C) 2025, Celestia Development Team
//
// This program is free software; you can redistribute it and/or
// modify it under the terms of the GNU General Public License
// as published by the Free Software Foundation; either version 2
// of the License, or (at your option) any later version.

package space.celestia.celestia;

import android.app.Activity;
import android.os.CancellationSignal;
import android.util.Log;
import android.view.Surface;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.util.ArrayList;
import java.util.List;

public class Renderer implements AutoCloseable {
    public static int FRAME_MAX = 0;
    public static int FRAME_60FPS = 1;
    public static int FRAME_30FPS = 2;
    public static int FRAME_20FPS = 3;

    public interface Callback {
        void call();
    }

    public interface ScreenshotCallback {
        void call(boolean success);
    }

    private List<Callback> tasks = new ArrayList<>();
    private List<ScreenshotCallback> screenshotTasks = new ArrayList<>();
    private final Object taskLock = new Object();
    private final long pointer;
    private boolean started = false;
    private boolean closed = false;
    private float mainSurfaceScale = 1.0f;

    private EngineStartedListener engineStartedListener = null;

    @Override
    public void close() throws Exception {
        if (!closed) {
            c_destroy(pointer);
            closed = true;
        }
    }

    public Renderer() {
        pointer = c_createNativeRenderObject();
        c_initialize(pointer);
    }

    public void makeContextCurrent() {
        c_makeContextCurrent(pointer);
    }
    public void setFrameRateOption(int frameRateOption) {
        c_setFrameRateOption(pointer, frameRateOption);
    }

    public void enqueueTask(@NonNull Callback task) {
        synchronized (taskLock) {
            int previousTaskCount = tasks.size();
            tasks.add(task);
            if (previousTaskCount == 0)
                c_setHasPendingTasks(pointer, true);
        }
    }

    public void saveScreenshot(@NonNull String path, int imageType,
                               @NonNull CancellationSignal cancellation,
                               @NonNull ScreenshotCallback callback) {
        saveScreenshot(path, imageType, false, cancellation, callback);
    }

    public void saveScreenshot(@NonNull String path, int imageType, boolean transparent,
                               @NonNull CancellationSignal cancellation,
                               @NonNull ScreenshotCallback callback) {
        if (cancellation.isCanceled()) return;
        enqueueTask(() -> {
            if (cancellation.isCanceled()) return;
            screenshotTasks.add(frameAvailable -> {
                if (cancellation.isCanceled()) return;
                if (!frameAvailable)
                    Log.e("Renderer", "Unable to capture screenshot: no rendered frame is available");
                callback.call(frameAvailable && c_saveScreenshot(pointer, path, imageType, transparent));
            });
        });
    }

    public void startConditionally(@NonNull Activity activity, boolean enableMultisample) {
        if (started) return;
        start(activity, enableMultisample);
    }

    public void start(@NonNull Activity activity, boolean enableMultisample) {
        started = true;
        c_start(pointer, activity, enableMultisample);
    }

    public void stop() {
        c_stop(pointer);
    }

    public void pause() {
        c_pause(pointer);
    }

    public void resume() {
        c_resume(pointer);
    }

    public void setSurface(@Nullable Surface surface) {
        c_setSurface(pointer, surface);
    }

    public void setPresentationSurface(@Nullable Surface surface) {
        c_setPresentationSurface(pointer, surface);
    }

    public void setAppCore(@NonNull AppCore appCore) {
        c_setCorePointer(pointer, appCore.pointer);
    }

    public void setSurfaceSize(int width, int height) {
        c_setSurfaceSize(pointer, width, height);
    }
    public void setPresentationSurfaceSize(int width, int height) {
        c_setPresentationSurfaceSize(pointer, width, height);
    }

    public void setMainSurfaceScale(float scale) {
        mainSurfaceScale = scale;
    }

    public float getMainSurfaceScale() {
        return mainSurfaceScale;
    }

    // Input starts in view pixels; the native ratios map the main surface to the presentation.
    public float getInputScaleX() {
        float ratio = c_getRenderingScaleX(pointer);
        return ratio > 0 ? mainSurfaceScale * ratio : mainSurfaceScale;
    }

    public float getInputScaleY() {
        float ratio = c_getRenderingScaleY(pointer);
        return ratio > 0 ? mainSurfaceScale * ratio : mainSurfaceScale;
    }

    public boolean hasPresentationSurface() {
        return c_hasPresentationSurface(pointer);
    }

    public interface EngineStartedListener {
        boolean onEngineStarted(int samples);
    }

    public void setEngineStartedListener(EngineStartedListener engineStartedListener) {
        this.engineStartedListener = engineStartedListener;
    }

    private boolean engineStarted(int samples) {
        boolean result = false;
        if (engineStartedListener != null)
            result = engineStartedListener.onEngineStarted(samples);
        engineStartedListener = null;
        return result;
    }

    private boolean flushTasks() {
        ArrayList<Callback> taskCopy;
        synchronized (taskLock) {
            if (tasks.isEmpty()) return !screenshotTasks.isEmpty();
            taskCopy = new ArrayList<>(tasks);
            tasks = new ArrayList<>();
            c_setHasPendingTasks(pointer, false);
        }
        for (Callback task : taskCopy)
            task.call();
        return !screenshotTasks.isEmpty();
    }

    private void flushScreenshotTasks(boolean frameAvailable) {
        if (screenshotTasks.isEmpty()) return;
        List<ScreenshotCallback> taskCopy = screenshotTasks;
        screenshotTasks = new ArrayList<>();
        for (ScreenshotCallback task : taskCopy)
            task.call(frameAvailable);
    }

    private static native long c_createNativeRenderObject();
    private native void c_initialize(long pointer);
    private native void c_destroy(long pointer);
    private native void c_start(long pointer, Activity activity, boolean enableMultisample);
    private native void c_stop(long pointer);
    private native void c_pause(long pointer);
    private native void c_resume(long pointer);
    private native void c_setSurface(long pointer, Surface surface);
    private native void c_setPresentationSurface(long pointer, Surface surface);
    private native void c_setCorePointer(long pointer, long corePtr);
    private native void c_setSurfaceSize(long pointer, int width, int height);
    private native void c_setPresentationSurfaceSize(long pointer, int width, int height);
    private native void c_makeContextCurrent(long pointer);
    private native void c_setFrameRateOption(long pointer, int frameRateOption);
    private native void c_setHasPendingTasks(long pointer, boolean hasPendingTasks);
    private native float c_getRenderingScaleX(long pointer);
    private native float c_getRenderingScaleY(long pointer);
    private native boolean c_hasPresentationSurface(long pointer);
    private native boolean c_saveScreenshot(long pointer, String path, int imageType, boolean transparent);
}
