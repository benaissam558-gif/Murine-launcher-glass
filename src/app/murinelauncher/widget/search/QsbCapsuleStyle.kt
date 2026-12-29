package app.murinelauncher.widget.search

import com.android.launcher3.R

/**
 * Visual backdrop style for the floating search capsule (drawer and home screen).
 */
enum class QsbCapsuleStyle(val labelRes: Int) {
    GLASS(R.string.qsb_capsule_style_glass),
    FROSTED(R.string.qsb_capsule_style_frosted),
    MATERIAL(R.string.qsb_capsule_style_material)
}
