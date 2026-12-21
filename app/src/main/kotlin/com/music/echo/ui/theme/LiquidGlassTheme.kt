package echo.music.iad1tya.ui.theme

import androidx.compose.animation.animateColorAsState
import androidx.compose.animation.core.tween
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.ReadOnlyComposable
import androidx.compose.runtime.Stable
import androidx.compose.runtime.State
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.luminance
import kotlin.math.max

val LocalIsLiquidGlassTheme = staticCompositionLocalOf { false }

/** True when the user picked the Liquid Glass theme in Settings → Appearance → Theme. */
val MaterialTheme.isLiquidGlassTheme: Boolean
  @Composable @ReadOnlyComposable get() = LocalIsLiquidGlassTheme.current

/**
 * The ambient background of the Liquid Glass theme: the theme surface with three soft glows in the
 * theme's primary, tertiary and secondary colors, so glass has color to refract and frost. The
 * glows stay in the lower part of the screen, which keeps the top edge equal to the surface color
 * and lets the screens' own opaque top bars blend in. Colors animate when the theme color changes,
 * for example with album art recoloring. Read only in a draw phase.
 */
@Stable
class LiquidGlassAmbient
internal constructor(
  private val base: State<Color>,
  private val glowA: State<Color>,
  private val glowB: State<Color>,
  private val glowC: State<Color>,
) {
  fun DrawScope.drawAmbient() {
    drawRect(base.value)
    val reach = max(size.width, size.height)
    drawGlow(glowA.value, Offset(size.width * 0.08f, size.height * 0.62f), reach * 0.45f)
    drawGlow(glowB.value, Offset(size.width * 0.98f, size.height * 0.84f), reach * 0.42f)
    drawGlow(glowC.value, Offset(size.width * 0.5f, size.height * 1.06f), reach * 0.4f)
  }

  private fun DrawScope.drawGlow(color: Color, center: Offset, radius: Float) {
    if (color.alpha <= 0f || radius <= 0f) return
    drawCircle(
      brush =
        Brush.radialGradient(
          0f to color,
          0.5f to color.copy(alpha = color.alpha * 0.45f),
          1f to color.copy(alpha = 0f),
          center = center,
          radius = radius,
        ),
      radius = radius,
      center = center,
    )
  }
}

@Composable
fun rememberLiquidGlassAmbient(): LiquidGlassAmbient {
  val colors = MaterialTheme.colorScheme
  val dark = colors.surface.luminance() < 0.5f
  val spec = tween<Color>(durationMillis = 900)
  val base = animateColorAsState(colors.surface, spec, label = "glassAmbientBase")
  val glowA =
    animateColorAsState(
      colors.primary.copy(alpha = if (dark) 0.42f else 0.3f),
      spec,
      label = "glassAmbientA",
    )
  val glowB =
    animateColorAsState(
      colors.tertiary.copy(alpha = if (dark) 0.36f else 0.26f),
      spec,
      label = "glassAmbientB",
    )
  val glowC =
    animateColorAsState(
      colors.secondary.copy(alpha = if (dark) 0.3f else 0.22f),
      spec,
      label = "glassAmbientC",
    )
  return remember(base, glowA, glowB, glowC) { LiquidGlassAmbient(base, glowA, glowB, glowC) }
}
