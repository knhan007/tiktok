package com.example.ui.theme

import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Shapes
import androidx.compose.material3.Typography
import androidx.compose.material3.darkColorScheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.font.FontFamily
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp

object AppColors {
    val Bg = Color(0xFF0D1117)
    val Surface = Color(0xFF161B22)
    val Surface2 = Color(0xFF1F2630)
    val Border = Color(0xFF2D3542)
    val Text = Color(0xFFE6EDF3)
    val Muted = Color(0xFF8B949E)

    val Green = Color(0xFF2ECC71)
    val GreenBtn = Color(0xFF27AE60)
    val GreenSoftBg = Color(0x292ECC71)
    val GreenBorder = Color(0x732ECC71)
    val GreenTime = Color(0xFF58D68D)

    val Blue = Color(0xFF54A0FF)
    val BlueBtn = Color(0xFF2980B9)
    val BlueStat = Color(0xFF3498DB)
    val BlueSoftBg = Color(0x2954A0FF)
    val ActiveChipBg = Color(0xFF1F3B5C)
    val LinkBlue = Color(0xFFA5D6FF)

    val Pink = Color(0xFFFF9FF3)
    val PinkSoftBg = Color(0x29FF9FF3)

    val Purple = Color(0xFFD2A8FF)

    val Amber = Color(0xFFF39C12)
    val AmberBtn = Color(0xFFC27803)
    val AmberText = Color(0xFFF5B041)
    val AmberSoftBg = Color(0x2EF39C12)

    val Red = Color(0xFFFF6B6B)
    val RedBtn = Color(0xFFC0392B)
    val RedSoftBg = Color(0x29FF6B6B)

    val OrangeBtn = Color(0xFFD35400)
    val Cyan = Color(0xFF79C0FF)
    val SkipGray = Color(0xFF95A5A6)
    val ProgGray = Color(0xFFBDC3C7)
    val ToastGreen = Color(0xFF238636)
}

private val TTCheckerDarkColorScheme = darkColorScheme(
    primary = AppColors.Blue,
    onPrimary = Color.White,
    primaryContainer = AppColors.ActiveChipBg,
    onPrimaryContainer = AppColors.Text,
    secondary = AppColors.Green,
    onSecondary = Color.White,
    secondaryContainer = AppColors.GreenSoftBg,
    onSecondaryContainer = AppColors.Green,
    tertiary = AppColors.Cyan,
    onTertiary = Color.Black,
    background = AppColors.Bg,
    onBackground = AppColors.Text,
    surface = AppColors.Surface,
    onSurface = AppColors.Text,
    surfaceVariant = AppColors.Surface2,
    onSurfaceVariant = AppColors.Muted,
    outline = AppColors.Border,
    outlineVariant = AppColors.Border,
    error = AppColors.Red,
    onError = Color.White
)

private val TTCheckerTypography = Typography(
    titleMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.ExtraBold,
        fontSize = 15.sp,
        lineHeight = 20.sp,
        letterSpacing = 0.3.sp,
        color = AppColors.Text
    ),
    titleSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 13.sp,
        lineHeight = 18.sp,
        color = AppColors.Text
    ),
    bodyMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 14.sp,
        lineHeight = 20.sp,
        color = AppColors.Text
    ),
    bodySmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Normal,
        fontSize = 12.sp,
        lineHeight = 16.sp,
        color = AppColors.Muted
    ),
    labelMedium = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.Bold,
        fontSize = 12.sp,
        lineHeight = 16.sp
    ),
    labelSmall = TextStyle(
        fontFamily = FontFamily.SansSerif,
        fontWeight = FontWeight.SemiBold,
        fontSize = 11.sp,
        lineHeight = 14.sp
    )
)

private val TTCheckerShapes = Shapes(
    small = RoundedCornerShape(8.dp),
    medium = RoundedCornerShape(10.dp),
    large = RoundedCornerShape(12.dp)
)

@Composable
fun TTCheckerTheme(content: @Composable () -> Unit) {
    MaterialTheme(
        colorScheme = TTCheckerDarkColorScheme,
        typography = TTCheckerTypography,
        shapes = TTCheckerShapes,
        content = content
    )
}
