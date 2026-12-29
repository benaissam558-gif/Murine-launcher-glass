package app.murinelauncher.widget.search

import android.content.Context
import android.graphics.Color
import com.android.launcher3.R
import com.android.launcher3.Utilities

/**
 * Preset solid surface colors for the floating search capsule when
 * [QsbCapsuleStyle.MATERIAL] is active.
 */
enum class QsbMaterialColor(val labelRes: Int, private val argb: Int?) {
    SYSTEM(R.string.qsb_material_color_system, null),
    OBSIDIAN(R.string.qsb_material_color_obsidian, Color.rgb(28, 30, 36)),
    SLATE(R.string.qsb_material_color_slate, Color.rgb(46, 58, 74)),
    OCEAN(R.string.qsb_material_color_ocean, Color.rgb(26, 75, 124)),
    EMERALD(R.string.qsb_material_color_emerald, Color.rgb(30, 82, 69)),
    BURGUNDY(R.string.qsb_material_color_burgundy, Color.rgb(94, 35, 52)),
    AMBER(R.string.qsb_material_color_amber, Color.rgb(110, 74, 22)),
    WHITE(R.string.qsb_material_color_white, Color.rgb(245, 246, 248));

    fun resolveColor(context: Context): Int {
        return argb ?: if (Utilities.isDarkTheme(context)) {
            Color.rgb(38, 40, 46)
        } else {
            Color.rgb(241, 243, 248)
        }
    }

    fun resolveContentColor(context: Context): Int {
        val bg = resolveColor(context)
        val luminance = (0.299 * Color.red(bg) + 0.587 * Color.green(bg) + 0.114 * Color.blue(bg)) / 255.0
        return if (luminance < 0.55) Color.WHITE else Color.rgb(28, 30, 34)
    }
}
