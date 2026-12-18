// CelestiaInteraction.kt
//
// Copyright (C) 2025, Celestia Development Team
//
// This program is free software; you can redistribute it and/or
// modify it under the terms of the GNU General Public License
// as published by the Free Software Foundation; either version 2
// of the License, or (at your option) any later version.

package space.celestia.mobilecelestia.celestia

import android.annotation.SuppressLint
import android.animation.ValueAnimator
import android.content.Context
import android.graphics.PointF
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.text.method.MetaKeyKeyListener
import android.util.Log
import android.view.GestureDetector
import android.view.InputDevice
import android.view.KeyCharacterMap
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.ScaleGestureDetector
import android.view.View
import android.view.ViewConfiguration
import androidx.annotation.RequiresApi
import space.celestia.celestia.AppCore
import space.celestia.celestia.Renderer
import space.celestia.celestiaui.control.viewmodel.JoystickHandler
import space.celestia.celestiaui.utils.PreferenceManager
import space.celestia.mobilecelestia.common.EdgeInsets
import java.lang.ref.WeakReference
import java.util.concurrent.Executor
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.min
import kotlin.math.sin

class CelestiaInteraction(context: Context, private val appCore: AppCore, private val renderer: Renderer, private val executor: Executor, interactionMode: InteractionMode, appSettings: PreferenceManager, private val canAcceptKeyEvents: () -> Boolean, private val showMenu: () -> Unit): View.OnTouchListener, View.OnKeyListener, View.OnGenericMotionListener, ScaleGestureDetector.OnScaleGestureListener, GestureDetector.OnGestureListener, View.OnHoverListener {
    enum class InteractionMode {
        Object, Camera;

        val button: Int
            get() = when (this) {
                Camera -> AppCore.MOUSE_BUTTON_LEFT
                Object -> AppCore.MOUSE_BUTTON_RIGHT
            }

        val next: InteractionMode
            get() = when (this) {
                Camera -> Object
                Object -> Camera
            }

        companion object {
            fun fromButton(button: Int): InteractionMode {
                return when (button) {
                    AppCore.MOUSE_BUTTON_LEFT -> Camera
                    AppCore.MOUSE_BUTTON_RIGHT -> Object
                    else -> Object
                }
            }
        }
    }

    enum class ZoomMode {
        In, Out;

        val distance: Float
            get() = when (this) {
                In -> -1.5f
                Out -> 1.5f
            }
    }

    private val scaleGestureDetector = ScaleGestureDetector(context, this)
    private val gestureDetector = GestureDetector(context, this)
    private val contentResolver = context.contentResolver
    private var metaState: Long = 0
    private val joystickHandler = JoystickHandler(appCore, executor, appSettings).apply {
        val weakSelf = WeakReference(this@CelestiaInteraction)
        showMenu = {
            weakSelf.get()?.showMenu?.invoke()
        }
    }

    var pointerCaptureListener: Any? = null

    var isReady = false
    var zoomMode: ZoomMode? = null

    // Scale ratios for dual-surface rendering
    private val scaleX: Float
        get() = renderer.inputScaleX
    private val scaleY: Float
        get() = renderer.inputScaleY

    private val isContextMenuEnabled = appSettings[PreferenceManager.PredefinedKey.ContextMenu] != "false"
    private val isTwoFingerPanAndRotationEnabled = appSettings[PreferenceManager.PredefinedKey.TwoFingerPanAndRotation] != "false"

    private var internalInteractionMode = interactionMode

    private class InputPoint(val view: PointF, val render: PointF)

    private fun inputPoint(event: MotionEvent, captured: Boolean = false): InputPoint {
        if (captured) return capturedPoint ?: InputPoint(PointF(), PointF())
        val view = PointF(event.x, event.y)
        return InputPoint(view, view.scaleByRatio(scaleX, scaleY))
    }

    private var lastPoint: InputPoint? = null
    private val isScrolling: Boolean
        get() = lastPoint != null
    private var canScroll = true
    private var startedInSystemGestureInset = false
    var gestureInsets = EdgeInsets()
    private val touchViewLocation = IntArray(2)
    private var isScaling = false
    private var isTransforming = false
    private var canScaleTransform = false
    private val touchSlop = ViewConfiguration.get(context).scaledTouchSlop.toFloat()
    private val rotationSlop = Math.toRadians(3.0).toFloat()
    private var transformPointers: TransformPointers? = null
    private var pendingRotation = 0f
    private var pendingPan = PointF()
    private var isRotating = false
    private var isPanning = false

    private data class TransformPointers(
        val firstId: Int,
        val secondId: Int,
        val first: PointF,
        val second: PointF,
    ) {
        val focus = PointF((first.x + second.x) / 2, (first.y + second.y) / 2)
        val span = hypot(second.x - first.x, second.y - first.y)
        val angle = atan2(second.y - first.y, second.x - first.x)
    }

    private var currentPressedMouseButton = 0
    private var currentPressedMouseModifiers = 0
    private var scrollingMouseButton = AppCore.MOUSE_BUTTON_LEFT
    private var isLuaTouchActive = false
    private var ignoreCurrentLuaTouchStream = false
    private val luaTouchPointerCoords = HashMap<Int, PointF>()
    private var capturedPoint: InputPoint? = null
    private var lastMousePoint: PointF? = null
    private var isHoveredOn = false

    init {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val weakSelf = WeakReference(this)
            pointerCaptureListener = PointerCaptureListener(
                handleMouseButtonPress = { view, event ->
                    weakSelf.get()?.handleMouseButtonPress(view, event, true)
                },
                handleMouseButtonRelease = { view, event ->
                    weakSelf.get()?.handleMouseButtonRelease(view, event, true)
                },
                handleMouseButtonMove = { _, event ->
                    val self = weakSelf.get() ?: return@PointerCaptureListener
                    if (self.currentPressedMouseButton != 0) {
                        val point = PointF(event.x, event.y).scaleByRatio(self.scaleX, self.scaleY)
                        val current = self.currentPressedMouseButton
                        val modifier = event.keyModifier()
                        val timestamp = event.eventTime / 1000.0
                        self.executor.execute {
                            // Pointer captured do not pass the TOUCH modifier
                            self.appCore.interactionUpdate(AppCore.INTERACTION_UPDATE, timestamp)
                            self.appCore.mouseMove(current, point, modifier)
                        }
                    }
                },
                handleMouseCancel = { weakSelf.get()?.cancelInteraction(cancelLuaTouches = false) }
            )
        }
    }

    fun setInteractionMode(interactionMode: InteractionMode) {
        cancelInteraction()
        internalInteractionMode = interactionMode
    }

    fun cancelInteraction(cancelLuaTouches: Boolean = true, cancelMouse: Boolean = true) {
        stopScrolling()
        val button = if (cancelMouse) currentPressedMouseButton else 0
        val modifiers = if (cancelMouse) currentPressedMouseModifiers else 0
        val point = capturedPoint?.render ?: lastMousePoint?.scaleByRatio(scaleX, scaleY) ?: PointF()
        val now = SystemClock.uptimeMillis()
        val cancellation = MotionEvent.obtain(now, now, MotionEvent.ACTION_CANCEL, 0f, 0f, 0)
        try {
            scaleGestureDetector.onTouchEvent(cancellation)
            gestureDetector.onTouchEvent(cancellation)
        } finally {
            cancellation.recycle()
        }
        lastPoint = null
        if (cancelMouse) {
            currentPressedMouseButton = 0
            currentPressedMouseModifiers = 0
            lastMousePoint = null
            capturedPoint = null
        }
        isScaling = false
        isTransforming = false
        canScroll = false
        canScaleTransform = false
        resetTransformPointers(null)
        val activeLuaPointers = if (cancelLuaTouches && isLuaTouchActive) luaTouchPointerCoords.toMap() else emptyMap()
        if (cancelLuaTouches) {
            if (isLuaTouchActive) {
                ignoreCurrentLuaTouchStream = true
            }
            luaTouchPointerCoords.clear()
            isLuaTouchActive = false
        }
        val cancelInertia = cancelMouse || currentPressedMouseButton == 0
        executor.execute {
            for ((id, coords) in activeLuaPointers) {
                appCore.touchUp(id, coords, true)
            }
            if (button != 0)
                appCore.mouseButtonCancel(button, point, modifiers)
            if (cancelInertia)
                appCore.interactionUpdate(AppCore.INTERACTION_CANCEL, 0.0)
        }
    }

    // Called on the render queue, using the same uptime clock as MotionEvent.eventTime.
    private fun endInteraction(releaseTime: Long) {
        val phase = if (inertiaBeginPhase() == AppCore.INTERACTION_BEGIN)
            AppCore.INTERACTION_END else AppCore.INTERACTION_CANCEL
        val inputAge = (SystemClock.uptimeMillis() - releaseTime) / 1000.0
        appCore.interactionUpdate(phase, releaseTime / 1000.0, inputAge)
    }

    private fun inertiaBeginPhase() =
        if (if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) ValueAnimator.areAnimatorsEnabled()
            else Settings.Global.getFloat(contentResolver, Settings.Global.ANIMATOR_DURATION_SCALE, 1f) > 0f)
            AppCore.INTERACTION_BEGIN else AppCore.INTERACTION_CANCEL

    fun cancelPointerCapture() {
        if (currentPressedMouseButton != 0)
            cancelInteraction(cancelLuaTouches = false)
    }

    fun callZoom() {
        val mode = zoomMode ?: return
        callZoom(mode.distance)
    }

    private fun callZoom(deltaY: Float) {
        val isCameraMode = internalInteractionMode == InteractionMode.Camera
        executor.execute {
            if (isCameraMode) {
                appCore.mouseMove(AppCore.MOUSE_BUTTON_LEFT, PointF(0.0F, deltaY), AppCore.SHIFT_KEY)
            } else {
                appCore.mouseWheel(if (appCore.enableReverseWheel) -deltaY else deltaY, 0)
            }
        }
    }

    override fun onHover(v: View?, event: MotionEvent?): Boolean {
        if (v == null || event == null) return false
        if (event.actionMasked == MotionEvent.ACTION_HOVER_MOVE || event.actionMasked == MotionEvent.ACTION_HOVER_ENTER) {
            isHoveredOn = true
        } else if (event.actionMasked == MotionEvent.ACTION_HOVER_EXIT) {
            isHoveredOn = false
        }
        return true
    }

    // For BUTTON_RELEASE event
    private fun isButtonReleased(event: MotionEvent): Boolean {
        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_POINTER_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            return when (currentPressedMouseButton) {
                AppCore.MOUSE_BUTTON_LEFT -> {
                    !event.isButtonPressed(MotionEvent.BUTTON_PRIMARY)
                }
                AppCore.MOUSE_BUTTON_RIGHT -> {
                    !event.isButtonPressed(MotionEvent.BUTTON_SECONDARY)
                }
                AppCore.MOUSE_BUTTON_MIDDLE -> {
                    !event.isButtonPressed(MotionEvent.BUTTON_TERTIARY)
                }
                else -> { false }
            }
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && event.actionMasked == MotionEvent.ACTION_BUTTON_RELEASE) {
            return when (currentPressedMouseButton) {
                AppCore.MOUSE_BUTTON_LEFT -> {
                    event.actionButton == MotionEvent.BUTTON_PRIMARY
                }
                AppCore.MOUSE_BUTTON_RIGHT -> {
                    event.actionButton == MotionEvent.BUTTON_SECONDARY
                }
                AppCore.MOUSE_BUTTON_MIDDLE -> {
                    event.actionButton == MotionEvent.BUTTON_TERTIARY
                }
                else -> { false }
            }
        }
        return false
    }

    private fun pressedButton(event: MotionEvent): Int {
        if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            if (event.isButtonPressed(MotionEvent.BUTTON_PRIMARY)) {
                return AppCore.MOUSE_BUTTON_LEFT
            } else if (event.isButtonPressed(MotionEvent.BUTTON_SECONDARY)) {
                return AppCore.MOUSE_BUTTON_RIGHT
            } else if (event.isButtonPressed(MotionEvent.BUTTON_TERTIARY)) {
                return AppCore.MOUSE_BUTTON_MIDDLE
            }
            return 0
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS) {
            return when (event.actionButton) {
                MotionEvent.BUTTON_PRIMARY -> {
                    AppCore.MOUSE_BUTTON_LEFT
                }
                MotionEvent.BUTTON_SECONDARY -> {
                    AppCore.MOUSE_BUTTON_RIGHT
                }
                MotionEvent.BUTTON_TERTIARY -> {
                    AppCore.MOUSE_BUTTON_MIDDLE
                }
                else -> { 0 }
            }
        }
        return 0
    }

    @RequiresApi(Build.VERSION_CODES.O)
    class PointerCaptureListener(private val handleMouseButtonPress: (view: View, event: MotionEvent) -> Unit, private val handleMouseButtonRelease: (view: View, event: MotionEvent) -> Unit, private val handleMouseButtonMove: (view: View, event: MotionEvent) -> Unit, private val handleMouseCancel: () -> Unit): View.OnCapturedPointerListener {
        override fun onCapturedPointer(view: View?, event: MotionEvent?): Boolean {
            val e = event ?: return true
            val v = view ?: return true
            when (event.actionMasked) {
                MotionEvent.ACTION_CANCEL -> handleMouseCancel()
                MotionEvent.ACTION_BUTTON_PRESS -> {
                    handleMouseButtonPress(v, e)
                    return true
                }
                MotionEvent.ACTION_BUTTON_RELEASE -> {
                    handleMouseButtonRelease(v, e)
                    return true
                }
                MotionEvent.ACTION_MOVE -> {
                    handleMouseButtonMove(v, e)
                }
            }
            return true
        }
    }

    private fun handleMouseButtonPress(view: View, event: MotionEvent, captured: Boolean): Boolean {
        val newButton = pressedButton(event)
        if (newButton != 0 && newButton != currentPressedMouseButton) {
            if (isScrolling) stopScrolling()
            val modifier = event.keyModifier()
            val current = currentPressedMouseButton
            val previousModifiers = currentPressedMouseModifiers
            val timestamp = event.eventTime / 1000.0
            val beginPhase = inertiaBeginPhase()
            currentPressedMouseButton = newButton
            currentPressedMouseModifiers = modifier
            val point = inputPoint(event, captured)
            executor.execute {
                if (current != 0) {
                    appCore.mouseButtonCancel(current, point.render, previousModifiers)
                }
                appCore.mouseButtonDown(newButton, point.render, modifier)
                appCore.interactionUpdate(beginPhase, timestamp)
            }
            lastMousePoint = PointF(event.x, event.y)
            if (!captured && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS) {
                this.capturedPoint = point
                view.requestPointerCapture()
            }
            return true
        }
        return false
    }

    private fun handleMouseButtonRelease(view: View, event: MotionEvent, captured: Boolean): Boolean {
        if (isButtonReleased(event)) {
            val modifier = event.keyModifier()
            val current = currentPressedMouseButton
            currentPressedMouseButton = 0
            currentPressedMouseModifiers = 0
            val releaseTime = event.eventTime
            val cancelled = event.actionMasked == MotionEvent.ACTION_CANCEL
            val point = inputPoint(event, captured)
            executor.execute {
                if (cancelled) {
                    appCore.mouseButtonCancel(current, point.render, modifier)
                } else {
                    appCore.mouseButtonUp(current, point.render, modifier, point.view)
                    endInteraction(releaseTime)
                }
            }
            lastMousePoint = null
            if (captured && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && event.actionMasked == MotionEvent.ACTION_BUTTON_RELEASE) {
                capturedPoint = null
                view.releasePointerCapture()
            }
            return true
        }
        return false
    }

    override fun onGenericMotion(v: View?, event: MotionEvent?): Boolean {
        if (event == null || v == null) { return true }
        if (!isReady) { return true }

        if (event.source and InputDevice.SOURCE_JOYSTICK == InputDevice.SOURCE_JOYSTICK
            && event.device != null
            && event.actionMasked == MotionEvent.ACTION_MOVE) {
            if (!canAcceptKeyEvents()) return false

            return joystickHandler.onGenericMotion(event)
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O && (event.source and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE) {
            if (isHoveredOn && event.actionMasked == MotionEvent.ACTION_SCROLL) {
                val y = event.getAxisValue(MotionEvent.AXIS_VSCROLL) * renderer.mainSurfaceScale
                val modifier = event.keyModifier()
                if (isScrolling || currentPressedMouseButton != 0) cancelInteraction(cancelLuaTouches = false)
                executor.execute {
                    appCore.mouseWheel(-y, modifier)
                }
                return true
            }/* else if (event.actionMasked == MotionEvent.ACTION_BUTTON_PRESS) {
                handleMouseButtonPress(v, event, false)
                return true
            } else if (event.actionMasked == MotionEvent.ACTION_BUTTON_RELEASE) {
                handleMouseButtonRelease(v, event, false)
                return true
            }*/
        }
        return false
    }

    private fun handleLuaTouchEvent(event: MotionEvent): Boolean {
        val action = event.actionMasked
        val sx = scaleX
        val sy = scaleY
        if (ignoreCurrentLuaTouchStream) {
            if (action == MotionEvent.ACTION_DOWN) {
                ignoreCurrentLuaTouchStream = false
            } else {
                if (action == MotionEvent.ACTION_UP || action == MotionEvent.ACTION_CANCEL) {
                    ignoreCurrentLuaTouchStream = false
                }
                return true
            }
        }
        if (!isLuaTouchActive) {
            if (action != MotionEvent.ACTION_DOWN) return false
            val point = PointF(event.x, event.y).scaleByRatio(sx, sy)
            if (!appCore.hasLuaTouchRegionAt(point)) return false
            cancelInteraction(cancelLuaTouches = false, cancelMouse = false)
            isLuaTouchActive = true
            val id = event.getPointerId(0)
            luaTouchPointerCoords[id] = point
            executor.execute {
                appCore.touchDown(id, point)
            }
            return true
        }

        when (action) {
            MotionEvent.ACTION_DOWN -> {
                val point = PointF(event.x, event.y).scaleByRatio(sx, sy)
                val stalePointers = luaTouchPointerCoords.toMap()
                luaTouchPointerCoords.clear()
                isLuaTouchActive = false
                executor.execute {
                    for ((oldId, oldPoint) in stalePointers) {
                        appCore.touchUp(oldId, oldPoint, true)
                    }
                }
                if (!appCore.hasLuaTouchRegionAt(point)) return false
                cancelInteraction(cancelLuaTouches = false, cancelMouse = false)
                isLuaTouchActive = true
                val id = event.getPointerId(0)
                luaTouchPointerCoords[id] = point
                executor.execute {
                    appCore.touchDown(id, point)
                }
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                val idx = event.actionIndex
                val id = event.getPointerId(idx)
                val point = PointF(event.getX(idx), event.getY(idx)).scaleByRatio(sx, sy)
                luaTouchPointerCoords[id] = point
                executor.execute { appCore.touchDown(id, point) }
            }
            MotionEvent.ACTION_MOVE -> {
                for (i in 0 until event.pointerCount) {
                    val id = event.getPointerId(i)
                    if (luaTouchPointerCoords.containsKey(id)) {
                        val point = PointF(event.getX(i), event.getY(i)).scaleByRatio(sx, sy)
                        luaTouchPointerCoords[id] = point
                        executor.execute { appCore.touchMove(id, point) }
                    }
                }
            }
            MotionEvent.ACTION_POINTER_UP, MotionEvent.ACTION_UP -> {
                val idx = event.actionIndex
                val id = event.getPointerId(idx)
                val point = PointF(event.getX(idx), event.getY(idx)).scaleByRatio(sx, sy)
                val pointerCancelled = Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
                    (event.flags and MotionEvent.FLAG_CANCELED) != 0
                if (luaTouchPointerCoords.remove(id) != null) {
                    executor.execute { appCore.touchUp(id, point, pointerCancelled) }
                }
                if (action == MotionEvent.ACTION_UP || luaTouchPointerCoords.isEmpty()) {
                    val remaining = luaTouchPointerCoords.toMap()
                    luaTouchPointerCoords.clear()
                    isLuaTouchActive = false
                    if (remaining.isNotEmpty()) {
                        executor.execute {
                            for ((remainingId, remainingPoint) in remaining) {
                                appCore.touchUp(remainingId, remainingPoint, true)
                            }
                        }
                    }
                }
            }
            MotionEvent.ACTION_CANCEL -> {
                for (i in 0 until event.pointerCount) {
                    val id = event.getPointerId(i)
                    if (luaTouchPointerCoords.remove(id) != null) {
                        val point = PointF(event.getX(i), event.getY(i)).scaleByRatio(sx, sy)
                        executor.execute { appCore.touchUp(id, point, true) }
                    }
                }
                val remaining = luaTouchPointerCoords.toMap()
                luaTouchPointerCoords.clear()
                isLuaTouchActive = false
                if (remaining.isNotEmpty()) {
                    executor.execute {
                        for ((remainingId, remainingPoint) in remaining) {
                            appCore.touchUp(remainingId, remainingPoint, true)
                        }
                    }
                }
            }
        }
        return true
    }

    @SuppressLint("ClickableViewAccessibility")
    override fun onTouch(v: View?, event: MotionEvent?): Boolean {
        if (event == null || v == null) { return true }
        if (!isReady) { return true }

        val isMouse = (event.source and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE
        if (!isMouse && (isLuaTouchActive || ignoreCurrentLuaTouchStream || event.actionMasked == MotionEvent.ACTION_DOWN)) {
            if (handleLuaTouchEvent(event)) {
                return true
            }
        }

        if (event.actionMasked == MotionEvent.ACTION_CANCEL) {
            cancelInteraction(cancelLuaTouches = !isMouse)
            return true
        }
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            cancelInteraction(cancelLuaTouches = !isMouse)
        } else if (event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
            executor.execute { appCore.interactionUpdate(AppCore.INTERACTION_CANCEL, 0.0) }
        }

        if ((event.source and InputDevice.SOURCE_MOUSE) == InputDevice.SOURCE_MOUSE) {
            // Try to handle mouse logic but falls through if not handled
            var handled = false
            if (event.actionMasked == MotionEvent.ACTION_DOWN || event.actionMasked == MotionEvent.ACTION_POINTER_DOWN) {
                handled = handleMouseButtonPress(v, event, false)
            } else if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_POINTER_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
                handled = handleMouseButtonRelease(v, event, false)
            } else if (event.actionMasked == MotionEvent.ACTION_MOVE && currentPressedMouseButton != 0) {
                val lastPoint = lastMousePoint
                if (lastPoint != null) {
                    val current = PointF(event.x, event.y)
                    val offset = PointF(current.x - lastPoint.x, current.y - lastPoint.y).scaleByRatio(scaleX, scaleY)
                    val button = currentPressedMouseButton
                    val modifier = event.keyModifier()
                    val timestamp = event.eventTime / 1000.0
                    lastMousePoint = current
                    executor.execute {
                        // Mouse input but we do not support capturing
                        appCore.interactionUpdate(AppCore.INTERACTION_UPDATE, timestamp)
                        appCore.mouseMove(button, offset, modifier.or(AppCore.TOUCH))
                    }
                    handled = true
                }
            }
            if (handled)
                return true
        }

        // Classify the starting point once; a Back swipe quickly leaves the edge.
        if (event.actionMasked == MotionEvent.ACTION_DOWN) {
            v.getLocationInWindow(touchViewLocation)
            val x = touchViewLocation[0] + event.x
            val y = touchViewLocation[1] + event.y
            val root = v.rootView
            startedInSystemGestureInset = event.getToolType(0) == MotionEvent.TOOL_TYPE_FINGER &&
                (x < gestureInsets.left || x >= root.width - gestureInsets.right ||
                    y < gestureInsets.top || y >= root.height - gestureInsets.bottom)
        }

        val wasTransforming = isTransforming || isScaling
        if (wasTransforming && event.actionMasked == MotionEvent.ACTION_POINTER_UP && event.pointerCount == 2) {
            val releaseTime = event.eventTime
            executor.execute { endInteraction(releaseTime) }
        }
        handleTransformPointerChange(event)
        canScaleTransform = event.pointerCount == 2 && event.actionMasked != MotionEvent.ACTION_POINTER_UP

        // First test if scaling is in progress
        try {
            // Listeners in Android T SDK do not have optional parameters, might
            // cause NullPointerException, ignore it
            scaleGestureDetector.onTouchEvent(event)
        } catch (_: Throwable) {}

        if (isScaling || isTransforming || wasTransforming) {
            if (event.actionMasked == MotionEvent.ACTION_MOVE && isTransforming)
                updateTransform(event)
            return true
        }

        // Handle scroll and tap
        try {
            // Listeners in Android T SDK do not have optional parameters, might
            // cause NullPointerException, ignore it
            if (gestureDetector.onTouchEvent(event) && event.actionMasked != MotionEvent.ACTION_UP) {
                return true
            }
        } catch(_: Throwable) {
            if (event.actionMasked == MotionEvent.ACTION_UP && isScrolling)
                stopScrolling()
            return true
        }

        if (event.actionMasked == MotionEvent.ACTION_UP || event.actionMasked == MotionEvent.ACTION_CANCEL) {
            if (isScrolling) stopScrolling(event.eventTime)
            return true
        }

        // Other events
        Log.e(TAG, "unhandled event, ${event.actionMasked}")
        return true
    }

    private fun handleTransformPointerChange(event: MotionEvent) {
        when (event.actionMasked) {
            MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP, MotionEvent.ACTION_CANCEL -> {
                isScaling = false
                isTransforming = false
                canScroll = true
                resetTransformPointers(null)
            }
            MotionEvent.ACTION_POINTER_DOWN -> {
                if (!isTransforming) {
                    if (isScrolling)
                        stopScrolling()
                    val cancellation = MotionEvent.obtain(event)
                    cancellation.action = MotionEvent.ACTION_CANCEL
                    try {
                        gestureDetector.onTouchEvent(cancellation)
                    } finally {
                        cancellation.recycle()
                    }
                }
                isTransforming = true
                canScroll = false
                resetTransformPointers(event)
            }
            MotionEvent.ACTION_POINTER_UP -> {
                if (isTransforming)
                    resetTransformPointers(event, event.actionIndex)
            }
        }
    }

    private fun resetTransformPointers(event: MotionEvent?, excludedIndex: Int = -1) {
        val indices = event?.let { (0 until it.pointerCount).filter { index -> index != excludedIndex } }
        transformPointers = if (event != null && indices != null && indices.size == 2) {
            val first = indices[0]
            val second = indices[1]
            TransformPointers(
                event.getPointerId(first), event.getPointerId(second),
                PointF(event.getX(first), event.getY(first)),
                PointF(event.getX(second), event.getY(second)),
            )
        } else {
            null
        }
        pendingRotation = 0f
        pendingPan = PointF()
        isRotating = false
        isPanning = false
    }

    private fun updateTransform(event: MotionEvent) {
        if (!isTwoFingerPanAndRotationEnabled) {
            // Keep the pinch focus current while pan and rotation are disabled.
            resetTransformPointers(event)
            return
        }
        val previous = transformPointers ?: return
        val first = event.findPointerIndex(previous.firstId)
        val second = event.findPointerIndex(previous.secondId)
        if (first < 0 || second < 0) {
            Log.w(TAG, "Transform pointer missing; resetting the gesture")
            executor.execute { appCore.interactionUpdate(AppCore.INTERACTION_CANCEL, 0.0) }
            resetTransformPointers(event)
            return
        }
        val current = TransformPointers(
            previous.firstId, previous.secondId,
            PointF(event.getX(first), event.getY(first)),
            PointF(event.getX(second), event.getY(second)),
        )
        transformPointers = current
        if (min(previous.span, current.span) < touchSlop) {
            executor.execute { appCore.interactionUpdate(AppCore.INTERACTION_CANCEL, 0.0) }
            pendingRotation = 0f
            pendingPan = PointF()
            isRotating = false
            isPanning = false
            return
        }

        val angle = current.angle - previous.angle
        val angleDelta = atan2(sin(angle), cos(angle))
        var rotation = 0f
        if (isRotating) {
            rotation = angleDelta
        } else {
            pendingRotation += angleDelta
            if (abs(pendingRotation) > rotationSlop &&
                abs(pendingRotation) * min(previous.span, current.span) / 2 > touchSlop) {
                isRotating = true
                executor.execute { appCore.interactionUpdate(AppCore.INTERACTION_CANCEL, 0.0) }
            }
        }

        val dx = current.focus.x - previous.focus.x
        val dy = current.focus.y - previous.focus.y
        val beginPan: Boolean
        if (isPanning) {
            beginPan = false
        } else {
            pendingPan.offset(dx, dy)
            beginPan = hypot(pendingPan.x, pendingPan.y) > touchSlop
            if (beginPan)
                isPanning = true
        }

        val pan = isPanning && (beginPan || dx != 0f || dy != 0f)
        if (rotation != 0f || pan) {
            val rotationFocus = previous.focus.scaleByRatio(scaleX, scaleY)
            val panFocus = current.focus.scaleByRatio(scaleX, scaleY)
            val offset = if (beginPan) PointF() else PointF(dx, dy).scaleByRatio(scaleX, scaleY)
            val orbit = internalInteractionMode == InteractionMode.Object
            val timestamp = event.eventTime / 1000.0
            val beginPhase = if (!isScaling && !isRotating) inertiaBeginPhase() else AppCore.INTERACTION_CANCEL
            executor.execute {
                appCore.interactionUpdate(AppCore.INTERACTION_UPDATE, timestamp)
                if (rotation != 0f)
                    appCore.rotateUpdate(rotationFocus, rotation, orbit)
                if (pan)
                    appCore.panUpdate(panFocus, offset, orbit, beginPan)
                if (beginPan)
                    appCore.interactionUpdate(beginPhase, timestamp)
            }
        }
    }

    override fun onScaleBegin(detector: ScaleGestureDetector): Boolean {
        if (startedInSystemGestureInset && !canScaleTransform)
            return false
        if (isScrolling)
            stopScrolling()

        isScaling = true
        executor.execute { appCore.interactionUpdate(AppCore.INTERACTION_CANCEL, 0.0) }
        return true
    }

    override fun onScaleEnd(detector: ScaleGestureDetector) {}

    override fun onScale(detector: ScaleGestureDetector): Boolean {
        if (isTransforming && !canScaleTransform)
            return true

        val isCameraMode = internalInteractionMode == InteractionMode.Camera
        val focus = (transformPointers?.focus ?: PointF(detector.focusX, detector.focusY)).scaleByRatio(scaleX, scaleY)
        val scale = detector.scaleFactor
        executor.execute {
            appCore.pinchUpdate(focus, scale, isCameraMode)
        }

        return true
    }

    override fun onSingleTapUp(e: MotionEvent): Boolean {
        val point = PointF(e.x, e.y).scaleByRatio(scaleX, scaleY)
        executor.execute {
            appCore.mouseButtonDown(AppCore.MOUSE_BUTTON_LEFT, point, 0)
            appCore.mouseButtonUp(AppCore.MOUSE_BUTTON_LEFT, point, 0)
        }

        return true
    }

    override fun onFling(
        e1: MotionEvent?,
        e2: MotionEvent,
        velocityX: Float,
        velocityY: Float
    ): Boolean {
        return false
    }

    override fun onScroll(event1: MotionEvent?, event2: MotionEvent, distanceX: Float, distanceY: Float): Boolean {
        if (!canScroll) return false
        if (startedInSystemGestureInset) return true

        if (event1 == null) {
            // https://developer.android.com/reference/android/view/GestureDetector.OnGestureListener#onScroll(android.view.MotionEvent,%20android.view.MotionEvent,%20float,%20float)
            // A null event indicates an incomplete event stream or error state.
            if (isScrolling)
                stopScrolling()
            return true
        }

        val button = internalInteractionMode.button
        val sx = scaleX
        val sy = scaleY
        val offset = PointF(-distanceX * sx, -distanceY * sy)
        val timestamp = event2.eventTime / 1000.0

        val point = lastPoint
        if (point == null) {
            val originalPoint = PointF(event1.x * sx, event1.y * sy)
            val beginTimestamp = event1.eventTime / 1000.0
            val beginPhase = inertiaBeginPhase()
            scrollingMouseButton = button
            lastPoint = InputPoint(PointF(event2.x, event2.y), PointF(event2.x * sx, event2.y * sy))
            executor.execute {
                appCore.mouseButtonDown(button, originalPoint, 0)
                appCore.interactionUpdate(beginPhase, beginTimestamp)
                appCore.interactionUpdate(AppCore.INTERACTION_UPDATE, timestamp)
                appCore.mouseMove(button, offset, AppCore.TOUCH)
            }
        } else {
            point.view.set(event2.x, event2.y)
            point.render.set(event2.x * sx, event2.y * sy)
            executor.execute {
                appCore.interactionUpdate(AppCore.INTERACTION_UPDATE, timestamp)
                appCore.mouseMove(button, offset, AppCore.TOUCH)
            }
        }
        return true
    }

    override fun onShowPress(e: MotionEvent) {}

    override fun onLongPress(e: MotionEvent) {
        if (!isContextMenuEnabled)
            return

        // Bring up the context menu
        val point = inputPoint(e)
        val button = AppCore.MOUSE_BUTTON_RIGHT
        executor.execute {
            appCore.mouseButtonDown(button, point.render, 0)
            appCore.mouseButtonUp(button, point.render, 0, point.view)
        }
    }

    override fun onDown(e: MotionEvent): Boolean {
        return true
    }

    override fun onKey(v: View?, keyCode: Int, event: KeyEvent?): Boolean {
        if (v == null || event == null) return false
        if (!isReady) return false
        if (!canAcceptKeyEvents()) return false

        if (event.source and InputDevice.SOURCE_GAMEPAD == InputDevice.SOURCE_GAMEPAD) {
            return joystickHandler.onKey(keyCode, event)
        }

        // Ignore back, volume up/down, mute button action
        if (event.keyCode == KeyEvent.KEYCODE_BACK || event.keyCode == KeyEvent.KEYCODE_VOLUME_UP || event.keyCode == KeyEvent.KEYCODE_VOLUME_DOWN || event.keyCode == KeyEvent.KEYCODE_VOLUME_MUTE)
            return false

        if (event.action == KeyEvent.ACTION_UP)
            return onKeyUp(keyCode, event)
        else if (event.action == KeyEvent.ACTION_DOWN)
            return onKeyDown(keyCode, event)
        return false
    }

    private fun onKeyDown(keyCode: Int, event: KeyEvent): Boolean {
        metaState = MetaKeyKeyListener.handleKeyDown(metaState, keyCode, event)
        var input = event.getUnicodeChar(MetaKeyKeyListener.getMetaState(metaState))
        metaState = MetaKeyKeyListener.adjustMetaAfterKeypress(metaState)

        if (!canAcceptKeyEvents()) return false

        var specialInput = false
        if ((event.metaState and KeyEvent.META_CTRL_ON) != 0) {
            if (keyCode >= KeyEvent.KEYCODE_A && keyCode <= KeyEvent.KEYCODE_Z) {
                input = (keyCode - KeyEvent.KEYCODE_A) + 1
                specialInput = true
            }
        }

        if (!specialInput) {
            when (keyCode) {
                KeyEvent.KEYCODE_ESCAPE -> {
                    input = 27
                    specialInput = true
                }

                KeyEvent.KEYCODE_FORWARD_DEL -> {
                    input = 127
                    specialInput = true
                }

                KeyEvent.KEYCODE_DEL -> {
                    input = 8
                    specialInput = true
                }
            }
        }

        if (!specialInput) {
            if ((input and KeyCharacterMap.COMBINING_ACCENT) != 0) {
                input = input and KeyCharacterMap.COMBINING_ACCENT
            }
        }

        executor.execute {
            appCore.keyDown(input, keyCode, event.keyModifier())
        }
        return true
    }

    private fun onKeyUp(keyCode: Int, event: KeyEvent): Boolean {
        metaState = MetaKeyKeyListener.handleKeyUp(metaState, keyCode, event)

        executor.execute {
            appCore.keyUp(event.unicodeChar, keyCode, 0)
        }
        return true
    }

    private fun stopScrolling(releaseTime: Long? = null) {
        val lp = lastPoint ?: return
        val button = scrollingMouseButton
        lastPoint = null

        executor.execute {
            if (releaseTime == null) {
                appCore.mouseButtonCancel(button, lp.render, 0)
            } else {
                appCore.mouseButtonUp(button, lp.render, 0, lp.view)
                endInteraction(releaseTime)
            }
        }
    }

    companion object {
        private const val TAG = "Interaction"
    }
}

private fun KeyEvent.keyModifier(): Int {
    var modifier = 0
    if ((metaState and KeyEvent.META_CTRL_ON) != 0)
        modifier = modifier or AppCore.CONTROL_KEY
    if ((metaState and KeyEvent.META_SHIFT_ON) != 0)
        modifier = modifier or AppCore.SHIFT_KEY
    return modifier
}

private fun MotionEvent.keyModifier(): Int {
    var modifier = 0
    if ((metaState and KeyEvent.META_CTRL_ON) != 0)
        modifier = modifier or AppCore.CONTROL_KEY
    if ((metaState and KeyEvent.META_SHIFT_ON) != 0)
        modifier = modifier or AppCore.SHIFT_KEY
    return modifier
}