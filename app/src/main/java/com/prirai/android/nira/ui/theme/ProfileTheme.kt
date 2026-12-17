package com.prirai.android.nira.ui.theme

import android.content.Context
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.core.graphics.ColorUtils
import com.prirai.android.nira.browser.profile.BrowserProfile
import com.prirai.android.nira.browser.profile.ProfileManager
import com.prirai.android.nira.browser.profile.profileIconTint

/**
 * Profile-driven theming: the active profile's colours tint the base palette the way private
 * mode swaps it for purple. Profiles with no secondary colour and a neutral icon colour leave the theme untouched.
 */
object ProfileTheme {
    private const val MIN_SATURATION = 0.04f

    /** The hue that tints the theme for [profile], or null when the profile is neutral. */
    fun seedOf(profile: BrowserProfile): Int? {
        // The pair's background colour always applies, even a neutral one; the icon colour only
        // tints when it has a hue (plain white would just wash the theme out).
        if (profile.secondaryColor != 0) return profile.secondaryColor
        return profile.color.takeIf { it != 0 && saturation(it) >= MIN_SATURATION }
    }

    /** Private browsing is themed like a profile whose colour pair is the private purple. */
    val PRIVATE: BrowserProfile get() = PRIVATE_PROFILE
    private val PRIVATE_PROFILE = BrowserProfile(
        id = "private",
        name = "Private",
        color = com.prirai.android.nira.theme.ColorConstants.PrivateMode.PURPLE,
        secondaryColor = com.prirai.android.nira.theme.ColorConstants.PrivateMode.PURPLE,
    )

    /** The profile whose colours currently theme the UI: the private pseudo-profile or the active one. */
    fun themeProfile(manager: ProfileManager): BrowserProfile =
        if (manager.isPrivateMode()) PRIVATE_PROFILE else manager.getActiveProfile()

    /** Seed colour of what is currently being browsed; null for neutral profiles. */
    fun activeSeed(context: Context): Int? =
        seedOf(themeProfile(ProfileManager.getInstance(context)))

    /** [base] pulled toward the active profile's colour; unchanged for private/neutral. */
    fun tintedForActive(context: Context, base: Int, amount: Float): Int =
        activeSeed(context)?.let { tint(base, it, amount) } ?: base

    /** Rounded URL-pill fill for the address bar, tinted for the active profile. */
    fun urlPillDrawable(context: Context): android.graphics.drawable.Drawable {
        val high = com.prirai.android.nira.theme.ColorConstants.getColorFromAttr(
            context,
            com.google.android.material.R.attr.colorSurfaceContainerHighest,
            android.graphics.Color.GRAY
        )
        val dark = ColorUtils.calculateLuminance(
            com.prirai.android.nira.theme.ThemeManager.getToolbarBackgroundColor(context, true, 3f)
        ) < 0.5
        // Lighter than the toolbar behind it so the field stands apart.
        val base = if (dark) {
            ColorUtils.blendARGB(high, android.graphics.Color.WHITE, 0.10f)
        } else {
            com.prirai.android.nira.theme.ColorConstants.getColorFromAttr(
                context,
                com.google.android.material.R.attr.colorSurfaceContainerLowest,
                android.graphics.Color.WHITE
            )
        }
        val density = context.resources.displayMetrics.density
        // Stronger fill plus a thin outline in the profile's own colour, so the
        // address bar says which profile is active even on muted palettes.
        val profile = themeProfile(ProfileManager.getInstance(context))
        val accent = profile.color.takeIf { it != 0 && saturation(it) >= MIN_SATURATION } ?: seedOf(profile)
        return android.graphics.drawable.GradientDrawable().apply {
            setColor(tintedForActive(context, base, 0.24f))
            cornerRadius = 8f * density
            accent?.let { setStroke((1.5f * density).toInt(), (it and 0x00FFFFFF) or (0xB3 shl 24)) }
        }
    }

    /** Blends [seed] into [base] by [amount] (0..1), keeping the result opaque. */
    fun tint(base: Int, seed: Int, amount: Float): Int =
        ColorUtils.blendARGB(base, seed or (0xFF shl 24), amount) or (0xFF shl 24)

    private fun saturation(color: Int): Float {
        val hsv = FloatArray(3)
        android.graphics.Color.colorToHSV(color, hsv)
        return hsv[1]
    }
}

/** Returns this scheme with surfaces and accents pulled toward the profile's colour. */
fun ColorScheme.tintedForProfile(profile: BrowserProfile): ColorScheme {
    val seed = ProfileTheme.seedOf(profile) ?: return this
    fun surface(base: Color, amount: Float) = Color(ProfileTheme.tint(base.toArgb(), seed, amount))

    val tintedSurface = surface(surface, 0.10f)
    val accentSource = if (profile.color != 0 && ProfileTheme.seedOf(profile.copy(secondaryColor = 0)) != null) {
        Color(profile.color)
    } else {
        Color(seed)
    }
    val accent = profileIconTint(accentSource, tintedSurface)
    val container = surface(surface, 0.28f)
    fun on(bg: Color) = if (androidx.core.graphics.ColorUtils.calculateLuminance(bg.toArgb()) > 0.5) Color.Black else Color.White

    return copy(
        primary = accent,
        onPrimary = on(accent),
        primaryContainer = container,
        onPrimaryContainer = on(container),
        secondaryContainer = container,
        onSecondaryContainer = on(container),
        background = tintedSurface,
        surface = tintedSurface,
        surfaceVariant = surface(surfaceVariant, 0.14f),
        surfaceContainerLowest = surface(surfaceContainerLowest, 0.06f),
        surfaceContainerLow = surface(surfaceContainerLow, 0.10f),
        surfaceContainer = surface(surfaceContainer, 0.14f),
        surfaceContainerHigh = surface(surfaceContainerHigh, 0.18f),
        surfaceContainerHighest = surface(surfaceContainerHighest, 0.22f),
    )
}
