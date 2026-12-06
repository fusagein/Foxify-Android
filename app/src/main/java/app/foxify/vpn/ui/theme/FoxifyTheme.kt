package app.foxify.vpn.ui.theme

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.Font
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.sp
import app.foxify.vpn.R
import app.foxify.vpn.model.AppLanguage

object FoxifyColors {
    val Bg = Color(0xFF080808)
    val BgSurface = Color(0xFF161616)
    val BgElevated = Color(0xFF1F1F1F)
    val BgHover = Color(0xFF282828)
    val BorderSubtle = Color(0x14FFFFFF)
    val BorderStrong = Color(0x26FFFFFF)

    val TextPrimary = Color(0xFFF5F5F7)
    val TextSecondary = Color(0xFF8E8E93)
    val TextMuted = Color(0xFF5C5C60)

    val Accent = Color(0xFFFF6B00)
    val AccentLight = Color(0xFFFF8533)
    val AccentSubtle = Color(0x1FFF6B00)

    val Success = Color(0xFF30D158)
    val SuccessSubtle = Color(0x1F30D158)

    val Warning = Color(0xFFFFD60A)
    val WarningSubtle = Color(0x1FFFD60A)

    val Danger = Color(0xFFFF453A)
    val DangerSubtle = Color(0x1FFF453A)
}

val InterFontFamily = FontFamily(
    Font(R.font.inter_regular, FontWeight.Normal),
    Font(R.font.inter_medium, FontWeight.Medium),
    Font(R.font.inter_semibold, FontWeight.SemiBold),
    Font(R.font.inter_bold, FontWeight.Bold)
)

val VazirmatnFontFamily = FontFamily(
    Font(R.font.vazirmatn_regular, FontWeight.Normal),
    Font(R.font.vazirmatn_medium, FontWeight.Medium),
    Font(R.font.vazirmatn_semibold, FontWeight.SemiBold),
    Font(R.font.vazirmatn_bold, FontWeight.Bold),
    Font(R.font.vazirmatn_extrabold, FontWeight.ExtraBold)
)

private val FoxifyDarkColorScheme = darkColorScheme(
    primary = FoxifyColors.Accent,
    onPrimary = Color.White,
    secondary = FoxifyColors.AccentLight,
    background = FoxifyColors.Bg,
    surface = FoxifyColors.BgSurface,
    surfaceVariant = FoxifyColors.BgElevated,
    onBackground = FoxifyColors.TextPrimary,
    onSurface = FoxifyColors.TextPrimary,
    onSurfaceVariant = FoxifyColors.TextSecondary,
    error = FoxifyColors.Danger
)

@Composable
fun FoxifyTheme(
    language: AppLanguage,
    content: @Composable () -> Unit
) {
    val activeFont = if (language == AppLanguage.FA) VazirmatnFontFamily else InterFontFamily
    val layoutDirection = if (language.isRtl) LayoutDirection.Rtl else LayoutDirection.Ltr

    val typography = Typography(
        headlineLarge = TextStyle(
            fontFamily = activeFont,
            fontWeight = FontWeight.Bold,
            fontSize = 30.sp,
            lineHeight = 36.sp,
            color = FoxifyColors.TextPrimary
        ),
        headlineMedium = TextStyle(
            fontFamily = activeFont,
            fontWeight = FontWeight.Bold,
            fontSize = 24.sp,
            lineHeight = 30.sp,
            color = FoxifyColors.TextPrimary
        ),
        titleLarge = TextStyle(
            fontFamily = activeFont,
            fontWeight = FontWeight.SemiBold,
            fontSize = 18.sp,
            lineHeight = 24.sp,
            color = FoxifyColors.TextPrimary
        ),
        titleMedium = TextStyle(
            fontFamily = activeFont,
            fontWeight = FontWeight.SemiBold,
            fontSize = 15.sp,
            lineHeight = 20.sp,
            color = FoxifyColors.TextPrimary
        ),
        bodyLarge = TextStyle(
            fontFamily = activeFont,
            fontWeight = FontWeight.Normal,
            fontSize = 14.sp,
            lineHeight = 20.sp,
            color = FoxifyColors.TextPrimary
        ),
        bodyMedium = TextStyle(
            fontFamily = activeFont,
            fontWeight = FontWeight.Normal,
            fontSize = 13.sp,
            lineHeight = 18.sp,
            color = FoxifyColors.TextSecondary
        ),
        labelMedium = TextStyle(
            fontFamily = activeFont,
            fontWeight = FontWeight.Medium,
            fontSize = 12.sp,
            lineHeight = 16.sp,
            color = FoxifyColors.TextSecondary
        ),
        labelSmall = TextStyle(
            fontFamily = activeFont,
            fontWeight = FontWeight.Medium,
            fontSize = 11.sp,
            lineHeight = 14.sp,
            color = FoxifyColors.TextMuted
        )
    )

    CompositionLocalProvider(LocalLayoutDirection provides layoutDirection) {
        MaterialTheme(
            colorScheme = FoxifyDarkColorScheme,
            typography = typography,
            content = content
        )
    }
}
