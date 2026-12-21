/*
 * The tilt-driven light follows LightSourceController from Liquid-Glass-Android
 * (https://github.com/QWEA0/Liquid-Glass-Android), ported from Android Views to Compose.
 *
 * MIT License
 *
 * Copyright (c) 2025-2026 pandadog
 *
 * Permission is hereby granted, free of charge, to any person obtaining a copy
 * of this software and associated documentation files (the "Software"), to deal
 * in the Software without restriction, including without limitation the rights
 * to use, copy, modify, merge, publish, distribute, sublicense, and/or sell
 * copies of the Software, and to permit persons to whom the Software is
 * furnished to do so, subject to the following conditions:
 *
 * The above copyright notice and this permission notice shall be included in all
 * copies or substantial portions of the Software.
 *
 * THE SOFTWARE IS PROVIDED "AS IS", WITHOUT WARRANTY OF ANY KIND, EXPRESS OR
 * IMPLIED, INCLUDING BUT NOT LIMITED TO THE WARRANTIES OF MERCHANTABILITY,
 * FITNESS FOR A PARTICULAR PURPOSE AND NONINFRINGEMENT. IN NO EVENT SHALL THE
 * AUTHORS OR COPYRIGHT HOLDERS BE LIABLE FOR ANY CLAIM, DAMAGES OR OTHER
 * LIABILITY, WHETHER IN AN ACTION OF CONTRACT, TORT OR OTHERWISE, ARISING FROM,
 * OUT OF OR IN CONNECTION WITH THE SOFTWARE OR THE USE OR OTHER DEALINGS IN THE
 * SOFTWARE.
 */
package echo.music.iad1tya.ui.component

import android.content.Context
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.view.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableFloatStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalView
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleEventObserver
import androidx.lifecycle.compose.LocalLifecycleOwner
import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.sqrt

/**
 * Where the light that makes the glass rims shine comes from. Like Apple's Liquid Glass, the light
 * stays put in the world, so tilting the phone moves the bright rims across the glass. Null when
 * the Liquid Glass theme is off; glass then keeps the fixed 45° highlight.
 */
val LocalGlassLight = staticCompositionLocalOf<GlassLight?> { null }

/**
 * The direction light travels across the screen, read from the gravity sensor. [angleDegrees] is
 * measured from the +x axis towards +y in screen space (y down), which is what
 * [echo.music.iad1tya.ui.component.backdrop.highlight.HighlightStyle.Default] takes. Read it in a
 * draw phase so a change only redraws the rims.
 */
@Stable
class GlassLight internal constructor() {
  var angleDegrees by mutableFloatStateOf(DEFAULT_ANGLE_DEGREES)
    private set

  // Smoothed unit vector of the light direction (screen space, y down).
  private var dirX = DEFAULT_X
  private var dirY = DEFAULT_Y
  private var lastX = DEFAULT_X
  private var lastY = DEFAULT_Y

  internal fun onGravity(gx: Float, gy: Float, rotation: Int) {
    // Remap to the current screen orientation (x right, y up).
    val ux: Float
    val uy: Float
    when (rotation) {
      Surface.ROTATION_90 -> {
        ux = -gy
        uy = gx
      }
      Surface.ROTATION_180 -> {
        ux = -gx
        uy = -gy
      }
      Surface.ROTATION_270 -> {
        ux = gy
        uy = -gx
      }
      else -> {
        ux = gx
        uy = gy
      }
    }

    // Gravity within the screen plane: 0 when the phone lies flat, 1 when it stands upright.
    val planar = sqrt(ux * ux + uy * uy)
    val tilt = (planar / SensorManager.GRAVITY_EARTH).coerceIn(0f, 1f)

    // Light falls from above, so it travels along -up: (-ux, uy) once y points down. Close to flat
    // the direction is unreliable, so blend back towards the default as the phone levels out.
    var tx = DEFAULT_X
    var ty = DEFAULT_Y
    if (planar > 0.5f) {
      val inv = 1f / planar
      tx = -ux * inv * tilt + DEFAULT_X * (1f - tilt)
      ty = uy * inv * tilt + DEFAULT_Y * (1f - tilt)
    }
    val len = sqrt(tx * tx + ty * ty)
    if (len > 1e-4f) {
      tx /= len
      ty /= len
    }

    // Low-pass filter against sensor jitter.
    var nx = dirX + (tx - dirX) * SMOOTHING
    var ny = dirY + (ty - dirY) * SMOOTHING
    val nLen = sqrt(nx * nx + ny * ny)
    if (nLen > 1e-4f) {
      nx /= nLen
      ny /= nLen
    }
    dirX = nx
    dirY = ny

    // Only publish changes big enough to see, so a phone held still does not redraw every rim.
    if (abs(nx - lastX) > NOTIFY_EPSILON || abs(ny - lastY) > NOTIFY_EPSILON) {
      lastX = nx
      lastY = ny
      angleDegrees = Math.toDegrees(atan2(ny, nx).toDouble()).toFloat()
    }
  }

  companion object {
    // With no sensor or the phone flat, light comes in from the upper left about 30° off
    // horizontal, the angle the reference measured on iOS 26 controls.
    private const val DEFAULT_X = 0.866f
    private const val DEFAULT_Y = 0.5f
    const val DEFAULT_ANGLE_DEGREES = 30f

    // Low-pass factor for SENSOR_DELAY_GAME (about 50 Hz).
    private const val SMOOTHING = 0.14f

    // About 0.6°. Smaller steps are invisible on a 1 px rim.
    private const val NOTIFY_EPSILON = 0.01f
  }
}

/**
 * Remembers a [GlassLight] that follows the gravity sensor while the screen is resumed, or returns
 * null when [enabled] is false. The sensor is released when the app is paused or this leaves the
 * composition. Devices without a gravity sensor or accelerometer keep the default light.
 */
@Composable
fun rememberGlassLight(enabled: Boolean): GlassLight? {
  if (!enabled) return null
  val context = LocalContext.current
  val view = LocalView.current
  val lifecycleOwner = LocalLifecycleOwner.current
  val light = remember { GlassLight() }

  DisposableEffect(context, view, lifecycleOwner, light) {
    val sensorManager = context.getSystemService(Context.SENSOR_SERVICE) as? SensorManager
    val sensor =
      sensorManager?.getDefaultSensor(Sensor.TYPE_GRAVITY)
        ?: sensorManager?.getDefaultSensor(Sensor.TYPE_ACCELEROMETER)
    if (sensorManager == null || sensor == null) {
      return@DisposableEffect onDispose {}
    }

    val listener =
      object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
          val rotation = view.display?.rotation ?: Surface.ROTATION_0
          light.onGravity(event.values[0], event.values[1], rotation)
        }

        override fun onAccuracyChanged(sensor: Sensor?, accuracy: Int) = Unit
      }

    var registered = false
    val observer = LifecycleEventObserver { _, event ->
      when (event) {
        Lifecycle.Event.ON_RESUME ->
          if (!registered) {
            registered =
              sensorManager.registerListener(listener, sensor, SensorManager.SENSOR_DELAY_GAME)
          }
        Lifecycle.Event.ON_PAUSE ->
          if (registered) {
            sensorManager.unregisterListener(listener)
            registered = false
          }
        else -> Unit
      }
    }
    lifecycleOwner.lifecycle.addObserver(observer)

    onDispose {
      lifecycleOwner.lifecycle.removeObserver(observer)
      if (registered) {
        sensorManager.unregisterListener(listener)
        registered = false
      }
    }
  }

  return light
}
