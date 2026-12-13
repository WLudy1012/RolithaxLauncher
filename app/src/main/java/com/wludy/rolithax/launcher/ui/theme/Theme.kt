package com.wludy.rolithax.launcher.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.remember
import androidx.compose.runtime.staticCompositionLocalOf
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.colorspace.ColorSpaces
import androidx.compose.ui.graphics.luminance
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import com.wludy.rolithax.launcher.data.ThemeMode
import kotlin.math.hypot

data class ThemeConfig(
    val mode: ThemeMode = ThemeMode.SEED,
    val seedColor: Long = DEFAULT_SEED_COLOR,
    /** 玻璃面板不透明度（0.25-1.0，1.0 为不透明）。 */
    val glassAlpha: Float = DEFAULT_GLASS_ALPHA,
    /** 浅色模式自定义背景图绝对路径；空串表示未设置。 */
    val lightBackground: String = "",
    /** 深色模式自定义背景图绝对路径；空串表示未设置。 */
    val darkBackground: String = "",
)

data class PresetColor(val name: String, val argb: Long)

/**
 * 默认主题色：硫磺史莱姆黄绿（与 Launcher 图标同一色系）。
 * 历史默认色（青蓝 0xFF00838F）在 [com.wludy.rolithax.launcher.data.SettingsStore] 里按「未自定义」升级到本值。
 */
const val DEFAULT_SEED_COLOR = 0xFF9FA83A

/** 玻璃面板默认不透明度：轻微透出背景，兼顾内容可读性。 */
const val DEFAULT_GLASS_ALPHA = 0.78f

/** 设置页可选的预设种子色（首项为当前品牌默认色）。 */
val PresetColors = listOf(
    PresetColor("硫磺史莱姆", DEFAULT_SEED_COLOR),
    PresetColor("青蓝", 0xFF00838F),
    PresetColor("海洋蓝", 0xFF1E88E5),
    PresetColor("森林绿", 0xFF43A047),
    PresetColor("紫罗兰", 0xFF7B1FA2),
    PresetColor("珊瑚红", 0xFFE53935),
    PresetColor("活力橙", 0xFFF57C00),
    PresetColor("咖啡棕", 0xFF6D4C41),
    PresetColor("蓝灰", 0xFF546E7A),
)

val LocalRolithaxDarkTheme = staticCompositionLocalOf { false }

private fun contrastRatio(first: Color, second: Color): Float {
    val firstLuminance = first.luminance()
    val secondLuminance = second.luminance()
    return (maxOf(firstLuminance, secondLuminance) + 0.05f) /
        (minOf(firstLuminance, secondLuminance) + 0.05f)
}

fun readableContentColor(background: Color): Color {
    val darkText = Color(0xFF11140F)
    return if (contrastRatio(background, Color.White) >= contrastRatio(background, darkText)) Color.White else darkText
}

private class TonalPalette(a: Float, b: Float, maxChroma: Float) {
    private val scale = (maxChroma / hypot(a, b).coerceAtLeast(1f)).coerceAtMost(1f)
    private val axisA = a * scale
    private val axisB = b * scale

    fun tone(lightness: Int): Color {
        if (lightness == 100) return Color.White
        fun colorAt(chroma: Float) =
            Color(lightness.toFloat(), axisA * chroma, axisB * chroma, colorSpace = ColorSpaces.CieLab)
                .convert(ColorSpaces.ExtendedSrgb)

        var color = colorAt(1f)
        fun inGamut(color: Color) = color.red in 0f..1f && color.green in 0f..1f && color.blue in 0f..1f
        if (!inGamut(color)) {
            var low = 0f
            var high = 1f
            repeat(8) {
                val mid = (low + high) / 2f
                if (inGamut(colorAt(mid))) low = mid else high = mid
            }
            color = colorAt(low)
        }
        return color.convert(ColorSpaces.Srgb)
    }
}

internal fun seedColorScheme(seed: Color, dark: Boolean): ColorScheme {
    val lab = seed.convert(ColorSpaces.CieLab)
    val a = lab.green
    val b = lab.blue
    val primary = TonalPalette(a, b, 64f)
    val secondary = TonalPalette(a, b, 18f)
    val tertiary = TonalPalette(0.5f * a - 0.866f * b, 0.866f * a + 0.5f * b, 32f)
    val neutral = TonalPalette(a, b, 4f)
    val neutralVariant = TonalPalette(a, b, 8f)

    val accent = if (dark) 80 else 36
    val onAccent = if (dark) 20 else 100
    val container = if (dark) 30 else 90
    val onContainer = if (dark) 90 else 10
    val surface = neutral.tone(if (dark) 6 else 98)
    val onSurface = neutral.tone(if (dark) 90 else 10)
    val base = if (dark) darkColorScheme() else lightColorScheme()
    return base.copy(
        primary = primary.tone(accent),
        onPrimary = primary.tone(onAccent),
        primaryContainer = primary.tone(container),
        onPrimaryContainer = primary.tone(onContainer),
        inversePrimary = primary.tone(if (dark) 36 else 80),
        secondary = secondary.tone(accent),
        onSecondary = secondary.tone(onAccent),
        secondaryContainer = secondary.tone(container),
        onSecondaryContainer = secondary.tone(onContainer),
        tertiary = tertiary.tone(accent),
        onTertiary = tertiary.tone(onAccent),
        tertiaryContainer = tertiary.tone(container),
        onTertiaryContainer = tertiary.tone(onContainer),
        surface = surface,
        surfaceDim = neutral.tone(if (dark) 6 else 87),
        surfaceBright = neutral.tone(if (dark) 24 else 98),
        surfaceContainerLowest = neutral.tone(if (dark) 4 else 100),
        surfaceContainerLow = neutral.tone(if (dark) 10 else 96),
        surfaceContainer = neutral.tone(if (dark) 12 else 94),
        surfaceContainerHigh = neutral.tone(if (dark) 17 else 92),
        surfaceContainerHighest = neutral.tone(if (dark) 22 else 90),
        onSurface = onSurface,
        surfaceVariant = neutralVariant.tone(if (dark) 30 else 90),
        onSurfaceVariant = neutralVariant.tone(if (dark) 80 else 30),
        inverseSurface = neutral.tone(if (dark) 90 else 20),
        inverseOnSurface = neutral.tone(if (dark) 20 else 95),
        background = surface,
        onBackground = onSurface,
        surfaceTint = primary.tone(accent),
        outline = neutralVariant.tone(if (dark) 60 else 50),
        outlineVariant = neutralVariant.tone(if (dark) 30 else 80),
    )
}

private val RolithaxShapes = Shapes(
    extraSmall = androidx.compose.foundation.shape.RoundedCornerShape(8.dp),
    small = androidx.compose.foundation.shape.RoundedCornerShape(12.dp),
    medium = androidx.compose.foundation.shape.RoundedCornerShape(16.dp),
    large = androidx.compose.foundation.shape.RoundedCornerShape(22.dp),
    extraLarge = androidx.compose.foundation.shape.RoundedCornerShape(28.dp),
)

@Composable
fun RolithaxTheme(
    darkTheme: Boolean = isSystemInDarkTheme(),
    themeConfig: ThemeConfig = ThemeConfig(),
    content: @Composable () -> Unit,
) {
    val context = LocalContext.current
    val colorScheme = when {
        // Android 12+ 动态取色(Monet)
        themeConfig.mode == ThemeMode.DYNAMIC && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S ->
            if (darkTheme) dynamicDarkColorScheme(context) else dynamicLightColorScheme(context)

        else -> remember(themeConfig.seedColor, darkTheme) { seedColorScheme(Color(themeConfig.seedColor), darkTheme) }
    }
    CompositionLocalProvider(LocalRolithaxDarkTheme provides darkTheme) {
        MaterialTheme(
            colorScheme = colorScheme,
            typography = Typography,
            shapes = RolithaxShapes,
            content = content,
        )
    }
}
