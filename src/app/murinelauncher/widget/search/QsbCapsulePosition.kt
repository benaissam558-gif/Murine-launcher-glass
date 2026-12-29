package app.murinelauncher.widget.search

import com.android.launcher3.R

/**
 * Vertical placement option for the home screen search capsule.
 */
enum class QsbCapsulePosition(val labelRes: Int) {
    BELOW_ICONS(R.string.qsb_capsule_position_below),
    ABOVE_ICONS(R.string.qsb_capsule_position_above),
    TOP_OF_SCREEN(R.string.qsb_capsule_position_top)
}
