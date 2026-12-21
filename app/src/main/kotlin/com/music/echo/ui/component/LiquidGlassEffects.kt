/*
 * The adaptive tint follows BackdropLuminanceMeter from Liquid-Glass-Android
 * (https://github.com/QWEA0/Liquid-Glass-Android), Copyright (c) 2025-2026 pandadog, MIT License.
 * The full license text is in GlassLight.kt.
 */
package echo.music.iad1tya.ui.component

import android.graphics.Bitmap
import android.os.Build
import android.view.WindowManager
import androidx.compose.animation.core.Animatable
import androidx.compose.animation.core.spring
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.Stable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.geometry.isSpecified
import androidx.compose.ui.graphics.BlendMode
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Outline
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.graphics.asAndroidBitmap
import androidx.compose.ui.graphics.drawOutline
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.scale
import androidx.compose.ui.graphics.drawscope.translate
import androidx.compose.ui.graphics.graphicsLayer
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.layer.GraphicsLayer
import androidx.compose.ui.graphics.layer.drawLayer
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.graphics.rememberGraphicsLayer
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.input.pointer.positionChanged
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.positionInWindow
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.isSpecified
import androidx.compose.ui.window.DialogWindowProvider
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.compose.LocalLifecycleOwner
import echo.music.iad1tya.ui.component.backdrop.backdrops.LayerBackdrop
import kotlin.coroutines.cancellation.CancellationException
import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt
import kotlin.math.sin
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.launch

/**
 * How a Liquid Glass surface reacts to a finger: [progress] springs to 1 on press and back to 0 on
 * release (overshooting a little, like a jelly), and [position] tracks the finger in the surface's
 * own coordinates. Both are snapshot state, so read them in a draw or layer block.
 */
@Stable
internal class GlassPress(private val scope: CoroutineScope) {
  private val animatable = Animatable(0f)

  val progress: Float
    get() = animatable.value

  var position by mutableStateOf(Offset.Unspecified)
    private set

  fun press(at: Offset) {
    position = at
    scope.launch { animatable.animateTo(1f, spring(dampingRatio = 0.7f, stiffness = 600f)) }
  }

  fun move(at: Offset) {
    position = at
  }

  fun release() {
    scope.launch { animatable.animateTo(0f, spring(dampingRatio = 0.45f, stiffness = 260f)) }
  }
}

@Composable
internal fun rememberGlassPress(): GlassPress {
  val scope = rememberCoroutineScope()
  return remember(scope) { GlassPress(scope) }
}

/**
 * Feeds [press] from touches on this element without consuming them, so clicks, swipes and drags
 * underneath work as before. A touch that turns into a scroll or drag of a parent stops pressing.
 */
internal fun Modifier.glassPressInput(press: GlassPress): Modifier =
  pointerInput(press) {
    awaitEachGesture {
      val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
      press.press(down.position)
      try {
        while (true) {
          val event = awaitPointerEvent(PointerEventPass.Final)
          val change = event.changes.firstOrNull { it.id == down.id } ?: break
          if (!change.pressed || (change.isConsumed && change.positionChanged())) break
          press.move(change.position)
        }
      } finally {
        press.release()
      }
    }
  }

/**
 * Light spot under the finger, drawn with [BlendMode.Plus] so it brightens the glass. [outline]
 * covers [panelSize]; [offsetY] is how far the panel sits below the top of the press area.
 */
internal fun DrawScope.drawPressGlow(
  press: GlassPress,
  outline: Outline,
  color: Color,
  panelSize: Size = size,
  offsetY: Float = 0f,
) {
  val progress = press.progress.coerceIn(0f, 1f)
  val position = press.position
  if (progress <= 0f || !position.isSpecified) return
  val center = Offset(position.x, position.y - offsetY)
  val radius = panelSize.minDimension * 1.25f
  drawOutline(
    outline = outline,
    brush =
      Brush.radialGradient(
        colors = listOf(color.copy(alpha = color.alpha * progress), color.copy(alpha = 0f)),
        center = center,
        radius = radius,
      ),
    blendMode = BlendMode.Plus,
  )
}

internal fun pressGlowColor(darkGlass: Boolean): Color =
  Color.White.copy(alpha = if (darkGlass) 0.2f else 0.35f)

/** How much extra lens refraction a fully pressed surface gets: the glass "bulges". */
internal const val PRESS_LENS_BOOST = 0.6f

/** How far (dp) a pressed panel grows along its longer side. */
private const val PANEL_PRESS_GROW_DP = 8f

private const val GLASS_RIM_WIDTH_DP = 1f

/**
 * Specular rim along the outline, brightest on the edge facing the light at [angleDegrees] and
 * dimmer on the opposite edge, like the rim highlight of the sampled glass.
 */
private fun DrawScope.drawGlassRim(
  outline: Outline,
  panelSize: Size,
  strokePx: Float,
  angleDegrees: Float,
  color: Color,
) {
  val radians = Math.toRadians(angleDegrees.toDouble())
  val dx = cos(radians).toFloat()
  val dy = sin(radians).toFloat()
  val half = (abs(dx) * panelSize.width + abs(dy) * panelSize.height) / 2f
  val center = Offset(panelSize.width / 2f, panelSize.height / 2f)
  val along = Offset(dx * half, dy * half)
  val faint = color.copy(alpha = color.alpha * 0.12f)
  val brush =
    Brush.linearGradient(
      0f to color,
      0.35f to faint,
      0.65f to faint,
      1f to color.copy(alpha = color.alpha * 0.65f),
      start = center - along,
      end = center + along,
    )
  drawOutline(outline = outline, brush = brush, style = Stroke(width = strokePx))
}

/**
 * Frosted glass for surfaces that sit on the Liquid Glass ambient background: settings cards,
 * chips, dialogs. These live inside the screen content that the sampled glass records, so they
 * cannot sample it themselves (the layer would contain itself), and the background behind them is a
 * soft gradient that blur would leave unchanged. A translucent tint plus the rim light reads the
 * same as sampled glass for a fraction of the cost.
 *
 * The rim follows [LocalGlassLight]. With [interactive], the panel swells and lights up under a
 * finger without consuming the touch. A [tint] of [Color.Unspecified] picks the theme's glass.
 * [visibleHeight] limits the panel to a vertically centered band, for components such as chips
 * whose layout is padded out to the minimum touch target.
 */
@Composable
fun Modifier.glassPanel(
  shape: Shape,
  interactive: Boolean = false,
  tint: Color = Color.Unspecified,
  rim: Boolean = true,
  visibleHeight: Dp = Dp.Unspecified,
): Modifier {
  val light = LocalGlassLight.current
  val press = if (interactive) rememberGlassPress() else null
  val darkGlass = MaterialTheme.colorScheme.surface.luminance() < 0.5f
  val fill =
    when {
      tint.isSpecified -> tint
      darkGlass -> Color.White.copy(alpha = 0.08f)
      else -> Color.White.copy(alpha = 0.55f)
    }
  val rimColor = Color.White.copy(alpha = if (darkGlass) 0.38f else 0.95f)
  val edgeColor = if (darkGlass) Color.Transparent else Color.Black.copy(alpha = 0.06f)
  val glowColor = pressGlowColor(darkGlass)

  val pressModifier =
    if (press != null) {
      Modifier.glassPressInput(press).graphicsLayer {
        val progress = press.progress
        val longest = max(size.width, size.height)
        if (progress != 0f && longest > 0f) {
          val scale = 1f + PANEL_PRESS_GROW_DP.dp.toPx() * progress / longest
          scaleX = scale
          scaleY = scale
        }
      }
    } else {
      Modifier
    }

  return this.then(pressModifier).drawWithCache {
    val panelHeight =
      if (visibleHeight.isSpecified) min(visibleHeight.toPx(), size.height) else size.height
    val top = (size.height - panelHeight) / 2f
    val panelSize = Size(size.width, panelHeight)
    val outline = shape.createOutline(panelSize, layoutDirection, this)
    val strokePx = GLASS_RIM_WIDTH_DP.dp.toPx()
    val rimSize =
      Size(
        (panelSize.width - strokePx).coerceAtLeast(0f),
        (panelSize.height - strokePx).coerceAtLeast(0f),
      )
    val rimOutline = shape.createOutline(rimSize, layoutDirection, this)
    onDrawWithContent {
      translate(top = top) {
        if (fill.alpha > 0f) drawOutline(outline, fill)
        if (press != null) drawPressGlow(press, outline, glowColor, panelSize, top)
      }
      drawContent()
      if (rim) {
        translate(left = strokePx / 2f, top = top + strokePx / 2f) {
          if (edgeColor.alpha > 0f) {
            drawOutline(rimOutline, edgeColor, style = Stroke(width = strokePx))
          }
          drawGlassRim(
            outline = rimOutline,
            panelSize = rimSize,
            strokePx = strokePx,
            angleDegrees = light?.angleDegrees ?: GlassLight.DEFAULT_ANGLE_DEGREES,
            color = rimColor,
          )
        }
      }
    }
  }
}

/** Dialog surfaces stay mostly opaque: the window blur behind them is not available everywhere. */
internal const val GLASS_DIALOG_OPACITY = 0.8f

/**
 * Frosts the app behind a dialog window and lightens the dim, so the dialog reads as a pane of
 * glass. Dialogs are separate windows and cannot sample the app like in-app glass does, so this
 * uses the system's blur behind windows (Android 12+). Where the device turns cross-window blur
 * off, such as in battery saver, the dialog keeps the normal dim. Call from inside the dialog.
 */
@Composable
fun GlassDialogWindowEffect(blurRadius: Dp = 24.dp, dimAmount: Float = 0.25f) {
  val view = LocalView.current
  val density = LocalDensity.current
  DisposableEffect(view, density, blurRadius, dimAmount) {
    val window = (view.parent as? DialogWindowProvider)?.window
    if (window != null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
      window.addFlags(WindowManager.LayoutParams.FLAG_BLUR_BEHIND)
      window.attributes =
        window.attributes.apply { blurBehindRadius = with(density) { blurRadius.roundToPx() } }
      if (window.windowManager.isCrossWindowBlurEnabled) {
        window.setDimAmount(dimAmount)
      }
    }
    onDispose {}
  }
}

/**
 * Coarse luminance of the screen content behind the glass, shared by every adaptive surface so the
 * app is read back once per interval rather than once per surface. Null when the Liquid Glass theme
 * is off.
 */
val LocalGlassLuminanceMap = staticCompositionLocalOf<GlassLuminanceMap?> { null }

/**
 * A small luminance grid of [backdrop]'s layer (the screen content), refreshed every
 * [SAMPLE_INTERVAL_MS] while the app is resumed. Like the reference's 24×24 meter, this draws the
 * content into a tiny layer and reads it back, so it costs one small GPU render per interval.
 */
@Stable
class GlassLuminanceMap internal constructor(internal val backdrop: LayerBackdrop) {
  internal var version by mutableIntStateOf(0)
    private set

  private var grid = FloatArray(0)
  private var columns = 0
  private var rows = 0
  private var layerWidth = 0f
  private var layerHeight = 0f

  internal suspend fun sample(probe: GraphicsLayer, density: Density) {
    val layerCoordinates = backdrop.layerCoordinates?.takeIf { it.isAttached } ?: return
    val width = layerCoordinates.size.width
    val height = layerCoordinates.size.height
    if (width <= 0 || height <= 0) return
    val cols = SAMPLE_COLUMNS
    val rowCount = (cols * height.toFloat() / width).roundToInt().coerceIn(8, 64)

    probe.record(density, LayoutDirection.Ltr, IntSize(cols, rowCount)) {
      scale(cols / width.toFloat(), rowCount / height.toFloat(), pivot = Offset.Zero) {
        drawLayer(backdrop.graphicsLayer)
      }
    }
    val bitmap =
      try {
        probe.toImageBitmap().asAndroidBitmap()
      } catch (e: CancellationException) {
        throw e
      } catch (_: Exception) {
        return
      }
    val readable =
      if (bitmap.config == Bitmap.Config.HARDWARE) {
        bitmap.copy(Bitmap.Config.ARGB_8888, false) ?: return
      } else {
        bitmap
      }
    val w = readable.width
    val h = readable.height
    val pixels = IntArray(w * h)
    readable.getPixels(pixels, 0, w, 0, 0, w, h)
    if (readable !== bitmap) readable.recycle()

    grid =
      FloatArray(pixels.size) { i ->
        val c = pixels[i]
        if ((c ushr 24) < 16) {
          -1f
        } else {
          (0.2126f * ((c shr 16) and 0xFF) +
            0.7152f * ((c shr 8) and 0xFF) +
            0.0722f * (c and 0xFF)) / 255f
        }
      }
    columns = w
    rows = h
    layerWidth = width.toFloat()
    layerHeight = height.toFloat()
    version++
  }

  /** Average luminance (0 black, 1 white) of the content under [coordinates], if known. */
  internal fun luminanceUnder(coordinates: LayoutCoordinates): Float? {
    val layerCoordinates = backdrop.layerCoordinates?.takeIf { it.isAttached } ?: return null
    if (!coordinates.isAttached || columns == 0 || rows == 0) return null
    val topLeft =
      try {
        layerCoordinates.localPositionOf(coordinates, Offset.Zero)
      } catch (_: Exception) {
        coordinates.positionInWindow() - layerCoordinates.positionInWindow()
      }
    val x0 = (topLeft.x / layerWidth * columns).toInt().coerceIn(0, columns - 1)
    val y0 = (topLeft.y / layerHeight * rows).toInt().coerceIn(0, rows - 1)
    val x1 =
      ((topLeft.x + coordinates.size.width) / layerWidth * columns)
        .toInt()
        .coerceIn(x0, columns - 1)
    val y1 =
      ((topLeft.y + coordinates.size.height) / layerHeight * rows).toInt().coerceIn(y0, rows - 1)
    var sum = 0f
    var count = 0
    for (y in y0..y1) {
      for (x in x0..x1) {
        val value = grid[y * columns + x]
        if (value >= 0f) {
          sum += value
          count++
        }
      }
    }
    return if (count > 0) sum / count else null
  }

  private companion object {
    const val SAMPLE_COLUMNS = 24
  }
}

private const val SAMPLE_INTERVAL_MS = 600L

/**
 * Remembers the shared [GlassLuminanceMap] for [backdrop], sampling while the screen is resumed, or
 * null when [enabled] is false.
 */
@Composable
fun rememberGlassLuminanceMap(backdrop: LayerBackdrop, enabled: Boolean): GlassLuminanceMap? {
  if (!enabled) return null
  val map = remember(backdrop) { GlassLuminanceMap(backdrop) }
  val probe = rememberGraphicsLayer()
  val density = LocalDensity.current
  val lifecycleOwner = LocalLifecycleOwner.current
  LaunchedEffect(map, probe, density, lifecycleOwner) {
    lifecycleOwner.lifecycle.currentStateFlow.collectLatest { state ->
      if (state.isAtLeast(Lifecycle.State.RESUMED)) {
        while (true) {
          delay(SAMPLE_INTERVAL_MS)
          map.sample(probe, density)
        }
      }
    }
  }
  return map
}

/**
 * The tint opacity of one glass surface, following the content behind it the way the reference's
 * Regular material does: an exponential moving average of the luminance, mapped so the tint
 * thickens when the content would clash with the glass' text (bright content under dark glass, dark
 * content under light glass) and thins out to clearer glass when it would not.
 */
@Stable
internal class AdaptiveGlassTint(initialOpacity: Float) {
  var coordinates: LayoutCoordinates? = null
  val opacity = Animatable(initialOpacity)
  var smoothedLuminance = -1f
}

@Composable
internal fun rememberAdaptiveGlassTint(
  map: GlassLuminanceMap,
  baseOpacity: Float,
  darkGlass: Boolean,
): AdaptiveGlassTint {
  val tint = remember(map) { AdaptiveGlassTint(baseOpacity) }
  val currentBase by rememberUpdatedState(baseOpacity)
  val currentDark by rememberUpdatedState(darkGlass)
  LaunchedEffect(map, tint) {
    snapshotFlow { map.version }
      .collect {
        val coordinates = tint.coordinates ?: return@collect
        val luminance = map.luminanceUnder(coordinates) ?: return@collect
        val smoothed =
          if (tint.smoothedLuminance < 0f) {
            luminance
          } else {
            tint.smoothedLuminance + (luminance - tint.smoothedLuminance) * LUMINANCE_EMA
          }
        tint.smoothedLuminance = smoothed
        val target = adaptiveTintOpacity(currentBase, smoothed, currentDark)
        if (abs(target - tint.opacity.targetValue) > 0.01f) {
          launch { tint.opacity.animateTo(target, tween(TINT_ANIMATION_MS)) }
        }
      }
  }
  return tint
}

private const val LUMINANCE_EMA = 0.35f
private const val TINT_ANIMATION_MS = 450
private const val ADAPTIVE_TINT_MAX_OPACITY = 0.72f

internal fun adaptiveTintOpacity(base: Float, luminance: Float, darkGlass: Boolean): Float {
  val clash = if (darkGlass) luminance else 1f - luminance
  val t = ((clash - 0.35f) / 0.4f).coerceIn(0f, 1f)
  val eased = t * t * (3f - 2f * t)
  val clear = base * 0.75f
  val dense = max(base, ADAPTIVE_TINT_MAX_OPACITY)
  return clear + (dense - clear) * eased
}
