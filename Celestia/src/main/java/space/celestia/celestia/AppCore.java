// AppCore.java
//
// Copyright (C) 2025, Celestia Development Team
//
// This program is free software; you can redistribute it and/or
// modify it under the terms of the GNU General Public License
// as published by the Free Software Foundation; either version 2
// of the License, or (at your option) any later version.

package space.celestia.celestia;

import android.graphics.PointF;
import android.graphics.Typeface;
import android.os.Build;
import android.util.Log;

import androidx.annotation.NonNull;
import androidx.annotation.Nullable;

import java.lang.reflect.Method;
import java.nio.charset.StandardCharsets;
import java.text.DateFormat;
import java.util.Date;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.atomic.AtomicReference;

public class AppCore {
    public static final int MOUSE_BUTTON_LEFT       = 0x01;
    public static final int MOUSE_BUTTON_MIDDLE     = 0x02;
    public static final int MOUSE_BUTTON_RIGHT      = 0x04;
    public static final int SHIFT_KEY               = 0x08;
    public static final int CONTROL_KEY             = 0x10;
    public static final int TOUCH                   = 0x40;

    public static final int INTERACTION_BEGIN  = 0;
    public static final int INTERACTION_UPDATE = 1;
    public static final int INTERACTION_END    = 2;
    public static final int INTERACTION_CANCEL = 3;

    public static final int JOYSTICK_AXIS_X         = 0;
    public static final int JOYSTICK_AXIS_Y         = 1;
    public static final int JOYSTICK_AXIS_Z         = 2;
    public static final int JOYSTICK_AXIS_RX        = 3;
    public static final int JOYSTICK_AXIS_RY        = 4;
    public static final int JOYSTICK_AXIS_RZ        = 5;

    public static final int MEASUREMENT_SYSTEM_METRIC   = 0;
    public static final int MEASUREMENT_SYSTEM_IMPERIAL = 1;

    public static final int LAYOUT_DIRECTION_LTR   = 0;
    public static final int LAYOUT_DIRECTION_RTL   = 1;

    public static final int RENDER_FONT_STYLE_NORMAL    = 0;
    public static final int RENDER_FONT_STYLE_LARGE     = 1;

    public static final int IMAGE_TYPE_JPEG     = 1;
    public static final int IMAGE_TYPE_PNG      = 4;

    public static final int SYSTEM_ACCESS_UNKNOWN   = 0;
    public static final int SYSTEM_ACCESS_GRANTED   = 1;
    public static final int SYSTEM_ACCESS_DENIED    = 2;

    public static final int SCRIPT_RUN_MODE_REPLACE    = 0;
    public static final int SCRIPT_RUN_MODE_CONCURRENT = 1;
    public static final int SCRIPT_RUN_MODE_DEFAULT    = 2;

    public static final int TEXT_ENTER_MODE_NORMAL          = 0x00;
    public static final int TEXT_ENTER_MODE_AUTO_COMPLETE   = 0x01;
    public static final int TEXT_ENTER_MODE_PASS_TO_SCRIPT  = 0x02;

    public interface ProgressWatcher {
        void onCelestiaProgress(@NonNull String progress);
    }

    public interface ContextMenuHandler {
        void requestContextMenu(float x, float y, @NonNull Selection selection);
    }

    public interface FatalErrorHandler {
        void fatalError(@NonNull String message);
    }

    public interface SystemAccessHandler {
        int requestSystemAccess(@NonNull String scriptPath);
    }

    protected final long pointer;
    private boolean initialized;
    private Simulation simulation;
    private ContextMenuHandler contextMenuHandler;
    private PointF contextMenuAnchor;
    private FatalErrorHandler fatalErrorHandler;
    private final AtomicReference<SystemAccessHandler> systemAccessHandler = new AtomicReference<>();

    public boolean isInitialized() {
        return initialized;
    }

    public AppCore() {
        this.pointer = c_init();
        this.initialized = false;
        this.simulation = null;
        this.contextMenuHandler = null;
        c_setContextMenuHandler(pointer);
        c_setFatalErrorHandler(pointer);
        c_setScriptHandlers(pointer);
    }

    public boolean startRenderer(int shadowMapSize, int samples, boolean systemFonts) {
        // AFontMatcher requires the Java system font registry to be initialized.
        if (systemFonts && Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q && Typeface.DEFAULT == null) {
            Log.e(TAG, "Android system typeface initialization failed");
            return false;
        }
        return c_startRenderer(pointer, shadowMapSize, samples, systemFonts);
    }

    public void setRendererMixedImmersion(boolean mixedImmersion) {
        c_setRendererMixedImmersion(pointer, mixedImmersion);
    }

    public boolean startSimulation(@Nullable String configFileName, @Nullable String[] extraDirectories, @Nullable ProgressWatcher watcher) {
        return startSimulation(configFileName, extraDirectories, null, watcher);
    }

    public boolean startSimulation(@Nullable String configFileName, @Nullable String[] extraDirectories, @Nullable String[] luaHooks, @Nullable ProgressWatcher watcher) {
        return startSimulation(configFileName, extraDirectories, luaHooks, false, watcher);
    }

    public boolean startSimulation(@Nullable String configFileName, @Nullable String[] extraDirectories, @Nullable String[] luaHooks, boolean meshLod, @Nullable ProgressWatcher watcher) {
        initialized = c_startSimulation(pointer, configFileName, extraDirectories, luaHooks, meshLod, watcher);
        return initialized;
    }

    public void start() {
        c_start(pointer);
    }

    public void start(@NonNull Date date) {
        c_start(pointer, (double)date.getTime() / 1000);
    }

    public void draw() {
        c_draw(pointer);
    }

    public void tick() {
        c_tick(pointer);
    }

    public void resize(int w, int h) {
        c_resize(pointer, w, h);
    }

    public int getWidth() {
        return c_getWidth(pointer);
    }

    public int getHeight() {
        return c_getHeight(pointer);
    }

    public void setContextMenuHandler(@Nullable ContextMenuHandler handler) {
        contextMenuHandler = handler;
    }

    public void setFatalErrorHandler(@Nullable FatalErrorHandler handler) {
        fatalErrorHandler = handler;
    }

    public void setSystemAccessHandler(@NonNull SystemAccessHandler handler) {
        systemAccessHandler.set(handler);
    }

    public void clearSystemAccessHandler(@NonNull SystemAccessHandler handler) {
        systemAccessHandler.compareAndSet(handler, null);
    }

    public interface TextRequestHandler {
        void show(@NonNull CelxTextRequest request);
        void dismiss(@NonNull CelxTextRequest request);
    }

    private final AtomicReference<TextRequestHandler> textRequestHandler = new AtomicReference<>();

    public void setTextRequestHandler(@NonNull TextRequestHandler handler) {
        textRequestHandler.set(handler);
    }

    public void clearTextRequestHandler(@NonNull TextRequestHandler handler) {
        textRequestHandler.compareAndSet(handler, null);
    }

    private CelxTextRequest onTextRequested(byte[] path, byte[] title, byte[] message,
                                            byte[] placeholder, byte[] initial) {
        TextRequestHandler handler = textRequestHandler.get();
        if (handler == null) return null;
        CelxTextRequest request = new CelxTextRequest(handler, path, title, message, placeholder, initial);
        handler.show(request);
        return request;
    }

    private void onRequestContextMenu(float x, float y, Selection selection) {
        if (contextMenuHandler == null) return;
        PointF anchor = contextMenuAnchor;
        if (anchor != null)
            contextMenuHandler.requestContextMenu(anchor.x, anchor.y, selection);
        else
            contextMenuHandler.requestContextMenu(x, y, selection);
    }

    private void onFatalError(String message) {
        if (fatalErrorHandler != null)
            fatalErrorHandler.fatalError(message);
    }

    private int onSystemAccessRequested(byte[] scriptPath) {
        SystemAccessHandler handler = systemAccessHandler.get();
        if (handler != null)
            return handler.requestSystemAccess(new String(scriptPath, StandardCharsets.UTF_8));
        return SYSTEM_ACCESS_UNKNOWN;
    }

    public void setSafeAreaInsets(int left, int top, int right, int bottom) {
        c_setSafeAreaInsets(pointer, left, top, right, bottom);
    }

    public void setScreenDPI(int dpi) {
        c_setScreenDPI(pointer, dpi);
    }
    public int getScreenDPI() {
        return c_getScreenDPI(pointer);
    }

    public void setTextScaleFactor(float textScaleFactor) {
        c_setTextScaleFactor(pointer, textScaleFactor);
    }
    public float getTextScaleFactor() {
        return c_getTextScaleFactor(pointer);
    }

    // Control

    public void setTextEnterMode(int textEnterMode) {
        c_setTextEnterMode(pointer, textEnterMode);
    }

    public int getTextEnterMode() {
        return c_getTextEnterMode(pointer);
    }

    public void mouseButtonUp(int buttons, @NonNull PointF point, int modifiers) {
        mouseButtonUp(buttons, point, modifiers, point);
    }

    public void mouseButtonUp(int buttons, @NonNull PointF point, int modifiers, @NonNull PointF viewPoint) {
        // The core requests a context menu synchronously during mouseButtonUp.
        PointF previous = contextMenuAnchor;
        contextMenuAnchor = viewPoint;
        try {
            c_mouseButtonUp(pointer, buttons, point.x, point.y, modifiers);
        } finally {
            contextMenuAnchor = previous;
        }
    }

    public void mouseButtonCancel(int buttons, @NonNull PointF point, int modifiers) {
        c_mouseButtonCancel(pointer, buttons, point.x, point.y, modifiers);
    }

    public void interactionUpdate(int phase, double timestamp) {
        interactionUpdate(phase, timestamp, 0.0);
    }

    // inputAge includes queue delay; timestamp and age must use the input's monotonic clock.
    public void interactionUpdate(int phase, double timestamp, double inputAge) {
        c_interactionUpdate(pointer, phase, timestamp, inputAge);
    }

    public void mouseButtonDown(int buttons, @NonNull PointF point, int modifiers) {
        c_mouseButtonDown(pointer, buttons, point.x, point.y, modifiers);
    }

    public void mouseMove(int buttons, @NonNull PointF offset, int modifiers) {
        c_mouseMove(pointer, buttons, offset.x, offset.y, modifiers);
    }

    public void mouseWheel(float motion, int modifiers) {
        c_mouseWheel(pointer, motion, modifiers);
    }

    public boolean hasLuaTouchRegionAt(@NonNull PointF point) {
        return c_hasLuaTouchRegionAt(pointer, point.x, point.y);
    }

    public boolean touchDown(int id, @NonNull PointF point) {
        return c_touchDown(pointer, id, point.x, point.y);
    }

    public boolean touchMove(int id, @NonNull PointF point) {
        return c_touchMove(pointer, id, point.x, point.y);
    }

    public boolean touchUp(int id, @NonNull PointF point, boolean cancelled) {
        return c_touchUp(pointer, id, point.x, point.y, cancelled);
    }

    public void keyUp(int input) {
        c_keyUp(pointer, input);
    }

    public void keyDown(int input) {
        c_keyDown(pointer, input);
    }

    public void keyUp(int input, int key, int modifiers) {
        c_keyUpWithModifiers(pointer, input, key, modifiers);
    }

    public void keyDown(int input, int key, int modifers) {
        c_keyDownWithModifers(pointer, input, key, modifers);
    }

    public void charEnter(int input) {
        c_charEnter(pointer, input);
    }

    public void joystickButtonDown(int button) {
        c_joystickButtonDown(pointer, button);
    }

    public void joystickButtonUp(int button) {
        c_joystickButtonUp(pointer, button);
    }

    public void joystickAxis(int axis, float amount) {
        c_joystickAxis(pointer, axis, amount);
    }

    public void pinchUpdate(@NonNull PointF focus, float scale, boolean zoomFOV) {
        c_pinchUpdate(pointer, focus.x, focus.y, scale, zoomFOV);
    }

    public void rotateUpdate(@NonNull PointF focus, float rotation, boolean orbit) {
        c_rotateUpdate(pointer, focus.x, focus.y, rotation, orbit);
    }

    public void panUpdate(@NonNull PointF focus, @NonNull PointF offset, boolean orbit, boolean begin) {
        c_panUpdate(pointer, focus.x, focus.y, offset.x, offset.y, orbit, begin);
    }

    public void runScript(@NonNull String scriptPath) { runScript(scriptPath, SCRIPT_RUN_MODE_DEFAULT); }
    public void runScript(@NonNull String scriptPath, int mode) { c_runScript(pointer, scriptPath, mode); }
    public void runDemo() { c_runDemo(pointer); }
    public @NonNull String getCurrentURL() { return c_getCurrentURL(pointer); }
    public void goToURL(@NonNull String url) { c_goToURL(pointer, url); }

    public void setFont(@NonNull String fontPath, int collectionIndex, int fontSize) {
        c_setFont(pointer, fontPath, collectionIndex, fontSize);
    }

    public void setTitleFont(@NonNull String fontPath, int collectionIndex, int fontSize) {
        c_setTitleFont(pointer, fontPath, collectionIndex, fontSize);
    }

    public void setRendererFont(@NonNull String fontPath, int collectionIndex, int fontSize, int fontStyle) {
        c_setRendererFont(pointer, fontPath, collectionIndex, fontSize, fontStyle);
    }

    public void setPickTolerance(float pickTolerance) {
        c_setPickTolerance(pointer, pickTolerance);
    }

    public static int apiVersion() {
        return c_apiVersion();
    }

    public static boolean initGL() {
        return c_initGL();
    }
    public static void chdir(String path) { c_chdir(path);}

    public boolean saveScreenshot(@NonNull String filePath, int imageType) {
        return c_saveScreenshot(pointer, filePath, imageType);
    }

    // Locale
    public static @NonNull String getLanguage() { return c_getLanguage(); };
    public static void setLocaleDirectoryPath(@NonNull String localeDirectoryPath, @NonNull String locale, @NonNull String country) { c_setLocaleDirectoryPath(localeDirectoryPath, locale, country); }
    public static void setUpLocale() { c_setUpLocale(); }
    public static @NonNull String getLocalizedString(@NonNull String string) { return c_getLocalizedString(string, "celestia_ui"); }
    public static @NonNull String getLocalizedString(@NonNull String string, @NonNull String context) { return c_getLocalizedStringContext(string, context, "celestia_ui"); }

    public static @NonNull String getLocalizedStringDomain(@NonNull String string, @NonNull String domain) { return c_getLocalizedString(string, domain); }
    public static @NonNull String getLocalizedFilename(@NonNull String filename) { return c_getLocalizedFilename(filename); }
    public Simulation getSimulation() {
        if (simulation == null)
            simulation = new Simulation(c_getSimulation(pointer));
        return simulation;
    }

    public @NonNull String getRenderInfo() {
        return c_getRenderInfo(pointer);
    }

    public @NonNull List<Destination> getDestinations() {
        return c_getDestinations(pointer);
    }

    // C function
    private native void c_setContextMenuHandler(long ptr);
    private native void c_setFatalErrorHandler(long ptr);
    private native void c_setScriptHandlers(long ptr);
    private static native long c_init();
    private static native boolean c_startRenderer(long ptr, int shadowMapSize, int samples, boolean systemFonts);
    private static native boolean c_startSimulation(long ptr, String configFileName, String[] extraDirectories, String[] luaHooks, boolean meshLod, ProgressWatcher watcher);
    private static native void c_setRendererMixedImmersion(long ptr, boolean mixedImmersion);
    private static native void c_start(long ptr);
    private static native void c_start(long ptr, double secondsSinceEpoch);
    private static native void c_draw(long ptr);
    private static native void c_tick(long ptr);
    private static native void c_resize(long ptr, int w, int h);
    private static native int c_getWidth(long ptr);
    private static native int c_getHeight(long ptr);
    private static native void c_setSafeAreaInsets(long ptr, int left, int top, int right, int bottom);
    private static native void c_setScreenDPI(long ptr, int dpi);
    private static native int c_getScreenDPI(long ptr);
    private static native void c_setTextScaleFactor(long ptr, float textScaleFactor);
    private static native float c_getTextScaleFactor(long ptr);
    private static native long c_getSimulation(long ptr);

    // Control
    private static native void c_setTextEnterMode(long ptr, int textEnterMode);
    private static native int c_getTextEnterMode(long ptr);

    private static native void c_mouseButtonUp(long ptr, int buttons, float x, float y, int modifiers);
    private static native void c_mouseButtonCancel(long ptr, int buttons, float x, float y, int modifiers);
    private static native void c_interactionUpdate(long ptr, int phase, double timestamp, double inputAge);
    private static native void c_mouseButtonDown(long ptr, int buttons, float x, float y, int modifiers);
    private static native void c_mouseMove(long ptr, int buttons, float x, float y, int modifiers);
    private static native void c_mouseWheel(long ptr, float motion, int modifiers);
    private static native boolean c_hasLuaTouchRegionAt(long ptr, float x, float y);
    private static native boolean c_touchDown(long ptr, int id, float x, float y);
    private static native boolean c_touchMove(long ptr, int id, float x, float y);
    private static native boolean c_touchUp(long ptr, int id, float x, float y, boolean cancelled);
    private static native void c_keyUpWithModifiers(long ptr, int input, int key, int modifiers);
    private static native void c_keyDownWithModifers(long ptr, int input, int key, int modifiers);
    private static native void c_keyUp(long ptr, int input);
    private static native void c_keyDown(long ptr, int input);
    private static native void c_charEnter(long ptr, int input);
    private static native void c_joystickButtonDown(long ptr, int button);
    private static native void c_joystickButtonUp(long ptr, int button);
    private static native void c_joystickAxis(long ptr, int axis, float amount);
    private static native void c_pinchUpdate(long ptr, float focusX, float focusY, float scale, boolean zoomFOV);
    private static native void c_rotateUpdate(long ptr, float focusX, float focusY, float rotation, boolean orbit);
    private static native void c_panUpdate(long ptr, float focusX, float focusY, float dx, float dy, boolean orbit, boolean begin);
    private static native void c_runScript(long ptr, String path, int mode);
    private static native void c_runDemo(long ptr);
    private static native String c_getCurrentURL(long ptr);
    private static native void c_goToURL(long ptr, String url);

    private static native void c_setFont(long ptr, String fontPath, int collectionIndex, int fontSize);
    private static native void c_setTitleFont(long ptr, String fontPath, int collectionIndex, int fontSize);
    private static native void c_setRendererFont(long ptr, String fontPath, int collectionIndex, int fontSize, int fontStyle);

    private static native void c_setPickTolerance(long ptr, float pickTolerance);

    private static native int c_apiVersion();
    private static native boolean c_initGL();
    private static native void c_chdir(String path);

    private static native List<Destination> c_getDestinations(long ptr);

    // Locale
    private static native String c_getLanguage();
    private static native void c_setLocaleDirectoryPath(String path, String locale, String country);
    private static native void c_setUpLocale();
    private static native String c_getLocalizedString(String string, String domain);
    private static native String c_getLocalizedStringContext(String string, String context, String domain);
    private static native String c_getLocalizedFilename(String filename);

    private static native String c_getRenderInfo(long ptr);

    private static native boolean c_saveScreenshot(long ptr, String filePath, int imageType);

    private final static String TAG = "CelestiaAppCore";

    // Settings
    public boolean getBooleanValueForPield(@NonNull String field) {
        try {
            Method method = getClass().getDeclaredMethod("get" + field);
            Object value = method.invoke(this);
            return (boolean)value;
        } catch (Exception e) {
            Log.e(TAG, "Failed to get field " + field);
        }
        return false;
    }

    public void setBooleanValueForField(@NonNull String field, boolean value) {
        try {
            Method method = getClass().getDeclaredMethod("set" + field, boolean.class);
            method.invoke(this, value);
        } catch (Exception e) {
            Log.e(TAG, "Failed to set field " + field);
        }
    }

    public int getIntValueForField(@NonNull String field) {
        try {
            Method method = getClass().getDeclaredMethod("get" + field);
            Object value = method.invoke(this);
            return (int)value;
        } catch (Exception e) {
            Log.e(TAG, "Failed to get field " + field);
        }
        return 0;
    }

    public void setIntValueForField(@NonNull String field, int value) {
        try {
            Method method = getClass().getDeclaredMethod("set" + field, int.class);
            method.invoke(this, value);
        } catch (Exception e) {
            Log.e(TAG, "Failed to set field " + field);
        }
    }

    public void setDoubleValueForField(@NonNull String field, double value) {
        try {
            Method method = getClass().getDeclaredMethod("set" + field, double.class);
            method.invoke(this, value);
        } catch (Exception e) {
            Log.e(TAG, "Failed to set field " + field);
        }
    }

    public double getDoubleValueForField(@NonNull String field) {
        try {
            Method method = getClass().getDeclaredMethod("get" + field);
            Object value = method.invoke(this);
            return (double)value;
        } catch (Exception e) {
            Log.e(TAG, "Failed to get field " + field);
        }
        return 0.0;
    }

    public boolean getShowStars() { return c_getShowStars(pointer); }
    public void setShowStars(boolean showStars) { c_setShowStars(pointer, showStars); }
    private static native void c_setShowStars(long pointer, boolean showStars);
    private native boolean c_getShowStars(long pointer);
    public boolean getShowPlanets() { return c_getShowPlanets(pointer); }
    public void setShowPlanets(boolean showPlanets) { c_setShowPlanets(pointer, showPlanets); }
    private static native void c_setShowPlanets(long pointer, boolean showPlanets);
    private native boolean c_getShowPlanets(long pointer);
    public boolean getShowDwarfPlanets() { return c_getShowDwarfPlanets(pointer); }
    public void setShowDwarfPlanets(boolean showDwarfPlanets) { c_setShowDwarfPlanets(pointer, showDwarfPlanets); }
    private static native void c_setShowDwarfPlanets(long pointer, boolean showDwarfPlanets);
    private native boolean c_getShowDwarfPlanets(long pointer);
    public boolean getShowMoons() { return c_getShowMoons(pointer); }
    public void setShowMoons(boolean showMoons) { c_setShowMoons(pointer, showMoons); }
    private static native void c_setShowMoons(long pointer, boolean showMoons);
    private native boolean c_getShowMoons(long pointer);
    public boolean getShowMinorMoons() { return c_getShowMinorMoons(pointer); }
    public void setShowMinorMoons(boolean showMinorMoons) { c_setShowMinorMoons(pointer, showMinorMoons); }
    private static native void c_setShowMinorMoons(long pointer, boolean showMinorMoons);
    private native boolean c_getShowMinorMoons(long pointer);
    public boolean getShowAsteroids() { return c_getShowAsteroids(pointer); }
    public void setShowAsteroids(boolean showAsteroids) { c_setShowAsteroids(pointer, showAsteroids); }
    private static native void c_setShowAsteroids(long pointer, boolean showAsteroids);
    private native boolean c_getShowAsteroids(long pointer);
    public boolean getShowComets() { return c_getShowComets(pointer); }
    public void setShowComets(boolean showComets) { c_setShowComets(pointer, showComets); }
    private static native void c_setShowComets(long pointer, boolean showComets);
    private native boolean c_getShowComets(long pointer);
    public boolean getShowSpacecrafts() { return c_getShowSpacecrafts(pointer); }
    public void setShowSpacecrafts(boolean showSpacecrafts) { c_setShowSpacecrafts(pointer, showSpacecrafts); }
    private static native void c_setShowSpacecrafts(long pointer, boolean showSpacecrafts);
    private native boolean c_getShowSpacecrafts(long pointer);
    public boolean getShowGalaxies() { return c_getShowGalaxies(pointer); }
    public void setShowGalaxies(boolean showGalaxies) { c_setShowGalaxies(pointer, showGalaxies); }
    private static native void c_setShowGalaxies(long pointer, boolean showGalaxies);
    private native boolean c_getShowGalaxies(long pointer);
    public boolean getShowGlobulars() { return c_getShowGlobulars(pointer); }
    public void setShowGlobulars(boolean showGlobulars) { c_setShowGlobulars(pointer, showGlobulars); }
    private static native void c_setShowGlobulars(long pointer, boolean showGlobulars);
    private native boolean c_getShowGlobulars(long pointer);
    public boolean getShowNebulae() { return c_getShowNebulae(pointer); }
    public void setShowNebulae(boolean showNebulae) { c_setShowNebulae(pointer, showNebulae); }
    private static native void c_setShowNebulae(long pointer, boolean showNebulae);
    private native boolean c_getShowNebulae(long pointer);
    public boolean getShowOpenClusters() { return c_getShowOpenClusters(pointer); }
    public void setShowOpenClusters(boolean showOpenClusters) { c_setShowOpenClusters(pointer, showOpenClusters); }
    private static native void c_setShowOpenClusters(long pointer, boolean showOpenClusters);
    private native boolean c_getShowOpenClusters(long pointer);
    public boolean getShowDiagrams() { return c_getShowDiagrams(pointer); }
    public void setShowDiagrams(boolean showDiagrams) { c_setShowDiagrams(pointer, showDiagrams); }
    private static native void c_setShowDiagrams(long pointer, boolean showDiagrams);
    private native boolean c_getShowDiagrams(long pointer);
    public boolean getShowBoundaries() { return c_getShowBoundaries(pointer); }
    public void setShowBoundaries(boolean showBoundaries) { c_setShowBoundaries(pointer, showBoundaries); }
    private static native void c_setShowBoundaries(long pointer, boolean showBoundaries);
    private native boolean c_getShowBoundaries(long pointer);
    public boolean getShowCloudMaps() { return c_getShowCloudMaps(pointer); }
    public void setShowCloudMaps(boolean showCloudMaps) { c_setShowCloudMaps(pointer, showCloudMaps); }
    private static native void c_setShowCloudMaps(long pointer, boolean showCloudMaps);
    private native boolean c_getShowCloudMaps(long pointer);
    public boolean getShowNightMaps() { return c_getShowNightMaps(pointer); }
    public void setShowNightMaps(boolean showNightMaps) { c_setShowNightMaps(pointer, showNightMaps); }
    private static native void c_setShowNightMaps(long pointer, boolean showNightMaps);
    private native boolean c_getShowNightMaps(long pointer);
    public boolean getShowAtmospheres() { return c_getShowAtmospheres(pointer); }
    public void setShowAtmospheres(boolean showAtmospheres) { c_setShowAtmospheres(pointer, showAtmospheres); }
    private static native void c_setShowAtmospheres(long pointer, boolean showAtmospheres);
    private native boolean c_getShowAtmospheres(long pointer);
    public boolean getShowCometTails() { return c_getShowCometTails(pointer); }
    public void setShowCometTails(boolean showCometTails) { c_setShowCometTails(pointer, showCometTails); }
    private static native void c_setShowCometTails(long pointer, boolean showCometTails);
    private native boolean c_getShowCometTails(long pointer);
    public boolean getShowPlanetRings() { return c_getShowPlanetRings(pointer); }
    public void setShowPlanetRings(boolean showPlanetRings) { c_setShowPlanetRings(pointer, showPlanetRings); }
    private static native void c_setShowPlanetRings(long pointer, boolean showPlanetRings);
    private native boolean c_getShowPlanetRings(long pointer);
    public boolean getShowMarkers() { return c_getShowMarkers(pointer); }
    public void setShowMarkers(boolean showMarkers) { c_setShowMarkers(pointer, showMarkers); }
    private static native void c_setShowMarkers(long pointer, boolean showMarkers);
    private native boolean c_getShowMarkers(long pointer);
    public boolean getShowOrbits() { return c_getShowOrbits(pointer); }
    public void setShowOrbits(boolean showOrbits) { c_setShowOrbits(pointer, showOrbits); }
    private static native void c_setShowOrbits(long pointer, boolean showOrbits);
    private native boolean c_getShowOrbits(long pointer);
    public boolean getShowFadingOrbits() { return c_getShowFadingOrbits(pointer); }
    public void setShowFadingOrbits(boolean showFadingOrbits) { c_setShowFadingOrbits(pointer, showFadingOrbits); }
    private static native void c_setShowFadingOrbits(long pointer, boolean showFadingOrbits);
    private native boolean c_getShowFadingOrbits(long pointer);
    public boolean getShowPartialTrajectories() { return c_getShowPartialTrajectories(pointer); }
    public void setShowPartialTrajectories(boolean showPartialTrajectories) { c_setShowPartialTrajectories(pointer, showPartialTrajectories); }
    private static native void c_setShowPartialTrajectories(long pointer, boolean showPartialTrajectories);
    private native boolean c_getShowPartialTrajectories(long pointer);
    public boolean getShowSmoothLines() { return c_getShowSmoothLines(pointer); }
    public void setShowSmoothLines(boolean showSmoothLines) { c_setShowSmoothLines(pointer, showSmoothLines); }
    private static native void c_setShowSmoothLines(long pointer, boolean showSmoothLines);
    private native boolean c_getShowSmoothLines(long pointer);
    public boolean getShowEclipseShadows() { return c_getShowEclipseShadows(pointer); }
    public void setShowEclipseShadows(boolean showEclipseShadows) { c_setShowEclipseShadows(pointer, showEclipseShadows); }
    private static native void c_setShowEclipseShadows(long pointer, boolean showEclipseShadows);
    private native boolean c_getShowEclipseShadows(long pointer);
    public boolean getShowRingShadows() { return c_getShowRingShadows(pointer); }
    public void setShowRingShadows(boolean showRingShadows) { c_setShowRingShadows(pointer, showRingShadows); }
    private static native void c_setShowRingShadows(long pointer, boolean showRingShadows);
    private native boolean c_getShowRingShadows(long pointer);
    public boolean getShowCloudShadows() { return c_getShowCloudShadows(pointer); }
    public void setShowCloudShadows(boolean showCloudShadows) { c_setShowCloudShadows(pointer, showCloudShadows); }
    private static native void c_setShowCloudShadows(long pointer, boolean showCloudShadows);
    private native boolean c_getShowCloudShadows(long pointer);
    public boolean getShowAutoMag() { return c_getShowAutoMag(pointer); }
    public void setShowAutoMag(boolean showAutoMag) { c_setShowAutoMag(pointer, showAutoMag); }
    private static native void c_setShowAutoMag(long pointer, boolean showAutoMag);
    private native boolean c_getShowAutoMag(long pointer);
    public boolean getShowCelestialSphere() { return c_getShowCelestialSphere(pointer); }
    public void setShowCelestialSphere(boolean showCelestialSphere) { c_setShowCelestialSphere(pointer, showCelestialSphere); }
    private static native void c_setShowCelestialSphere(long pointer, boolean showCelestialSphere);
    private native boolean c_getShowCelestialSphere(long pointer);
    public boolean getShowEclipticGrid() { return c_getShowEclipticGrid(pointer); }
    public void setShowEclipticGrid(boolean showEclipticGrid) { c_setShowEclipticGrid(pointer, showEclipticGrid); }
    private static native void c_setShowEclipticGrid(long pointer, boolean showEclipticGrid);
    private native boolean c_getShowEclipticGrid(long pointer);
    public boolean getShowHorizonGrid() { return c_getShowHorizonGrid(pointer); }
    public void setShowHorizonGrid(boolean showHorizonGrid) { c_setShowHorizonGrid(pointer, showHorizonGrid); }
    private static native void c_setShowHorizonGrid(long pointer, boolean showHorizonGrid);
    private native boolean c_getShowHorizonGrid(long pointer);
    public boolean getShowGalacticGrid() { return c_getShowGalacticGrid(pointer); }
    public void setShowGalacticGrid(boolean showGalacticGrid) { c_setShowGalacticGrid(pointer, showGalacticGrid); }
    private static native void c_setShowGalacticGrid(long pointer, boolean showGalacticGrid);
    private native boolean c_getShowGalacticGrid(long pointer);
    public boolean getShowEcliptic() { return c_getShowEcliptic(pointer); }
    public void setShowEcliptic(boolean showEcliptic) { c_setShowEcliptic(pointer, showEcliptic); }
    private static native void c_setShowEcliptic(long pointer, boolean showEcliptic);
    private native boolean c_getShowEcliptic(long pointer);

    public boolean getShowStarLabels() { return c_getShowStarLabels(pointer); }
    public void setShowStarLabels(boolean showStarLabels) { c_setShowStarLabels(pointer, showStarLabels); }
    private static native void c_setShowStarLabels(long pointer, boolean showStarLabels);
    private native boolean c_getShowStarLabels(long pointer);
    public boolean getShowPlanetLabels() { return c_getShowPlanetLabels(pointer); }
    public void setShowPlanetLabels(boolean showPlanetLabels) { c_setShowPlanetLabels(pointer, showPlanetLabels); }
    private static native void c_setShowPlanetLabels(long pointer, boolean showPlanetLabels);
    private native boolean c_getShowPlanetLabels(long pointer);
    public boolean getShowMoonLabels() { return c_getShowMoonLabels(pointer); }
    public void setShowMoonLabels(boolean showMoonLabels) { c_setShowMoonLabels(pointer, showMoonLabels); }
    private static native void c_setShowMoonLabels(long pointer, boolean showMoonLabels);
    private native boolean c_getShowMoonLabels(long pointer);
    public boolean getShowConstellationLabels() { return c_getShowConstellationLabels(pointer); }
    public void setShowConstellationLabels(boolean showConstellationLabels) { c_setShowConstellationLabels(pointer, showConstellationLabels); }
    private static native void c_setShowConstellationLabels(long pointer, boolean showConstellationLabels);
    private native boolean c_getShowConstellationLabels(long pointer);
    public boolean getShowGalaxyLabels() { return c_getShowGalaxyLabels(pointer); }
    public void setShowGalaxyLabels(boolean showGalaxyLabels) { c_setShowGalaxyLabels(pointer, showGalaxyLabels); }
    private static native void c_setShowGalaxyLabels(long pointer, boolean showGalaxyLabels);
    private native boolean c_getShowGalaxyLabels(long pointer);
    public boolean getShowGlobularLabels() { return c_getShowGlobularLabels(pointer); }
    public void setShowGlobularLabels(boolean showGlobularLabels) { c_setShowGlobularLabels(pointer, showGlobularLabels); }
    private static native void c_setShowGlobularLabels(long pointer, boolean showGlobularLabels);
    private native boolean c_getShowGlobularLabels(long pointer);
    public boolean getShowNebulaLabels() { return c_getShowNebulaLabels(pointer); }
    public void setShowNebulaLabels(boolean showNebulaLabels) { c_setShowNebulaLabels(pointer, showNebulaLabels); }
    private static native void c_setShowNebulaLabels(long pointer, boolean showNebulaLabels);
    private native boolean c_getShowNebulaLabels(long pointer);
    public boolean getShowOpenClusterLabels() { return c_getShowOpenClusterLabels(pointer); }
    public void setShowOpenClusterLabels(boolean showOpenClusterLabels) { c_setShowOpenClusterLabels(pointer, showOpenClusterLabels); }
    private static native void c_setShowOpenClusterLabels(long pointer, boolean showOpenClusterLabels);
    private native boolean c_getShowOpenClusterLabels(long pointer);
    public boolean getShowAsteroidLabels() { return c_getShowAsteroidLabels(pointer); }
    public void setShowAsteroidLabels(boolean showAsteroidLabels) { c_setShowAsteroidLabels(pointer, showAsteroidLabels); }
    private static native void c_setShowAsteroidLabels(long pointer, boolean showAsteroidLabels);
    private native boolean c_getShowAsteroidLabels(long pointer);
    public boolean getShowSpacecraftLabels() { return c_getShowSpacecraftLabels(pointer); }
    public void setShowSpacecraftLabels(boolean showSpacecraftLabels) { c_setShowSpacecraftLabels(pointer, showSpacecraftLabels); }
    private static native void c_setShowSpacecraftLabels(long pointer, boolean showSpacecraftLabels);
    private native boolean c_getShowSpacecraftLabels(long pointer);
    public boolean getShowLocationLabels() { return c_getShowLocationLabels(pointer); }
    public void setShowLocationLabels(boolean showLocationLabels) { c_setShowLocationLabels(pointer, showLocationLabels); }
    private static native void c_setShowLocationLabels(long pointer, boolean showLocationLabels);
    private native boolean c_getShowLocationLabels(long pointer);
    public boolean getShowCometLabels() { return c_getShowCometLabels(pointer); }
    public void setShowCometLabels(boolean showCometLabels) { c_setShowCometLabels(pointer, showCometLabels); }
    private static native void c_setShowCometLabels(long pointer, boolean showCometLabels);
    private native boolean c_getShowCometLabels(long pointer);
    public boolean getShowDwarfPlanetLabels() { return c_getShowDwarfPlanetLabels(pointer); }
    public void setShowDwarfPlanetLabels(boolean showDwarfPlanetLabels) { c_setShowDwarfPlanetLabels(pointer, showDwarfPlanetLabels); }
    private static native void c_setShowDwarfPlanetLabels(long pointer, boolean showDwarfPlanetLabels);
    private native boolean c_getShowDwarfPlanetLabels(long pointer);
    public boolean getShowMinorMoonLabels() { return c_getShowMinorMoonLabels(pointer); }
    public void setShowMinorMoonLabels(boolean showMinorMoonLabels) { c_setShowMinorMoonLabels(pointer, showMinorMoonLabels); }
    private static native void c_setShowMinorMoonLabels(long pointer, boolean showMinorMoonLabels);
    private native boolean c_getShowMinorMoonLabels(long pointer);

    // ShowLatinConstellationLabels (UI) is the opposite value of ShowI18nConstellationLabels
    public boolean getShowLatinConstellationLabels() { return !c_getShowI18nConstellationLabels(pointer); }
    public void setShowLatinConstellationLabels(boolean showLatinConstellationLabels) { c_setShowI18nConstellationLabels(pointer, !showLatinConstellationLabels); }
    private static native void c_setShowI18nConstellationLabels(long pointer, boolean showI18nConstellationLabels);
    private static native boolean c_getShowI18nConstellationLabels(long pointer);

    public boolean getShowPlanetOrbits() { return c_getShowPlanetOrbits(pointer); }
    public void setShowPlanetOrbits(boolean showPlanetOrbits) { c_setShowPlanetOrbits(pointer, showPlanetOrbits); }
    private static native void c_setShowPlanetOrbits(long pointer, boolean showPlanetOrbits);
    private native boolean c_getShowPlanetOrbits(long pointer);
    public boolean getShowMoonOrbits() { return c_getShowMoonOrbits(pointer); }
    public void setShowMoonOrbits(boolean showMoonOrbits) { c_setShowMoonOrbits(pointer, showMoonOrbits); }
    private static native void c_setShowMoonOrbits(long pointer, boolean showMoonOrbits);
    private native boolean c_getShowMoonOrbits(long pointer);
    public boolean getShowAsteroidOrbits() { return c_getShowAsteroidOrbits(pointer); }
    public void setShowAsteroidOrbits(boolean showAsteroidOrbits) { c_setShowAsteroidOrbits(pointer, showAsteroidOrbits); }
    private static native void c_setShowAsteroidOrbits(long pointer, boolean showAsteroidOrbits);
    private native boolean c_getShowAsteroidOrbits(long pointer);
    public boolean getShowSpacecraftOrbits() { return c_getShowSpacecraftOrbits(pointer); }
    public void setShowSpacecraftOrbits(boolean showSpacecraftOrbits) { c_setShowSpacecraftOrbits(pointer, showSpacecraftOrbits); }
    private static native void c_setShowSpacecraftOrbits(long pointer, boolean showSpacecraftOrbits);
    private native boolean c_getShowSpacecraftOrbits(long pointer);
    public boolean getShowCometOrbits() { return c_getShowCometOrbits(pointer); }
    public void setShowCometOrbits(boolean showCometOrbits) { c_setShowCometOrbits(pointer, showCometOrbits); }
    private static native void c_setShowCometOrbits(long pointer, boolean showCometOrbits);
    private native boolean c_getShowCometOrbits(long pointer);
    public boolean getShowStellarOrbits() { return c_getShowStellarOrbits(pointer); }
    public void setShowStellarOrbits(boolean showStellarOrbits) { c_setShowStellarOrbits(pointer, showStellarOrbits); }
    private static native void c_setShowStellarOrbits(long pointer, boolean showStellarOrbits);
    private native boolean c_getShowStellarOrbits(long pointer);
    public boolean getShowDwarfPlanetOrbits() { return c_getShowDwarfPlanetOrbits(pointer); }
    public void setShowDwarfPlanetOrbits(boolean showDwarfPlanetOrbits) { c_setShowDwarfPlanetOrbits(pointer, showDwarfPlanetOrbits); }
    private static native void c_setShowDwarfPlanetOrbits(long pointer, boolean showDwarfPlanetOrbits);
    private native boolean c_getShowDwarfPlanetOrbits(long pointer);
    public boolean getShowMinorMoonOrbits() { return c_getShowMinorMoonOrbits(pointer); }
    public void setShowMinorMoonOrbits(boolean showMinorMoonOrbits) { c_setShowMinorMoonOrbits(pointer, showMinorMoonOrbits); }
    private static native void c_setShowMinorMoonOrbits(long pointer, boolean showMinorMoonOrbits);
    private native boolean c_getShowMinorMoonOrbits(long pointer);

    public boolean getShowCityLabels() { return c_getShowCityLabels(pointer); }
    public void setShowCityLabels(boolean showCityLabels) { c_setShowCityLabels(pointer, showCityLabels); }
    private static native void c_setShowCityLabels(long pointer, boolean showCityLabels);
    private native boolean c_getShowCityLabels(long pointer);
    public boolean getShowObservatoryLabels() { return c_getShowObservatoryLabels(pointer); }
    public void setShowObservatoryLabels(boolean showObservatoryLabels) { c_setShowObservatoryLabels(pointer, showObservatoryLabels); }
    private static native void c_setShowObservatoryLabels(long pointer, boolean showObservatoryLabels);
    private native boolean c_getShowObservatoryLabels(long pointer);
    public boolean getShowLandingSiteLabels() { return c_getShowLandingSiteLabels(pointer); }
    public void setShowLandingSiteLabels(boolean showLandingSiteLabels) { c_setShowLandingSiteLabels(pointer, showLandingSiteLabels); }
    private static native void c_setShowLandingSiteLabels(long pointer, boolean showLandingSiteLabels);
    private native boolean c_getShowLandingSiteLabels(long pointer);
    public boolean getShowCraterLabels() { return c_getShowCraterLabels(pointer); }
    public void setShowCraterLabels(boolean showCraterLabels) { c_setShowCraterLabels(pointer, showCraterLabels); }
    private static native void c_setShowCraterLabels(long pointer, boolean showCraterLabels);
    private native boolean c_getShowCraterLabels(long pointer);
    public boolean getShowVallisLabels() { return c_getShowVallisLabels(pointer); }
    public void setShowVallisLabels(boolean showVallisLabels) { c_setShowVallisLabels(pointer, showVallisLabels); }
    private static native void c_setShowVallisLabels(long pointer, boolean showVallisLabels);
    private native boolean c_getShowVallisLabels(long pointer);
    public boolean getShowMonsLabels() { return c_getShowMonsLabels(pointer); }
    public void setShowMonsLabels(boolean showMonsLabels) { c_setShowMonsLabels(pointer, showMonsLabels); }
    private static native void c_setShowMonsLabels(long pointer, boolean showMonsLabels);
    private native boolean c_getShowMonsLabels(long pointer);
    public boolean getShowPlanumLabels() { return c_getShowPlanumLabels(pointer); }
    public void setShowPlanumLabels(boolean showPlanumLabels) { c_setShowPlanumLabels(pointer, showPlanumLabels); }
    private static native void c_setShowPlanumLabels(long pointer, boolean showPlanumLabels);
    private native boolean c_getShowPlanumLabels(long pointer);
    public boolean getShowChasmaLabels() { return c_getShowChasmaLabels(pointer); }
    public void setShowChasmaLabels(boolean showChasmaLabels) { c_setShowChasmaLabels(pointer, showChasmaLabels); }
    private static native void c_setShowChasmaLabels(long pointer, boolean showChasmaLabels);
    private native boolean c_getShowChasmaLabels(long pointer);
    public boolean getShowCollumLabels() { return c_getShowCollumLabels(pointer); }
    public void setShowCollumLabels(boolean showCollumLabels) { c_setShowCollumLabels(pointer, showCollumLabels); }
    private static native void c_setShowCollumLabels(long pointer, boolean showCollumLabels);
    private native boolean c_getShowCollumLabels(long pointer);
    public boolean getShowPateraLabels() { return c_getShowPateraLabels(pointer); }
    public void setShowPateraLabels(boolean showPateraLabels) { c_setShowPateraLabels(pointer, showPateraLabels); }
    private static native void c_setShowPateraLabels(long pointer, boolean showPateraLabels);
    private native boolean c_getShowPateraLabels(long pointer);
    public boolean getShowMareLabels() { return c_getShowMareLabels(pointer); }
    public void setShowMareLabels(boolean showMareLabels) { c_setShowMareLabels(pointer, showMareLabels); }
    private static native void c_setShowMareLabels(long pointer, boolean showMareLabels);
    private native boolean c_getShowMareLabels(long pointer);
    public boolean getShowRupesLabels() { return c_getShowRupesLabels(pointer); }
    public void setShowRupesLabels(boolean showRupesLabels) { c_setShowRupesLabels(pointer, showRupesLabels); }
    private static native void c_setShowRupesLabels(long pointer, boolean showRupesLabels);
    private native boolean c_getShowRupesLabels(long pointer);
    public boolean getShowTesseraLabels() { return c_getShowTesseraLabels(pointer); }
    public void setShowTesseraLabels(boolean showTesseraLabels) { c_setShowTesseraLabels(pointer, showTesseraLabels); }
    private static native void c_setShowTesseraLabels(long pointer, boolean showTesseraLabels);
    private native boolean c_getShowTesseraLabels(long pointer);
    public boolean getShowRegioLabels() { return c_getShowRegioLabels(pointer); }
    public void setShowRegioLabels(boolean showRegioLabels) { c_setShowRegioLabels(pointer, showRegioLabels); }
    private static native void c_setShowRegioLabels(long pointer, boolean showRegioLabels);
    private native boolean c_getShowRegioLabels(long pointer);
    public boolean getShowChaosLabels() { return c_getShowChaosLabels(pointer); }
    public void setShowChaosLabels(boolean showChaosLabels) { c_setShowChaosLabels(pointer, showChaosLabels); }
    private static native void c_setShowChaosLabels(long pointer, boolean showChaosLabels);
    private native boolean c_getShowChaosLabels(long pointer);
    public boolean getShowTerraLabels() { return c_getShowTerraLabels(pointer); }
    public void setShowTerraLabels(boolean showTerraLabels) { c_setShowTerraLabels(pointer, showTerraLabels); }
    private static native void c_setShowTerraLabels(long pointer, boolean showTerraLabels);
    private native boolean c_getShowTerraLabels(long pointer);
    public boolean getShowAstrumLabels() { return c_getShowAstrumLabels(pointer); }
    public void setShowAstrumLabels(boolean showAstrumLabels) { c_setShowAstrumLabels(pointer, showAstrumLabels); }
    private static native void c_setShowAstrumLabels(long pointer, boolean showAstrumLabels);
    private native boolean c_getShowAstrumLabels(long pointer);
    public boolean getShowCoronaLabels() { return c_getShowCoronaLabels(pointer); }
    public void setShowCoronaLabels(boolean showCoronaLabels) { c_setShowCoronaLabels(pointer, showCoronaLabels); }
    private static native void c_setShowCoronaLabels(long pointer, boolean showCoronaLabels);
    private native boolean c_getShowCoronaLabels(long pointer);
    public boolean getShowDorsumLabels() { return c_getShowDorsumLabels(pointer); }
    public void setShowDorsumLabels(boolean showDorsumLabels) { c_setShowDorsumLabels(pointer, showDorsumLabels); }
    private static native void c_setShowDorsumLabels(long pointer, boolean showDorsumLabels);
    private native boolean c_getShowDorsumLabels(long pointer);
    public boolean getShowFossaLabels() { return c_getShowFossaLabels(pointer); }
    public void setShowFossaLabels(boolean showFossaLabels) { c_setShowFossaLabels(pointer, showFossaLabels); }
    private static native void c_setShowFossaLabels(long pointer, boolean showFossaLabels);
    private native boolean c_getShowFossaLabels(long pointer);
    public boolean getShowCatenaLabels() { return c_getShowCatenaLabels(pointer); }
    public void setShowCatenaLabels(boolean showCatenaLabels) { c_setShowCatenaLabels(pointer, showCatenaLabels); }
    private static native void c_setShowCatenaLabels(long pointer, boolean showCatenaLabels);
    private native boolean c_getShowCatenaLabels(long pointer);
    public boolean getShowMensaLabels() { return c_getShowMensaLabels(pointer); }
    public void setShowMensaLabels(boolean showMensaLabels) { c_setShowMensaLabels(pointer, showMensaLabels); }
    private static native void c_setShowMensaLabels(long pointer, boolean showMensaLabels);
    private native boolean c_getShowMensaLabels(long pointer);
    public boolean getShowRimaLabels() { return c_getShowRimaLabels(pointer); }
    public void setShowRimaLabels(boolean showRimaLabels) { c_setShowRimaLabels(pointer, showRimaLabels); }
    private static native void c_setShowRimaLabels(long pointer, boolean showRimaLabels);
    private native boolean c_getShowRimaLabels(long pointer);
    public boolean getShowUndaeLabels() { return c_getShowUndaeLabels(pointer); }
    public void setShowUndaeLabels(boolean showUndaeLabels) { c_setShowUndaeLabels(pointer, showUndaeLabels); }
    private static native void c_setShowUndaeLabels(long pointer, boolean showUndaeLabels);
    private native boolean c_getShowUndaeLabels(long pointer);
    public boolean getShowReticulumLabels() { return c_getShowReticulumLabels(pointer); }
    public void setShowReticulumLabels(boolean showReticulumLabels) { c_setShowReticulumLabels(pointer, showReticulumLabels); }
    private static native void c_setShowReticulumLabels(long pointer, boolean showReticulumLabels);
    private native boolean c_getShowReticulumLabels(long pointer);
    public boolean getShowPlanitiaLabels() { return c_getShowPlanitiaLabels(pointer); }
    public void setShowPlanitiaLabels(boolean showPlanitiaLabels) { c_setShowPlanitiaLabels(pointer, showPlanitiaLabels); }
    private static native void c_setShowPlanitiaLabels(long pointer, boolean showPlanitiaLabels);
    private native boolean c_getShowPlanitiaLabels(long pointer);
    public boolean getShowLineaLabels() { return c_getShowLineaLabels(pointer); }
    public void setShowLineaLabels(boolean showLineaLabels) { c_setShowLineaLabels(pointer, showLineaLabels); }
    private static native void c_setShowLineaLabels(long pointer, boolean showLineaLabels);
    private native boolean c_getShowLineaLabels(long pointer);
    public boolean getShowFluctusLabels() { return c_getShowFluctusLabels(pointer); }
    public void setShowFluctusLabels(boolean showFluctusLabels) { c_setShowFluctusLabels(pointer, showFluctusLabels); }
    private static native void c_setShowFluctusLabels(long pointer, boolean showFluctusLabels);
    private native boolean c_getShowFluctusLabels(long pointer);
    public boolean getShowFarrumLabels() { return c_getShowFarrumLabels(pointer); }
    public void setShowFarrumLabels(boolean showFarrumLabels) { c_setShowFarrumLabels(pointer, showFarrumLabels); }
    private static native void c_setShowFarrumLabels(long pointer, boolean showFarrumLabels);
    private native boolean c_getShowFarrumLabels(long pointer);
    public boolean getShowEruptiveCenterLabels() { return c_getShowEruptiveCenterLabels(pointer); }
    public void setShowEruptiveCenterLabels(boolean showEruptiveCenterLabels) { c_setShowEruptiveCenterLabels(pointer, showEruptiveCenterLabels); }
    private static native void c_setShowEruptiveCenterLabels(long pointer, boolean showEruptiveCenterLabels);
    private native boolean c_getShowEruptiveCenterLabels(long pointer);
    public boolean getShowTholusLabels() { return c_getShowTholusLabels(pointer); }
    public void setShowTholusLabels(boolean showTholusLabels) { c_setShowTholusLabels(pointer, showTholusLabels); }
    private static native void c_setShowTholusLabels(long pointer, boolean showTholusLabels);
    private native boolean c_getShowTholusLabels(long pointer);
    public boolean getShowInsulaLabels() { return c_getShowInsulaLabels(pointer); }
    public void setShowInsulaLabels(boolean showInsulaLabels) { c_setShowInsulaLabels(pointer, showInsulaLabels); }
    private static native void c_setShowInsulaLabels(long pointer, boolean showInsulaLabels);
    private native boolean c_getShowInsulaLabels(long pointer);
    public boolean getShowAlbedoLabels() { return c_getShowAlbedoLabels(pointer); }
    public void setShowAlbedoLabels(boolean showAlbedoLabels) { c_setShowAlbedoLabels(pointer, showAlbedoLabels); }
    private static native void c_setShowAlbedoLabels(long pointer, boolean showAlbedoLabels);
    private native boolean c_getShowAlbedoLabels(long pointer);
    public boolean getShowArcusLabels() { return c_getShowArcusLabels(pointer); }
    public void setShowArcusLabels(boolean showArcusLabels) { c_setShowArcusLabels(pointer, showArcusLabels); }
    private static native void c_setShowArcusLabels(long pointer, boolean showArcusLabels);
    private native boolean c_getShowArcusLabels(long pointer);
    public boolean getShowCavusLabels() { return c_getShowCavusLabels(pointer); }
    public void setShowCavusLabels(boolean showCavusLabels) { c_setShowCavusLabels(pointer, showCavusLabels); }
    private static native void c_setShowCavusLabels(long pointer, boolean showCavusLabels);
    private native boolean c_getShowCavusLabels(long pointer);
    public boolean getShowCollesLabels() { return c_getShowCollesLabels(pointer); }
    public void setShowCollesLabels(boolean showCollesLabels) { c_setShowCollesLabels(pointer, showCollesLabels); }
    private static native void c_setShowCollesLabels(long pointer, boolean showCollesLabels);
    private native boolean c_getShowCollesLabels(long pointer);
    public boolean getShowFaculaLabels() { return c_getShowFaculaLabels(pointer); }
    public void setShowFaculaLabels(boolean showFaculaLabels) { c_setShowFaculaLabels(pointer, showFaculaLabels); }
    private static native void c_setShowFaculaLabels(long pointer, boolean showFaculaLabels);
    private native boolean c_getShowFaculaLabels(long pointer);
    public boolean getShowFlexusLabels() { return c_getShowFlexusLabels(pointer); }
    public void setShowFlexusLabels(boolean showFlexusLabels) { c_setShowFlexusLabels(pointer, showFlexusLabels); }
    private static native void c_setShowFlexusLabels(long pointer, boolean showFlexusLabels);
    private native boolean c_getShowFlexusLabels(long pointer);
    public boolean getShowFlumenLabels() { return c_getShowFlumenLabels(pointer); }
    public void setShowFlumenLabels(boolean showFlumenLabels) { c_setShowFlumenLabels(pointer, showFlumenLabels); }
    private static native void c_setShowFlumenLabels(long pointer, boolean showFlumenLabels);
    private native boolean c_getShowFlumenLabels(long pointer);
    public boolean getShowFretumLabels() { return c_getShowFretumLabels(pointer); }
    public void setShowFretumLabels(boolean showFretumLabels) { c_setShowFretumLabels(pointer, showFretumLabels); }
    private static native void c_setShowFretumLabels(long pointer, boolean showFretumLabels);
    private native boolean c_getShowFretumLabels(long pointer);
    public boolean getShowLabesLabels() { return c_getShowLabesLabels(pointer); }
    public void setShowLabesLabels(boolean showLabesLabels) { c_setShowLabesLabels(pointer, showLabesLabels); }
    private static native void c_setShowLabesLabels(long pointer, boolean showLabesLabels);
    private native boolean c_getShowLabesLabels(long pointer);
    public boolean getShowLabyrinthusLabels() { return c_getShowLabyrinthusLabels(pointer); }
    public void setShowLabyrinthusLabels(boolean showLabyrinthusLabels) { c_setShowLabyrinthusLabels(pointer, showLabyrinthusLabels); }
    private static native void c_setShowLabyrinthusLabels(long pointer, boolean showLabyrinthusLabels);
    private native boolean c_getShowLabyrinthusLabels(long pointer);
    public boolean getShowLacunaLabels() { return c_getShowLacunaLabels(pointer); }
    public void setShowLacunaLabels(boolean showLacunaLabels) { c_setShowLacunaLabels(pointer, showLacunaLabels); }
    private static native void c_setShowLacunaLabels(long pointer, boolean showLacunaLabels);
    private native boolean c_getShowLacunaLabels(long pointer);
    public boolean getShowLacusLabels() { return c_getShowLacusLabels(pointer); }
    public void setShowLacusLabels(boolean showLacusLabels) { c_setShowLacusLabels(pointer, showLacusLabels); }
    private static native void c_setShowLacusLabels(long pointer, boolean showLacusLabels);
    private native boolean c_getShowLacusLabels(long pointer);
    public boolean getShowLargeRingedLabels() { return c_getShowLargeRingedLabels(pointer); }
    public void setShowLargeRingedLabels(boolean showLargeRingedLabels) { c_setShowLargeRingedLabels(pointer, showLargeRingedLabels); }
    private static native void c_setShowLargeRingedLabels(long pointer, boolean showLargeRingedLabels);
    private native boolean c_getShowLargeRingedLabels(long pointer);
    public boolean getShowLobusLabels() { return c_getShowLobusLabels(pointer); }
    public void setShowLobusLabels(boolean showLobusLabels) { c_setShowLobusLabels(pointer, showLobusLabels); }
    private static native void c_setShowLobusLabels(long pointer, boolean showLobusLabels);
    private native boolean c_getShowLobusLabels(long pointer);
    public boolean getShowLingulaLabels() { return c_getShowLingulaLabels(pointer); }
    public void setShowLingulaLabels(boolean showLingulaLabels) { c_setShowLingulaLabels(pointer, showLingulaLabels); }
    private static native void c_setShowLingulaLabels(long pointer, boolean showLingulaLabels);
    private native boolean c_getShowLingulaLabels(long pointer);
    public boolean getShowMaculaLabels() { return c_getShowMaculaLabels(pointer); }
    public void setShowMaculaLabels(boolean showMaculaLabels) { c_setShowMaculaLabels(pointer, showMaculaLabels); }
    private static native void c_setShowMaculaLabels(long pointer, boolean showMaculaLabels);
    private native boolean c_getShowMaculaLabels(long pointer);
    public boolean getShowOceanusLabels() { return c_getShowOceanusLabels(pointer); }
    public void setShowOceanusLabels(boolean showOceanusLabels) { c_setShowOceanusLabels(pointer, showOceanusLabels); }
    private static native void c_setShowOceanusLabels(long pointer, boolean showOceanusLabels);
    private native boolean c_getShowOceanusLabels(long pointer);
    public boolean getShowPalusLabels() { return c_getShowPalusLabels(pointer); }
    public void setShowPalusLabels(boolean showPalusLabels) { c_setShowPalusLabels(pointer, showPalusLabels); }
    private static native void c_setShowPalusLabels(long pointer, boolean showPalusLabels);
    private native boolean c_getShowPalusLabels(long pointer);
    public boolean getShowPlumeLabels() { return c_getShowPlumeLabels(pointer); }
    public void setShowPlumeLabels(boolean showPlumeLabels) { c_setShowPlumeLabels(pointer, showPlumeLabels); }
    private static native void c_setShowPlumeLabels(long pointer, boolean showPlumeLabels);
    private native boolean c_getShowPlumeLabels(long pointer);
    public boolean getShowPromontoriumLabels() { return c_getShowPromontoriumLabels(pointer); }
    public void setShowPromontoriumLabels(boolean showPromontoriumLabels) { c_setShowPromontoriumLabels(pointer, showPromontoriumLabels); }
    private static native void c_setShowPromontoriumLabels(long pointer, boolean showPromontoriumLabels);
    private native boolean c_getShowPromontoriumLabels(long pointer);
    public boolean getShowSatelliteLabels() { return c_getShowSatelliteLabels(pointer); }
    public void setShowSatelliteLabels(boolean showSatelliteLabels) { c_setShowSatelliteLabels(pointer, showSatelliteLabels); }
    private static native void c_setShowSatelliteLabels(long pointer, boolean showSatelliteLabels);
    private native boolean c_getShowSatelliteLabels(long pointer);
    public boolean getShowScopulusLabels() { return c_getShowScopulusLabels(pointer); }
    public void setShowScopulusLabels(boolean showScopulusLabels) { c_setShowScopulusLabels(pointer, showScopulusLabels); }
    private static native void c_setShowScopulusLabels(long pointer, boolean showScopulusLabels);
    private native boolean c_getShowScopulusLabels(long pointer);
    public boolean getShowSerpensLabels() { return c_getShowSerpensLabels(pointer); }
    public void setShowSerpensLabels(boolean showSerpensLabels) { c_setShowSerpensLabels(pointer, showSerpensLabels); }
    private static native void c_setShowSerpensLabels(long pointer, boolean showSerpensLabels);
    private native boolean c_getShowSerpensLabels(long pointer);
    public boolean getShowSinusLabels() { return c_getShowSinusLabels(pointer); }
    public void setShowSinusLabels(boolean showSinusLabels) { c_setShowSinusLabels(pointer, showSinusLabels); }
    private static native void c_setShowSinusLabels(long pointer, boolean showSinusLabels);
    private native boolean c_getShowSinusLabels(long pointer);
    public boolean getShowSulcusLabels() { return c_getShowSulcusLabels(pointer); }
    public void setShowSulcusLabels(boolean showSulcusLabels) { c_setShowSulcusLabels(pointer, showSulcusLabels); }
    private static native void c_setShowSulcusLabels(long pointer, boolean showSulcusLabels);
    private native boolean c_getShowSulcusLabels(long pointer);
    public boolean getShowVastitasLabels() { return c_getShowVastitasLabels(pointer); }
    public void setShowVastitasLabels(boolean showVastitasLabels) { c_setShowVastitasLabels(pointer, showVastitasLabels); }
    private static native void c_setShowVastitasLabels(long pointer, boolean showVastitasLabels);
    private native boolean c_getShowVastitasLabels(long pointer);
    public boolean getShowVirgaLabels() { return c_getShowVirgaLabels(pointer); }
    public void setShowVirgaLabels(boolean showVirgaLabels) { c_setShowVirgaLabels(pointer, showVirgaLabels); }
    private static native void c_setShowVirgaLabels(long pointer, boolean showVirgaLabels);
    private native boolean c_getShowVirgaLabels(long pointer);
    public boolean getShowSaxumLabels() { return c_getShowSaxumLabels(pointer); }
    public void setShowSaxumLabels(boolean showSaxumLabels) { c_setShowSaxumLabels(pointer, showSaxumLabels); }
    private static native void c_setShowSaxumLabels(long pointer, boolean showSaxumLabels);
    private native boolean c_getShowSaxumLabels(long pointer);
    public boolean getShowCosmodromeLabels() { return c_getShowCosmodromeLabels(pointer); }
    public void setShowCosmodromeLabels(boolean showCosmodromeLabels) { c_setShowCosmodromeLabels(pointer, showCosmodromeLabels); }
    private static native void c_setShowCosmodromeLabels(long pointer, boolean showCosmodromeLabels);
    private native boolean c_getShowCosmodromeLabels(long pointer);
    public boolean getShowRingLabels() { return c_getShowRingLabels(pointer); }
    public void setShowRingLabels(boolean showRingLabels) { c_setShowRingLabels(pointer, showRingLabels); }
    private static native void c_setShowRingLabels(long pointer, boolean showRingLabels);
    private native boolean c_getShowRingLabels(long pointer);
    public boolean getShowOtherLabels() { return c_getShowOtherLabels(pointer); }
    public void setShowOtherLabels(boolean showOtherLabels) { c_setShowOtherLabels(pointer, showOtherLabels); }
    private static native void c_setShowOtherLabels(long pointer, boolean showOtherLabels);
    private native boolean c_getShowOtherLabels(long pointer);

    public void setResolution(int resolution) { c_setResolution(pointer, resolution); }
    public int getResolution() { return c_getResolution(pointer); }
    private static native void c_setResolution(long pointer, int resolution);
    private static native int c_getResolution(long pointer);
    public void setAtmosphereSegmentCount(int count) { c_setAtmosphereSegmentCount(pointer, count); }
    public int getAtmosphereSegmentCount() { return c_getAtmosphereSegmentCount(pointer); }
    private static native void c_setAtmosphereSegmentCount(long pointer, int count);
    private static native int c_getAtmosphereSegmentCount(long pointer);
    public void setCloudSegmentCount(int count) { c_setCloudSegmentCount(pointer, count); }
    public int getCloudSegmentCount() { return c_getCloudSegmentCount(pointer); }
    private static native void c_setCloudSegmentCount(long pointer, int count);
    private static native int c_getCloudSegmentCount(long pointer);
    public void setStarStyle(int starStyle) { c_setStarStyle(pointer, starStyle);}
    public int getStarStyle() { return c_getStarStyle(pointer); }
    private static native void c_setStarStyle(long pointer, int starStyle);
    private static native int c_getStarStyle(long pointer);

    public void setStarPointRadius(double starPointRadius) { c_setStarPointRadius(pointer, (float)starPointRadius); }
    public double getStarPointRadius() { return c_getStarPointRadius(pointer); }
    private static native void c_setStarPointRadius(long pointer, float starPointRadius);
    private static native float c_getStarPointRadius(long pointer);

    public void setStarOptimization(double starOptimization) { c_setStarOptimization(pointer, (float)starOptimization); }
    public double getStarOptimization() { return c_getStarOptimization(pointer); }
    private static native void c_setStarOptimization(long pointer, float starOptimization);
    private static native float c_getStarOptimization(long pointer);

    public void setStarMaxIrradiance(double starMaxIrradiance) { c_setStarMaxIrradiance(pointer, (float)starMaxIrradiance); }
    public double getStarMaxIrradiance() { return c_getStarMaxIrradiance(pointer); }
    private static native void c_setStarMaxIrradiance(long pointer, float starMaxIrradiance);
    private static native float c_getStarMaxIrradiance(long pointer);

    public void setStarExposure(double starExposure) { c_setStarExposure(pointer, (float)starExposure); }
    public double getStarExposure() { return c_getStarExposure(pointer); }
    private static native void c_setStarExposure(long pointer, float starExposure);
    private static native float c_getStarExposure(long pointer);

    public void setExposureMode(int mode) { c_setExposureMode(pointer, mode); }
    public int getExposureMode() { return c_getExposureMode(pointer); }
    private static native void c_setExposureMode(long pointer, int mode);
    private static native int c_getExposureMode(long pointer);

    public void setBloomStrength(double strength) { c_setBloomStrength(pointer, (float)strength); }
    public double getBloomStrength() { return c_getBloomStrength(pointer); }
    private static native void c_setBloomStrength(long pointer, float strength);
    private static native float c_getBloomStrength(long pointer);

    public void setCameraExposureEV(double ev) { c_setCameraExposureEV(pointer, (float)ev); }
    public double getCameraExposureEV() { return c_getCameraExposureEV(pointer); }
    private static native void c_setCameraExposureEV(long pointer, float ev);
    private static native float c_getCameraExposureEV(long pointer);

    public void setAutoExposureCompensation(double ev) { c_setAutoExposureCompensation(pointer, (float)ev); }
    public double getAutoExposureCompensation() { return c_getAutoExposureCompensation(pointer); }
    private static native void c_setAutoExposureCompensation(long pointer, float ev);
    private static native float c_getAutoExposureCompensation(long pointer);

    public void setAutoExposureMeteringRate(int hz) { c_setAutoExposureMeteringRate(pointer, hz); }
    public int getAutoExposureMeteringRate() { return c_getAutoExposureMeteringRate(pointer); }
    private static native void c_setAutoExposureMeteringRate(long pointer, int hz);
    private static native int c_getAutoExposureMeteringRate(long pointer);

    public void setToneMapping(int toneMapping) { c_setToneMapping(pointer, toneMapping); }
    public int getToneMapping() { return c_getToneMapping(pointer); }
    private static native void c_setToneMapping(long pointer, int toneMapping);
    private static native int c_getToneMapping(long pointer);

    /**
     * Call on the core thread after renderer initialization. Applied on the next draw;
     * enabled requests 4 samples, disabled requests 1, subject to hardware limits.
     */
    public void setSceneMSAA(boolean enabled) { c_setSceneMSAA(pointer, enabled); }
    public boolean getSceneMSAA() { return c_getSceneMSAA(pointer); }
    private static native void c_setSceneMSAA(long pointer, boolean enabled);
    private static native boolean c_getSceneMSAA(long pointer);

    public void setExposure(double exposure) { c_setExposure(pointer, (float)exposure); }
    public double getExposure() { return c_getExposure(pointer); }
    private static native void c_setExposure(long pointer, float exposure);
    private static native float c_getExposure(long pointer);

    public void setStarDimClipFactor(double starDimClipFactor) { c_setStarDimClipFactor(pointer, (float)starDimClipFactor); }
    public double getStarDimClipFactor() { return c_getStarDimClipFactor(pointer); }
    private static native void c_setStarDimClipFactor(long pointer, float starDimClipFactor);
    private static native float c_getStarDimClipFactor(long pointer);

    public void setStarColors(int starColors) { c_setStarColors(pointer, starColors);}
    public int getStarColors() { return c_getStarColors(pointer); }
    private static native void c_setStarColors(long pointer, int starColors);
    private static native int c_getStarColors(long pointer);

    public void setTintSaturation(double tintSaturation) { c_setTintSaturation(pointer, (float)tintSaturation);}
    public double getTintSaturation() { return c_getTintSaturation(pointer); }
    private static native void c_setTintSaturation(long pointer, float tintSaturation);
    private static native float c_getTintSaturation(long pointer);
    public void setHudDetail(int hudDetail) { c_setHudDetail(pointer, hudDetail); }
    public int getHudDetail() { return c_getHudDetail(pointer); }
    private static native void c_setHudDetail(long pointer, int hudDetail);
    private static native int c_getHudDetail(long pointer);
    public void setMeasurementSystem(int measurementSystem) { c_setMeasurementSystem(pointer, measurementSystem); }
    public int getMeasurementSystem() { return c_getMeasurementSystem(pointer); }
    private static native void c_setMeasurementSystem(long pointer, int measurementSystem);
    private static native int c_getMeasurementSystem(long pointer);
    public void setTemperatureScale(int temperatureScale) { c_setTemperatureScale(pointer, temperatureScale); }
    public int getTemperatureScale() { return c_getTemperatureScale(pointer); }
    private static native void c_setTemperatureScale(long pointer, int temperatureScale);
    private static native int c_getTemperatureScale(long pointer);

    public void setScriptSystemAccessPolicy(int scriptSystemAccessPolicy) { c_setScriptSystemAccessPolicy(pointer, scriptSystemAccessPolicy); }
    public int getScriptSystemAccessPolicy() { return c_getScriptSystemAccessPolicy(pointer); }
    private static native void c_setScriptSystemAccessPolicy(long pointer, int scriptSystemAccessPolicy);
    private static native int c_getScriptSystemAccessPolicy(long pointer);

    public void setScriptRunMode(int scriptRunMode) { c_setScriptRunMode(pointer, scriptRunMode); }
    public int getScriptRunMode() { return c_getScriptRunMode(pointer); }
    private static native void c_setScriptRunMode(long pointer, int scriptRunMode);
    private static native int c_getScriptRunMode(long pointer);

    public void setLayoutDirection(int layoutDirection) { c_setLayoutDirection(pointer, layoutDirection); }
    public int getLayoutDirection() { return c_getLayoutDirection(pointer); }

    private static native int c_getLayoutDirection(long ptr);
    private static native void c_setLayoutDirection(long ptr, int layoutDirection);

    public void setTimeZone(int timeZone) { c_setTimeZone(pointer, timeZone); }
    public int getTimeZone() { return c_getTimeZone(pointer); }
    private static native void c_setTimeZone(long pointer, int TimeZone);
    private static native int c_getTimeZone(long pointer);
    public void setDateFormat(int dateFormat) { c_setDateFormat(pointer, dateFormat); }
    public int getDateFormat() { return c_getDateFormat(pointer); }
    private static native void c_setDateFormat(long pointer, int DateFormat);
    private static native int c_getDateFormat(long pointer);

    public void setAmbientLightLevel(double ambientLightLevel) { c_setAmbientLightLevel(pointer, ambientLightLevel); }
    public double getAmbientLightLevel() { return c_getAmbientLightLevel(pointer); }
    private static native void c_setAmbientLightLevel(long pointer, double ambientLightLevel);
    private static native double c_getAmbientLightLevel(long pointer);

    public void setFaintestVisible(double faintestVisible) { c_setFaintestVisible(pointer, faintestVisible); }
    public double getFaintestVisible() { return c_getFaintestVisible(pointer); }
    private static native void c_setFaintestVisible(long pointer, double faintestVisible);
    private static native double c_getFaintestVisible(long pointer);

    public void setGalaxyBrightness(double galaxyBrightness) { c_setGalaxyBrightness(pointer, galaxyBrightness); }
    public double getGalaxyBrightness() { return c_getGalaxyBrightness(pointer); }
    private static native void c_setGalaxyBrightness(long pointer, double galaxyBrightness);
    private static native double c_getGalaxyBrightness(long pointer);

    public void setMinimumFeatureSize(double minimumFeatureSize) { c_setMinimumFeatureSize(pointer, minimumFeatureSize); }
    public double getMinimumFeatureSize() { return c_getMinimumFeatureSize(pointer); }
    private static native void c_setMinimumFeatureSize(long pointer, double minimumFeatureSize);
    private static native double c_getMinimumFeatureSize(long pointer);

    public boolean getShowBodyAxes() { return c_getReferenceMarkEnabled(pointer, "body axes"); }
    public void setShowBodyAxes(boolean value) { c_toggleReferenceMarkEnabled(pointer, "body axes"); }

    public boolean getShowFrameAxes() { return c_getReferenceMarkEnabled(pointer, "frame axes"); }
    public void setShowFrameAxes(boolean value) { c_toggleReferenceMarkEnabled(pointer, "frame axes"); }

    public boolean getShowSunDirection() { return c_getReferenceMarkEnabled(pointer, "sun direction"); }
    public void setShowSunDirection(boolean value) { c_toggleReferenceMarkEnabled(pointer, "sun direction"); }

    public boolean getShowVelocityVector() { return c_getReferenceMarkEnabled(pointer, "velocity vector"); }
    public void setShowVelocityVector(boolean value) { c_toggleReferenceMarkEnabled(pointer, "velocity vector"); }

    public boolean getShowPlanetographicGrid() { return c_getReferenceMarkEnabled(pointer, "planetographic grid"); }
    public void setShowPlanetographicGrid(boolean value) { c_toggleReferenceMarkEnabled(pointer, "planetographic grid"); }

    public boolean getShowTerminator() { return c_getReferenceMarkEnabled(pointer, "terminator"); }
    public void setShowTerminator(boolean value) { c_toggleReferenceMarkEnabled(pointer, "terminator"); }

    public boolean getReferenceMarkEnabled(String referenceMark, Selection selection) {
        return c_getReferenceMarkEnabledForSelection(pointer, referenceMark, selection);
    }

    public void toggleReferenceMark(String referenceMark, Selection selection) {
        c_toggleReferenceMarkForSelection(pointer, referenceMark, selection);
    }

    private static native boolean c_getReferenceMarkEnabled(long ptr, String str);
    private static native void c_toggleReferenceMarkEnabled(long ptr, String str);
    private static native boolean c_getReferenceMarkEnabledForSelection(long ptr, String str, Selection selection);
    private static native void c_toggleReferenceMarkForSelection(long ptr, String str, Selection selection);

    public boolean getEnableRayBasedDragging() { return c_getEnableRayBasedDragging(pointer); }
    public void setEnableRayBasedDragging(boolean value) { c_setEnableRayBasedDragging(pointer, value); }
    private static native void c_setEnableRayBasedDragging(long pointer, boolean value);
    private native boolean c_getEnableRayBasedDragging(long pointer);

    public boolean getEnableInteractionInertia() { return c_getEnableInteractionInertia(pointer); }
    public void setEnableInteractionInertia(boolean value) { c_setEnableInteractionInertia(pointer, value); }
    private static native void c_setEnableInteractionInertia(long pointer, boolean value);
    private native boolean c_getEnableInteractionInertia(long pointer);

    public boolean getEnableFocusZooming() { return c_getEnableFocusZooming(pointer); }
    public void setEnableFocusZooming(boolean value) { c_setEnableFocusZooming(pointer, value); }
    private static native void c_setEnableFocusZooming(long pointer, boolean value);
    private native boolean c_getEnableFocusZooming(long pointer);

    public boolean getEnableReverseWheel() { return c_getEnableReverseWheel(pointer); }
    public void setEnableReverseWheel(boolean value) { c_setEnableReverseWheel(pointer, value); }
    private static native void c_setEnableReverseWheel(long pointer, boolean value);
    private native boolean c_getEnableReverseWheel(long pointer);

    public boolean getEnableAlignCameraToSurfaceOnLand() { return c_getEnableAlignCameraToSurfaceOnLand(pointer); }
    public void setEnableAlignCameraToSurfaceOnLand(boolean value) { c_setEnableAlignCameraToSurfaceOnLand(pointer, value); }
    private static native void c_setEnableAlignCameraToSurfaceOnLand(long pointer, boolean value);
    private native boolean c_getEnableAlignCameraToSurfaceOnLand(long pointer);

    public void setHudMessagesEnabled(boolean value) {
        c_setHudMessagesEnabled(pointer, value);
    }

    public void setHudOverlayImageEnabled(boolean value) {
        c_setHudOverlayImageEnabled(pointer, value);
    }

    private static native void c_setHudMessagesEnabled(long pointer, boolean value);
    private static native void c_setHudOverlayImageEnabled(long pointer, boolean value);

    public void enableSelectionPointer() {
        c_enableSelectionPointer(pointer);
    }

    public void disableSelectionPointer() {
        c_disableSelectionPointer(pointer);
    }

    private static native void c_enableSelectionPointer(long pointer);
    private static native void c_disableSelectionPointer(long pointer);

    // State query methods for XR running view
    public double getTimeScale() { return c_getTimeScale(pointer); }
    public void setTimeScale(double timeScale) { c_setTimeScale(pointer, timeScale); }
    public boolean isPaused() { return c_isPaused(pointer); }
    public @NonNull String getMessageText() { return c_getMessageText(pointer); }
    public boolean isLightTravelDelayEnabled() { return c_isLightTravelDelayEnabled(pointer); }
    public @NonNull AppState getState() { return c_getState(pointer); }

    private static native double c_getTimeScale(long pointer);
    private static native void c_setTimeScale(long pointer, double timeScale);
    private static native boolean c_isPaused(long pointer);
    private static native String c_getMessageText(long pointer);
    private static native boolean c_isLightTravelDelayEnabled(long pointer);
    private static native AppState c_getState(long pointer);
}
