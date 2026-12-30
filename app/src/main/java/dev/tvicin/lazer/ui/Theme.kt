package dev.tvicin.lazer.ui

import androidx.annotation.DrawableRes
import androidx.compose.material3.ColorScheme
import androidx.compose.material3.Icon
import androidx.compose.material3.LocalContentColor
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import dev.tvicin.lazer.R

val GoogleSans = FontFamily(
    Font(R.font.google_sans_regular, FontWeight.Normal),
    Font(R.font.google_sans_medium, FontWeight.Medium),
    Font(R.font.google_sans_semibold, FontWeight.SemiBold),
    Font(R.font.google_sans_bold, FontWeight.Bold),
)

private fun TextStyle.g() = copy(fontFamily = GoogleSans)

private val type = Typography().run {
    Typography(
        displayLarge.g(), displayMedium.g(), displaySmall.g(),
        headlineLarge.g(), headlineMedium.g(), headlineSmall.g(),
        titleLarge.g(), titleMedium.g(), titleSmall.g(),
        bodyLarge.g(), bodyMedium.g(), bodySmall.g(),
        labelLarge.g(), labelMedium.g(), labelSmall.g(),
    )
}

val GoogleDark = darkColorScheme(
    primary = Color(0xFFA8C7FA), onPrimary = Color(0xFF062E6F),
    primaryContainer = Color(0xFF0842A0), onPrimaryContainer = Color(0xFFD3E3FD),
    secondaryContainer = Color(0xFF004A77), onSecondaryContainer = Color(0xFFC2E7FF),
    background = Color(0xFF131314), onBackground = Color(0xFFE3E3E3),
    surface = Color(0xFF131314), onSurface = Color(0xFFE3E3E3),
    onSurfaceVariant = Color(0xFFC4C7C5), outline = Color(0xFF8E918F),
    outlineVariant = Color(0xFF444746),
    surfaceContainerLow = Color(0xFF1B1B1B), surfaceContainer = Color(0xFF1E1F20),
    surfaceContainerHigh = Color(0xFF282A2C), surfaceContainerHighest = Color(0xFF333537),
)

@Composable
fun AppTheme(colors: ColorScheme = GoogleDark, content: @Composable () -> Unit) =
    MaterialTheme(colorScheme = colors, typography = type, content = content)

@Composable
fun Sym(@DrawableRes id: Int, desc: String?, modifier: Modifier = Modifier, tint: Color = LocalContentColor.current) =
    Icon(painterResource(id), desc, modifier, tint)
