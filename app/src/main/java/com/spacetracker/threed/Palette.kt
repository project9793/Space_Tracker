package com.spacetracker.threed

/** Colour themes the user can switch between. */
enum class AppTheme(val key: String) {
    DARK("dark"),
    LIGHT("light"),
    BLUE("blue"),
    GREEN("green");

    companion object {
        fun fromKey(key: String?): AppTheme = entries.firstOrNull { it.key == key } ?: DARK
    }
}

/**
 * One theme's colours. Kept in code (not in resources) so a switch can be applied
 * to the live views and to the GL renderer without recreating the activity.
 */
class Palette(
    val space: Int,          // renderer background
    val surface: Int,        // top bar / bottom sheet
    val surfaceAlt: Int,     // cards, chips, buttons
    val stroke: Int,
    val textPrimary: Int,
    val textSecondary: Int,
    val accent: Int,
    val onAccent: Int,
    val glow: FloatArray,    // atmosphere colour (rgb 0..1)
    val star: FloatArray,
    val light: Boolean
)

fun paletteFor(theme: AppTheme): Palette = when (theme) {
    AppTheme.DARK -> Palette(
        space = 0xFF05070F.toInt(),
        surface = 0xE6040A14.toInt(),
        surfaceAlt = 0xCC101B30.toInt(),
        stroke = 0xFF2A3A5A.toInt(),
        textPrimary = 0xFFFFFFFF.toInt(),
        textSecondary = 0xFF91A0BD.toInt(),
        accent = 0xFF00D4FF.toInt(),
        onAccent = 0xFF04121F.toInt(),
        glow = floatArrayOf(0.18f, 0.55f, 1.0f),
        star = floatArrayOf(0.85f, 0.90f, 1.0f),
        light = false
    )

    AppTheme.LIGHT -> Palette(
        space = 0xFFE9EFF7.toInt(),
        surface = 0xF2FFFFFF.toInt(),
        surfaceAlt = 0xFFE2EAF5.toInt(),
        stroke = 0xFFB9C7DA.toInt(),
        textPrimary = 0xFF0B1A2B.toInt(),
        textSecondary = 0xFF5A6B85.toInt(),
        accent = 0xFF0A6CE0.toInt(),
        onAccent = 0xFFFFFFFF.toInt(),
        glow = floatArrayOf(0.30f, 0.55f, 1.0f),
        star = floatArrayOf(0.45f, 0.52f, 0.62f),
        light = true
    )

    AppTheme.BLUE -> Palette(
        space = 0xFF020B1E.toInt(),
        surface = 0xE6102244.toInt(),
        surfaceAlt = 0xCC0E2A50.toInt(),
        stroke = 0xFF2A4B7C.toInt(),
        textPrimary = 0xFFEAF4FF.toInt(),
        textSecondary = 0xFF8FB3D9.toInt(),
        accent = 0xFF38BDF8.toInt(),
        onAccent = 0xFF04121F.toInt(),
        glow = floatArrayOf(0.15f, 0.45f, 1.0f),
        star = floatArrayOf(0.80f, 0.90f, 1.0f),
        light = false
    )

    AppTheme.GREEN -> Palette(
        space = 0xFF04120C.toInt(),
        surface = 0xE60A2018.toInt(),
        surfaceAlt = 0xCC123024.toInt(),
        stroke = 0xFF2A5A44.toInt(),
        textPrimary = 0xFFE8FFF3.toInt(),
        textSecondary = 0xFF86B9A2.toInt(),
        accent = 0xFF34D399.toInt(),
        onAccent = 0xFF04121F.toInt(),
        glow = floatArrayOf(0.15f, 0.70f, 0.45f),
        star = floatArrayOf(0.82f, 1.0f, 0.90f),
        light = false
    )
}
