/** vivimusic Project (C) 2026 Licensed under GPL-3.0 | See git history for contributors */
package echo.music.iad1tya.ui.component

import android.os.Build
import androidx.compose.foundation.shape.CornerBasedShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.isSpecified
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.unit.dp
import echo.music.iad1tya.ui.component.backdrop.Backdrop
import echo.music.iad1tya.ui.component.backdrop.drawBackdrop
import echo.music.iad1tya.ui.component.backdrop.effects.blur
import echo.music.iad1tya.ui.component.backdrop.effects.colorControls
import echo.music.iad1tya.ui.component.backdrop.effects.lens
import echo.music.iad1tya.ui.component.backdrop.highlight.Highlight
import echo.music.iad1tya.ui.component.backdrop.highlight.HighlightStyle
import echo.music.iad1tya.ui.component.backdrop.shadow.Shadow

/**
 * User-configurable parameters of the liquid glass effect, sourced from DataStore preferences in
 * [echo.music.iad1tya.MainActivity] and distributed through [LocalGlassEffectConfig].
 */
@Stable
data class GlassEffectConfig(
  val globalEnabled: Boolean = false,
  val vibrancy: Float = 1f,
  /** Blur in dp applied to glass pills. Defaults follow Kyant's Apple-matched recipe. */
  val blurRadius: Float = 8f,
  /** 0..1, mapped to 0..[LENS_MAX_DP] dp of lens refraction height. 0.5 = Apple's 24dp. */
  val lensHeight: Float = 0.5f,
  /** 0..1, mapped to 0..[LENS_MAX_DP] dp of lens refraction amount. 0.5 = Apple's 24dp. */
  val lensAmount: Float = 0.5f,
  val chromaticAberration: Boolean = true,
  val depthEffect: Boolean = true,
  /** [Color.Unspecified] means adaptive: light glass on light theme, dark on dark. */
  val surfaceTintColor: Color = Color.Unspecified,
  val surfaceOpacity: Float = 0.4f,
  val textColor: Color = Color.Unspecified,
  val playerEnabled: Boolean = true,
  val miniPlayerEnabled: Boolean = true,
  val navBarEnabled: Boolean = true,
  /** Liquid Glass theme: the rim highlight follows the tilt light from [LocalGlassLight]. */
  val tiltHighlight: Boolean = false,
  /** Liquid Glass theme: the glass refracts more and lights up under a finger. */
  val pressEffect: Boolean = false,
  /**
   * Liquid Glass theme: the tint follows the content behind the glass, from
   * [LocalGlassLuminanceMap]. Ignored when the user picked a tint color.
   */
  val adaptiveTint: Boolean = false,
) {
  /**
   * Whether the glass effect should be rendered for [component], taking the master switch and the
   * per-component switch into account.
   */
  fun isEnabledFor(component: GlassComponent): Boolean =
    globalEnabled &&
      when (component) {
        GlassComponent.PLAYER -> playerEnabled
        GlassComponent.MINI_PLAYER -> miniPlayerEnabled
        GlassComponent.NAV_BAR -> navBarEnabled
      }
}

/** UI surfaces that can individually opt in or out of the liquid glass effect. */
enum class GlassComponent {
  PLAYER,
  MINI_PLAYER,
  NAV_BAR,
}

/**
 * Maximum lens refraction in dp when the 0..1 preference sliders are at 1. The defaults (0.5) land
 * on the 24dp height/amount used by the library author's Apple-matched LiquidBottomTabs recipe.
 */
internal const val LENS_MAX_DP = 48f

/**
 * The full screen player uses a much heavier blur than the glass pills, matching Apple Music where
 * the now playing background is a deep-blurred material while only the small controls are clear
 * liquid glass.
 */
internal const val PLAYER_BLUR_MULTIPLIER = 4f

/**
 * The Liquid Glass theme's main top bar spans the full width over scrolling content, so it is
 * frosted more heavily than the pills to keep titles readable.
 */
internal const val TOP_BAR_BLUR_MULTIPLIER = 2.5f

/** Lowest resolution fraction glass surfaces are rendered at (heavy blur hides it). */
internal const val MIN_GLASS_RESOLUTION_SCALE = 0.33f
internal const val MAX_GLASS_RESOLUTION_SCALE = 0.5f

/** Blur radius (dp) at or above which the minimum resolution scale is safe to use. */
internal const val FULL_QUALITY_BLUR_DP = 8f

fun glassResolutionScale(blurRadiusDp: Float): Float {
  val t = (blurRadiusDp / FULL_QUALITY_BLUR_DP).coerceIn(0f, 1f)
  return MAX_GLASS_RESOLUTION_SCALE - t * (MAX_GLASS_RESOLUTION_SCALE - MIN_GLASS_RESOLUTION_SCALE)
}

/**
 * The backdrop blur pipeline requires [android.graphics.RenderEffect] on a
 * [android.graphics.RenderNode], which is available from Android 12 (API 31).
 */
fun isGlassSupported(sdkInt: Int = Build.VERSION.SDK_INT): Boolean = sdkInt >= Build.VERSION_CODES.S

/**
 * Maps the user-facing vibrancy preference (0..2, default 1) to a saturation multiplier. A value of
 * 1 matches the library's built-in vibrancy effect (saturation x1.5), 0 leaves colors untouched and
 * 2 doubles the saturation.
 */
fun glassSaturation(vibrancy: Float): Float = 1f + 0.5f * vibrancy.coerceIn(0f, 2f)

val LocalGlassEffectConfig = staticCompositionLocalOf { GlassEffectConfig() }

/** The backdrop content (app UI) that glass surfaces sample from. */
val LocalAppBackdrop = staticCompositionLocalOf<Backdrop> { error("No AppBackdrop provided") }

/**
 * Renders this composable as a liquid glass surface sampling [LocalAppBackdrop].
 *
 * Applies the configured vibrancy, blur and lens refraction effects, then draws the surface tint
 * (theme-adaptive unless the user picked a color). Effects whose parameters make them a no-op are
 * skipped entirely to keep the RenderEffect chain as short as possible, and the backdrop is
 * processed at [glassResolutionScale] of the surface resolution. Returns the receiver unchanged on
 * devices without RenderEffect support.
 *
 * [applyEdgeEffects] controls the edge treatment that makes small pills read as physical glass:
 * lens refraction, the specular highlight rim and the drop shadow. It should be false for large
 * surfaces such as the full screen player, where the rim renders as a stray band of light.
 *
 * [blurRadiusDp] overrides the configured blur; the full screen player passes a heavier value
 * ([PLAYER_BLUR_MULTIPLIER]x) than the clear glass pills.
 *
 * [shape] is restricted to [CornerBasedShape] because the backdrop lens effect throws
 * [UnsupportedOperationException] for any other shape type.
 *
 * The Liquid Glass theme turns on three more behaviors through [config]: the rim highlight follows
 * the phone's tilt ([GlassEffectConfig.tiltHighlight]), the glass refracts more and lights up under
 * a finger ([GlassEffectConfig.pressEffect], only with [applyEdgeEffects]), and the tint thickens
 * over content that would make text hard to read ([GlassEffectConfig.adaptiveTint]).
 */
@Composable
fun Modifier.liquidGlass(
  config: GlassEffectConfig,
  shape: CornerBasedShape = RoundedCornerShape(0.dp),
  applyEdgeEffects: Boolean = true,
  blurRadiusDp: Float = config.blurRadius,
): Modifier {
  if (!isGlassSupported()) return this
  val backdrop = LocalAppBackdrop.current
  val density = LocalDensity.current
  val resolutionScale = glassResolutionScale(blurRadiusDp)
  // Pixel-sized effect parameters operate on the downscaled backdrop layer, so
  // they are pre-multiplied by the resolution scale to keep the same visual size.
  val blurPx = with(density) { blurRadiusDp.dp.toPx() } * resolutionScale
  val saturation = glassSaturation(config.vibrancy)
  val lensHeightPx = with(density) { (config.lensHeight * LENS_MAX_DP).dp.toPx() } * resolutionScale
  val lensAmountPx = with(density) { (config.lensAmount * LENS_MAX_DP).dp.toPx() } * resolutionScale
  // Apple's glass is a light material on light content and dark on dark; honor an
  // explicit user color, otherwise follow the theme.
  val surfaceTintColor =
    if (config.surfaceTintColor.isSpecified) {
      config.surfaceTintColor
    } else if (MaterialTheme.colorScheme.surface.luminance() > 0.5f) {
      Color(0xFFFAFAFA)
    } else {
      Color(0xFF121212)
    }
  val darkGlass = surfaceTintColor.luminance() < 0.5f

  val light = if (config.tiltHighlight) LocalGlassLight.current else null
  val press = if (config.pressEffect && applyEdgeEffects) rememberGlassPress() else null
  val luminanceMap =
    if (config.adaptiveTint && !config.surfaceTintColor.isSpecified) {
      LocalGlassLuminanceMap.current
    } else {
      null
    }
  val adaptiveTint =
    if (luminanceMap != null) {
      rememberAdaptiveGlassTint(luminanceMap, config.surfaceOpacity, darkGlass)
    } else {
      null
    }
  val glowColor = pressGlowColor(darkGlass)

  val highlight: (() -> Highlight?)? =
    when {
      !applyEdgeEffects -> null
      light != null -> {
        { Highlight(style = HighlightStyle.Default(angle = light.angleDegrees)) }
      }
      else -> {
        { Highlight.Default }
      }
    }

  val interactive =
    this.then(if (press != null) Modifier.glassPressInput(press) else Modifier)
      .then(
        if (adaptiveTint != null) {
          Modifier.onGloballyPositioned { adaptiveTint.coordinates = it }
        } else {
          Modifier
        }
      )

  return interactive.drawBackdrop(
    backdrop = backdrop,
    shape = { shape },
    effects = {
      if (saturation != 1f) {
        colorControls(saturation = saturation)
      }
      if (blurPx > 0f) {
        blur(blurPx)
      }
      if (
        applyEdgeEffects &&
          Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
          (lensHeightPx > 0f || lensAmountPx > 0f)
      ) {
        val boost =
          if (press != null) 1f + PRESS_LENS_BOOST * press.progress.coerceAtLeast(0f) else 1f
        lens(
          refractionHeight = lensHeightPx * boost,
          refractionAmount = lensAmountPx * boost,
          depthEffect = config.depthEffect,
          chromaticAberration = config.chromaticAberration,
        )
      }
    },
    highlight = highlight,
    shadow = if (applyEdgeEffects) ({ Shadow.Default }) else null,
    onDrawSurface = {
      val opacity = adaptiveTint?.opacity?.value ?: config.surfaceOpacity
      if (opacity > 0f) {
        drawRect(color = surfaceTintColor.copy(alpha = opacity), size = size)
      }
    },
    onDrawFront =
      if (press != null) {
        { drawPressGlow(press, shape.createOutline(size, layoutDirection, this), glowColor) }
      } else {
        null
      },
    backdropScale = resolutionScale,
  )
}
