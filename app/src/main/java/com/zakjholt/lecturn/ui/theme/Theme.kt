package com.zakjholt.lecturn.ui.theme

import android.os.Build
import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.material3.dynamicDarkColorScheme
import androidx.compose.material3.dynamicLightColorScheme
import androidx.compose.material3.lightColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontStyle
import androidx.compose.ui.text.font.FontVariation
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.em
import com.zakjholt.lecturn.R

private val Ink = Color(0xFF1F3A3D)
private val Brass = Color(0xFFC08A3E)
private val Paper = Color(0xFFFBF7F0)
private val Night = Color(0xFF141312)

/** Darker brass that reads on the teal container. */
val BrassDeep = Color(0xFF9A6A2A)

private val LightColors = lightColorScheme(
    primary = Ink,
    onPrimary = Color.White,
    primaryContainer = Color(0xFFCDE6E5),
    onPrimaryContainer = Color(0xFF0A2023),
    secondary = Brass,
    onSecondary = Color.White,
    secondaryContainer = Color(0xFFF6DDB5),
    onSecondaryContainer = Color(0xFF2C1900),
    tertiary = Color(0xFF7A4E5E),
    background = Paper,
    onBackground = Color(0xFF1E1B17),
    surface = Paper,
    onSurface = Color(0xFF1E1B17),
    surfaceVariant = Color(0xFFEDE4D6),
    onSurfaceVariant = Color(0xFF4E463A),
    surfaceContainerLowest = Color.White,
    surfaceContainerLow = Color(0xFFF7F1E7),
    surfaceContainer = Color(0xFFF2EBDF),
    surfaceContainerHigh = Color(0xFFECE4D7),
    surfaceContainerHighest = Color(0xFFE6DDCF),
    outline = Color(0xFF807667),
    outlineVariant = Color(0xFFD2C6B4),
)

private val DarkColors = darkColorScheme(
    primary = Color(0xFF9BD0CD),
    onPrimary = Color(0xFF003735),
    primaryContainer = Color(0xFF1F4E4C),
    onPrimaryContainer = Color(0xFFB7ECE9),
    secondary = Color(0xFFE9BE7B),
    onSecondary = Color(0xFF452B00),
    secondaryContainer = Color(0xFF5E4113),
    onSecondaryContainer = Color(0xFFFFDDB0),
    tertiary = Color(0xFFE6B5C6),
    background = Night,
    onBackground = Color(0xFFEAE1D6),
    surface = Night,
    onSurface = Color(0xFFEAE1D6),
    surfaceVariant = Color(0xFF4E463A),
    onSurfaceVariant = Color(0xFFD2C6B4),
    surfaceContainerLowest = Color(0xFF0E0D0C),
    surfaceContainerLow = Color(0xFF1C1B19),
    surfaceContainer = Color(0xFF211F1D),
    surfaceContainerHigh = Color(0xFF2B2926),
    surfaceContainerHighest = Color(0xFF363430),
    outline = Color(0xFF9B9081),
    outlineVariant = Color(0xFF4E463A),
)

private fun newsreader(weight: Int, opsz: Float, italic: Boolean = false) = Font(
    resId = if (italic) R.font.newsreader_italic else R.font.newsreader,
    weight = FontWeight(weight),
    style = if (italic) FontStyle.Italic else FontStyle.Normal,
    variationSettings = FontVariation.Settings(FontVariation.weight(weight), FontVariation.Setting("opsz", opsz)),
)

private fun inter(weight: Int) = Font(
    resId = R.font.inter,
    weight = FontWeight(weight),
    variationSettings = FontVariation.Settings(FontVariation.weight(weight)),
)

/** Newsreader at display optical size, for headings. */
val NewsreaderDisplay = FontFamily(
    newsreader(400, 36f), newsreader(500, 36f), newsreader(600, 36f), newsreader(400, 36f, italic = true),
)

/** Newsreader at text optical size, for book titles in small spaces. */
val NewsreaderText = FontFamily(
    newsreader(400, 14f), newsreader(500, 14f), newsreader(600, 14f), newsreader(400, 14f, italic = true),
)

val Inter = FontFamily(inter(400), inter(500), inter(600), inter(700))

private val BaseType = Typography()

private fun TextStyle.display(weight: FontWeight = FontWeight.SemiBold) =
    copy(fontFamily = NewsreaderDisplay, fontWeight = weight, letterSpacing = (-0.01).em)

private fun TextStyle.sans(weight: FontWeight? = null) =
    copy(fontFamily = Inter, fontWeight = weight ?: fontWeight)

private val LecturnType = Typography(
    displayLarge = BaseType.displayLarge.display(FontWeight.Normal),
    displayMedium = BaseType.displayMedium.display(FontWeight.Normal),
    displaySmall = BaseType.displaySmall.display(FontWeight.Normal),
    headlineLarge = BaseType.headlineLarge.display(),
    headlineMedium = BaseType.headlineMedium.display(),
    headlineSmall = BaseType.headlineSmall.display(),
    titleLarge = BaseType.titleLarge.display(),
    titleMedium = BaseType.titleMedium.sans(FontWeight.SemiBold),
    titleSmall = BaseType.titleSmall.sans(FontWeight.Medium),
    bodyLarge = BaseType.bodyLarge.sans(),
    bodyMedium = BaseType.bodyMedium.sans(),
    bodySmall = BaseType.bodySmall.sans(),
    labelLarge = BaseType.labelLarge.sans(FontWeight.Medium),
    labelMedium = BaseType.labelMedium.sans(FontWeight.Medium),
    labelSmall = BaseType.labelSmall.sans(FontWeight.SemiBold),
)

@Composable
fun LecturnTheme(
    dark: Boolean = isSystemInDarkTheme(),
    dynamic: Boolean = false,
    content: @Composable () -> Unit,
) {
    val colors = when {
        dynamic && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S -> {
            val ctx = LocalContext.current
            if (dark) dynamicDarkColorScheme(ctx) else dynamicLightColorScheme(ctx)
        }
        dark -> DarkColors
        else -> LightColors
    }
    MaterialTheme(colorScheme = colors, typography = LecturnType, content = content)
}
