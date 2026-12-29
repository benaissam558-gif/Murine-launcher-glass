package app.murinelauncher.widget.search

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Color
import android.graphics.Outline
import android.graphics.drawable.Drawable
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.WindowInsets
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.murinelauncher.graphics.CapsuleBackdropHelper
import com.android.launcher3.LauncherPrefChangeListener
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.R
import com.android.launcher3.Utilities

/**
 * Floating search capsule for the app drawer, adapted from Flow-Tube/Flow's
 * collapsing floating bar geometry.
 *
 * - Always anchored to BOTTOM | RIGHT inside an explicit LTR host container.
 * - Applies navigationBars + IME bottom insets cleanly.
 * - Separates backdrop layer (GLASS / FROSTED / MATERIAL) from foreground
 *   icon/text layer (always `setRenderEffect(null)`).
 * - Morphs between a circular search button (idle) and an expanded capsule
 *   (scrolling up or down).
 */
class DrawerFloatingSearchCapsule @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
    defStyleAttr: Int = 0
) : FrameLayout(context, attrs, defStyleAttr) {

    private val density = context.resources.displayMetrics.density
    private val circleSizePx = (56f * density).toInt()
    private val expandedWidthPx = (196f * density).toInt()
    private val iconSizePx = (24f * density).toInt()
    private val cornerRadiusPx = circleSizePx / 2f

    private val backdropView: View
    private val contentRow: LinearLayout
    private val searchIcon: ImageView
    private val searchLabel: TextView

    private var expandFraction = 0f
    private var isExpanded = false
    private var morphAnimator: ValueAnimator? = null
    private val collapseRunnable = Runnable { setExpanded(false) }

    private val prefListener = LauncherPrefChangeListener { key ->
        when (key) {
            LauncherPrefs.QSB_CAPSULE_STYLE.sharedPrefKey,
            LauncherPrefs.QSB_ALPHA.sharedPrefKey -> post { applyBackdropStyle() }
        }
    }

    init {
        layoutDirection = View.LAYOUT_DIRECTION_LTR
        clipChildren = false
        clipToPadding = false
        isClickable = true
        isFocusable = true
        elevation = 8f * density

        outlineProvider = object : ViewOutlineProvider() {
            override fun getOutline(view: View, outline: Outline) {
                outline.setRoundRect(0, 0, view.width, view.height, view.height / 2f)
            }
        }
        clipToOutline = true

        // Layer 1: Backdrop (receives AGSL GLASS refraction / FROSTED blur / MATERIAL solid)
        backdropView = View(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            clipToOutline = true
            outlineProvider = object : ViewOutlineProvider() {
                override fun getOutline(view: View, outline: Outline) {
                    outline.setRoundRect(0, 0, view.width, view.height, view.height / 2f)
                }
            }
        }
        addView(backdropView)

        // Layer 2: Foreground content (never blurred or refracted)
        contentRow = LinearLayout(context).apply {
            layoutDirection = View.LAYOUT_DIRECTION_LTR
            orientation = LinearLayout.HORIZONTAL
            gravity = Gravity.CENTER_VERTICAL
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
        }

        val iconDrawable: Drawable? = context.getDrawable(R.drawable.ic_allapps_search)
        val isDark = Utilities.isDarkTheme(context)
        val tintColor = if (isDark) Color.WHITE else Color.rgb(28, 30, 34)

        searchIcon = ImageView(context).apply {
            setImageDrawable(iconDrawable)
            setColorFilter(tintColor)
            scaleType = ImageView.ScaleType.CENTER_INSIDE
            contentDescription = context.getString(R.string.murine_search_button_desc)
            layoutParams = LinearLayout.LayoutParams(iconSizePx, iconSizePx)
        }

        searchLabel = TextView(context).apply {
            text = context.getString(R.string.all_apps_search_bar_hint)
            setTextColor(tintColor)
            setTextSize(TypedValue.COMPLEX_UNIT_SP, 15f)
            maxLines = 1
            ellipsize = TextUtils.TruncateAt.END
            alpha = 0f
            visibility = View.GONE
            layoutParams = LinearLayout.LayoutParams(
                0,
                LayoutParams.WRAP_CONTENT,
                1f
            ).apply {
                marginStart = (10f * density).toInt()
            }
        }

        contentRow.addView(searchIcon)
        contentRow.addView(searchLabel)
        addView(contentRow)

        updateGeometry(0f)
        applyBackdropStyle()
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        LauncherPrefs.get(context).addListener(
            prefListener,
            LauncherPrefs.QSB_CAPSULE_STYLE,
            LauncherPrefs.QSB_ALPHA
        )
        applyBackdropStyle()
    }

    override fun onDetachedFromWindow() {
        super.onDetachedFromWindow()
        removeCallbacks(collapseRunnable)
        morphAnimator?.cancel()
        LauncherPrefs.get(context).removeListener(
            prefListener,
            LauncherPrefs.QSB_CAPSULE_STYLE,
            LauncherPrefs.QSB_ALPHA
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 1 && h > 1) {
            applyBackdropStyle()
        }
    }

    /**
     * Call from the app drawer RecyclerView scroll listener whenever `dy != 0`.
     */
    fun notifyScrolled(dy: Int) {
        if (dy == 0) return
        setExpanded(true)
        removeCallbacks(collapseRunnable)
        postDelayed(collapseRunnable, IDLE_COLLAPSE_DELAY_MS)
    }

    /**
     * Call when the drawer RecyclerView transitions to SCROLL_STATE_IDLE.
     */
    fun notifyScrollIdle() {
        removeCallbacks(collapseRunnable)
        postDelayed(collapseRunnable, IDLE_COLLAPSE_DELAY_MS)
    }

    /**
     * Immediately expand or collapse the capsule using a spring-like transition.
     */
    fun setExpanded(expanded: Boolean) {
        if (isExpanded == expanded) return
        isExpanded = expanded
        morphAnimator?.cancel()
        val target = if (expanded) 1f else 0f
        morphAnimator = ValueAnimator.ofFloat(expandFraction, target).apply {
            duration = if (expanded) EXPAND_DURATION_MS else COLLAPSE_DURATION_MS
            interpolator = if (expanded) OvershootInterpolator(0.9f) else OvershootInterpolator(0.4f)
            addUpdateListener { anim ->
                updateGeometry(anim.animatedValue as Float)
            }
            start()
        }
    }

    private fun updateGeometry(fraction: Float) {
        expandFraction = fraction
        val clamped = fraction.coerceIn(0f, 1f)
        val widthPx = (circleSizePx + (expandedWidthPx - circleSizePx) * fraction).toInt()
            .coerceAtLeast(circleSizePx)

        val lp = layoutParams
        if (lp != null) {
            lp.width = widthPx
            lp.height = circleSizePx
            layoutParams = lp
        }

        // Center icon cleanly when collapsed; left-align with padding when expanded
        val collapsedPad = (circleSizePx - iconSizePx) / 2
        val expandedPadStart = (16f * density).toInt()
        val padStart = (collapsedPad + (expandedPadStart - collapsedPad) * clamped).toInt()
        val padEnd = (collapsedPad + ((16f * density).toInt() - collapsedPad) * clamped).toInt()
        contentRow.setPadding(padStart, 0, padEnd, 0)

        val labelAlpha = ((clamped - 0.35f) / 0.65f).coerceIn(0f, 1f)
        searchLabel.alpha = labelAlpha
        searchLabel.visibility = if (clamped > 0.08f) View.VISIBLE else View.GONE

        CapsuleBackdropHelper.clearContentRenderEffect(contentRow)
    }

    fun applyBackdropStyle() {
        val style = LauncherPrefs.QSB_CAPSULE_STYLE.get(context)
        val alpha = LauncherPrefs.QSB_ALPHA.get(context) / 100f
        CapsuleBackdropHelper.applyStyle(
            context = context,
            backdropView = backdropView,
            contentView = contentRow,
            style = style,
            cornerRadiusPx = cornerRadiusPx,
            alphaFraction = alpha
        )
    }

    companion object {
        private const val IDLE_COLLAPSE_DELAY_MS = 1800L
        private const val EXPAND_DURATION_MS = 320L
        private const val COLLAPSE_DURATION_MS = 280L

        /**
         * Wraps [capsule] in a full-screen LTR host overlay pinned to BOTTOM | RIGHT
         * with navigationBarsPadding() and imePadding() applied.
         */
        @JvmStatic
        fun createBottomRightHost(context: Context, capsule: DrawerFloatingSearchCapsule): FrameLayout {
            val density = context.resources.displayMetrics.density
            val baseMargin = (16f * density).toInt()

            val host = FrameLayout(context).apply {
                layoutDirection = View.LAYOUT_DIRECTION_LTR
                clipChildren = false
                clipToPadding = false
                isClickable = false
                isFocusable = false
                layoutParams = FrameLayout.LayoutParams(
                    FrameLayout.LayoutParams.MATCH_PARENT,
                    FrameLayout.LayoutParams.MATCH_PARENT
                )
            }

            val capsuleLp = LayoutParams(
                capsule.circleSizePx,
                capsule.circleSizePx,
                Gravity.BOTTOM or Gravity.RIGHT
            ).apply {
                rightMargin = baseMargin
                bottomMargin = baseMargin
            }
            host.addView(capsule, capsuleLp)

            ViewCompat.setOnApplyWindowInsetsListener(host) { v, insets ->
                val navInsets = insets.getInsets(WindowInsetsCompat.Type.navigationBars())
                val imeInsets = insets.getInsets(WindowInsetsCompat.Type.ime())
                val bottomInset = maxOf(navInsets.bottom, imeInsets.bottom)
                v.setPadding(
                    navInsets.left,
                    0,
                    navInsets.right,
                    bottomInset
                )
                insets
            }
            host.requestApplyInsets()
            return host
        }
    }
}
