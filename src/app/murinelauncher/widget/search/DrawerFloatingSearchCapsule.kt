package app.murinelauncher.widget.search

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.LinearGradient
import android.graphics.Outline
import android.graphics.Paint
import android.graphics.Path
import android.graphics.RectF
import android.graphics.RenderNode
import android.graphics.Shader
import android.graphics.drawable.Drawable
import android.os.Build
import android.text.TextUtils
import android.util.AttributeSet
import android.util.TypedValue
import android.view.Gravity
import android.view.View
import android.view.ViewOutlineProvider
import android.view.animation.OvershootInterpolator
import android.widget.FrameLayout
import android.widget.ImageView
import android.widget.LinearLayout
import android.widget.TextView
import androidx.core.graphics.ColorUtils
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import app.murinelauncher.graphics.CapsuleBackdropHelper
import com.android.launcher3.LauncherPrefChangeListener
import com.android.launcher3.LauncherPrefs
import com.android.launcher3.R
import com.android.launcher3.Utilities
import java.lang.ref.WeakReference

/**
 * Floating search capsule for the app drawer, adapted from Flow-Tube/Flow's
 * collapsing floating bar geometry and Ever-Dialer's AGSL refraction shader.
 *
 * Layer architecture:
 * - Layer 1 ([BackdropSurfaceView]): Captures the live app-drawer RecyclerView
 *   underneath into a hardware [RenderNode] and applies strictly one of:
 *     * GLASS: AGSL RuntimeShader refraction + subtle blur inside capsule bounds.
 *     * FROSTED: Uniform RenderEffect.createBlurEffect inside capsule bounds.
 *     * MATERIAL: Solid opaque surface using [QsbMaterialColor] hiding icons underneath.
 * - Layer 2 ([contentRow]): Sibling foreground container holding the search icon
 *   and label. Guaranteed `setRenderEffect(null)` in all modes so text/icons stay sharp.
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

    private val backdropView: BackdropSurfaceView
    private val contentRow: LinearLayout
    private val searchIcon: ImageView
    private val searchLabel: TextView

    private var backdropSourceRef: WeakReference<View>? = null
    private var isCapturingBackdrop = false

    private var currentStyle: QsbCapsuleStyle = QsbCapsuleStyle.GLASS
    private var currentMaterialColor: QsbMaterialColor = QsbMaterialColor.SYSTEM
    private var currentAlphaFraction: Float = 1f

    private var expandFraction = 0f
    private var isExpanded = false
    private var morphAnimator: ValueAnimator? = null
    private val collapseRunnable = Runnable { setExpanded(false) }

    private val prefListener = LauncherPrefChangeListener { key ->
        when (key) {
            LauncherPrefs.QSB_CAPSULE_STYLE.sharedPrefKey,
            LauncherPrefs.QSB_MATERIAL_COLOR.sharedPrefKey,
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

        // Layer 1: Independent backdrop surface (GLASS / FROSTED / MATERIAL)
        backdropView = BackdropSurfaceView(context).apply {
            layoutParams = LayoutParams(LayoutParams.MATCH_PARENT, LayoutParams.MATCH_PARENT)
            setWillNotDraw(false)
        }
        addView(backdropView)

        // Layer 2: Independent foreground content (always crisp, setRenderEffect(null))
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

    /**
     * Registers the view drawn directly behind this floating capsule (e.g., the
     * active [com.android.launcher3.allapps.AllAppsRecyclerView]) so GLASS and
     * FROSTED modes can refract/blur live icons passing underneath.
     */
    fun setBackdropSource(source: View?) {
        if (source === this || source === backdropView) return
        val existing = backdropSourceRef?.get()
        if (existing !== source) {
            backdropSourceRef = if (source != null) WeakReference(source) else null
            backdropView.invalidate()
        }
    }

    /**
     * Requests a redraw of the backdrop layer (called during scrolling so
     * refracted/blurred icons update smoothly every frame).
     */
    fun invalidateBackdrop() {
        if (currentStyle != QsbCapsuleStyle.MATERIAL) {
            backdropView.invalidate()
        }
    }

    override fun onAttachedToWindow() {
        super.onAttachedToWindow()
        LauncherPrefs.get(context).addListener(
            prefListener,
            LauncherPrefs.QSB_CAPSULE_STYLE,
            LauncherPrefs.QSB_MATERIAL_COLOR,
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
            LauncherPrefs.QSB_MATERIAL_COLOR,
            LauncherPrefs.QSB_ALPHA
        )
    }

    override fun onSizeChanged(w: Int, h: Int, oldw: Int, oldh: Int) {
        super.onSizeChanged(w, h, oldw, oldh)
        if (w > 1 && h > 1) {
            backdropView.invalidate()
            CapsuleBackdropHelper.clearContentRenderEffect(contentRow)
        }
    }

    /**
     * Call from the app drawer RecyclerView scroll listener whenever `dy != 0`.
     */
    fun notifyScrolled(dy: Int) {
        if (dy == 0) return
        invalidateBackdrop()
        setExpanded(true)
        removeCallbacks(collapseRunnable)
        postDelayed(collapseRunnable, IDLE_COLLAPSE_DELAY_MS)
    }

    /**
     * Call when the drawer RecyclerView transitions to SCROLL_STATE_IDLE.
     */
    fun notifyScrollIdle() {
        invalidateBackdrop()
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

        val collapsedPad = (circleSizePx - iconSizePx) / 2
        val expandedPadStart = (16f * density).toInt()
        val padStart = (collapsedPad + (expandedPadStart - collapsedPad) * clamped).toInt()
        val padEnd = (collapsedPad + ((16f * density).toInt() - collapsedPad) * clamped).toInt()
        contentRow.setPadding(padStart, 0, padEnd, 0)

        val labelAlpha = ((clamped - 0.35f) / 0.65f).coerceIn(0f, 1f)
        searchLabel.alpha = labelAlpha
        searchLabel.visibility = if (clamped > 0.08f) View.VISIBLE else View.GONE

        CapsuleBackdropHelper.clearContentRenderEffect(contentRow)
        backdropView.invalidate()
    }

    fun applyBackdropStyle() {
        currentStyle = LauncherPrefs.QSB_CAPSULE_STYLE.get(context)
        currentMaterialColor = LauncherPrefs.QSB_MATERIAL_COLOR.get(context)
        currentAlphaFraction = (LauncherPrefs.QSB_ALPHA.get(context) / 100f).coerceIn(0f, 1f)

        val isDark = Utilities.isDarkTheme(context)
        val fgColor = if (currentStyle == QsbCapsuleStyle.MATERIAL) {
            currentMaterialColor.resolveContentColor(context)
        } else {
            if (isDark) Color.WHITE else Color.rgb(28, 30, 34)
        }
        searchIcon.setColorFilter(fgColor)
        searchLabel.setTextColor(fgColor)

        // Guarantee foreground text and search icon stay razor-sharp with no RenderEffect
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            searchIcon.setRenderEffect(null)
            searchLabel.setRenderEffect(null)
            contentRow.setRenderEffect(null)
            backdropView.setRenderEffect(null)
        }
        CapsuleBackdropHelper.clearContentRenderEffect(contentRow)
        backdropView.invalidate()
    }

    /**
     * Dedicated backdrop drawing layer. Captures the live pixels of [backdropSourceRef]
     * into a hardware [RenderNode] and applies AGSL refraction (GLASS), uniform blur
     * (FROSTED), or draws a solid opaque surface (MATERIAL) strictly inside the
     * rounded capsule/circle clip path.
     */
    private inner class BackdropSurfaceView(context: Context) : View(context) {
        private val clipPath = Path()
        private val boundsRect = RectF()
        private val tintPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
            style = Paint.Style.STROKE
        }
        private val sheenPaint = Paint(Paint.ANTI_ALIAS_FLAG)
        private val selfLoc = IntArray(2)
        private val srcLoc = IntArray(2)

        private var backdropNode: RenderNode? =
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) RenderNode("CapsuleBackdrop") else null

        private var lastRimWidth = 0f
        private var lastRimHeight = 0f

        override fun onDraw(canvas: Canvas) {
            val w = width.toFloat()
            val h = height.toFloat()
            if (w <= 1f || h <= 1f) return

            val radius = minOf(cornerRadiusPx, minOf(w, h) * 0.5f)
            boundsRect.set(0f, 0f, w, h)
            clipPath.reset()
            clipPath.addRoundRect(boundsRect, radius, radius, Path.Direction.CW)

            val isDark = Utilities.isDarkTheme(context)

            val saveCount = canvas.save()
            canvas.clipPath(clipPath)

            when (currentStyle) {
                QsbCapsuleStyle.MATERIAL -> {
                    // Solid opaque surface: completely hides icons passing underneath
                    tintPaint.style = Paint.Style.FILL
                    tintPaint.color = ColorUtils.setAlphaComponent(
                        currentMaterialColor.resolveColor(context),
                        255
                    )
                    canvas.drawRect(boundsRect, tintPaint)

                    rimPaint.strokeWidth = maxOf(1f, 1f * density)
                    rimPaint.shader = null
                    rimPaint.color = ColorUtils.setAlphaComponent(
                        if (isDark) Color.WHITE else Color.BLACK,
                        if (isDark) 32 else 22
                    )
                    val inset = rimPaint.strokeWidth * 0.5f
                    canvas.drawRoundRect(
                        inset, inset, w - inset, h - inset,
                        radius, radius, rimPaint
                    )
                }

                QsbCapsuleStyle.FROSTED -> {
                    val captured = drawLiveBackdropNode(canvas, w, h, radius, isGlass = false)
                    val base = if (isDark) Color.rgb(28, 30, 36) else Color.rgb(244, 246, 250)
                    val tintAlpha = if (captured) {
                        ((if (isDark) 0.50f else 0.56f) * currentAlphaFraction * 255f)
                    } else {
                        ((if (isDark) 0.72f else 0.78f) * currentAlphaFraction * 255f)
                    }.toInt().coerceIn(0, 255)
                    tintPaint.style = Paint.Style.FILL
                    tintPaint.color = ColorUtils.setAlphaComponent(base, tintAlpha)
                    canvas.drawRect(boundsRect, tintPaint)

                    rimPaint.strokeWidth = maxOf(1f, 1f * density)
                    rimPaint.shader = null
                    rimPaint.color = ColorUtils.setAlphaComponent(
                        if (isDark) Color.WHITE else Color.BLACK,
                        if (isDark) 52 else 26
                    )
                    val inset = rimPaint.strokeWidth * 0.5f
                    canvas.drawRoundRect(
                        inset, inset, w - inset, h - inset,
                        radius, radius, rimPaint
                    )
                }

                QsbCapsuleStyle.GLASS -> {
                    val captured = drawLiveBackdropNode(canvas, w, h, radius, isGlass = true)
                    val base = if (isDark) Color.rgb(24, 30, 42) else Color.rgb(245, 250, 255)
                    val tintAlpha = if (captured) {
                        ((if (isDark) 0.24f else 0.28f) * currentAlphaFraction * 255f)
                    } else {
                        ((if (isDark) 0.52f else 0.58f) * currentAlphaFraction * 255f)
                    }.toInt().coerceIn(0, 255)
                    tintPaint.style = Paint.Style.FILL
                    tintPaint.color = ColorUtils.setAlphaComponent(base, tintAlpha)
                    canvas.drawRect(boundsRect, tintPaint)

                    // Subtle diagonal liquid-glass sheen highlight
                    if (lastRimWidth != w || lastRimHeight != h || sheenPaint.shader == null) {
                        sheenPaint.shader = LinearGradient(
                            0f, 0f, w, h,
                            intArrayOf(
                                ColorUtils.setAlphaComponent(Color.WHITE, if (isDark) 56 else 110),
                                ColorUtils.setAlphaComponent(Color.WHITE, 0),
                                ColorUtils.setAlphaComponent(Color.WHITE, if (isDark) 32 else 72)
                            ),
                            floatArrayOf(0f, 0.48f, 1f),
                            Shader.TileMode.CLAMP
                        )
                        lastRimWidth = w
                        lastRimHeight = h
                    }
                    canvas.drawRect(boundsRect, sheenPaint)

                    // Crisp luminous glass rim border
                    rimPaint.strokeWidth = maxOf(1.25f, 1.4f * density)
                    rimPaint.shader = LinearGradient(
                        0f, 0f, 0f, h,
                        intArrayOf(
                            ColorUtils.setAlphaComponent(Color.WHITE, if (isDark) 140 else 210),
                            ColorUtils.setAlphaComponent(Color.WHITE, if (isDark) 50 else 90),
                            ColorUtils.setAlphaComponent(Color.WHITE, if (isDark) 110 else 175)
                        ),
                        floatArrayOf(0f, 0.5f, 1f),
                        Shader.TileMode.CLAMP
                    )
                    val inset = rimPaint.strokeWidth * 0.5f
                    canvas.drawRoundRect(
                        inset, inset, w - inset, h - inset,
                        radius, radius, rimPaint
                    )
                }
            }

            canvas.restoreToCount(saveCount)
        }

        private fun drawLiveBackdropNode(
            canvas: Canvas,
            w: Float,
            h: Float,
            radius: Float,
            isGlass: Boolean
        ): Boolean {
            if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return false
            if (!canvas.isHardwareAccelerated) return false
            if (isCapturingBackdrop) return false
            val source = backdropSourceRef?.get() ?: return false
            if (!source.isAttachedToWindow || source.width <= 0 || source.height <= 0) return false
            val node = backdropNode ?: return false

            return try {
                isCapturingBackdrop = true
                getLocationInWindow(selfLoc)
                source.getLocationInWindow(srcLoc)
                val dx = (srcLoc[0] - selfLoc[0]).toFloat()
                val dy = (srcLoc[1] - selfLoc[1]).toFloat()

                val iw = w.toInt().coerceAtLeast(1)
                val ih = h.toInt().coerceAtLeast(1)
                node.setPosition(0, 0, iw, ih)
                node.clipToBounds = true

                val recCanvas = node.beginRecording(iw, ih)
                recCanvas.translate(dx, dy)
                source.draw(recCanvas)
                node.endRecording()

                val effect = if (isGlass) {
                    CapsuleBackdropHelper.buildGlassRefractionEffect(w, h, radius, density)
                } else {
                    CapsuleBackdropHelper.buildFrostedBlurEffect(density)
                }
                node.setRenderEffect(effect)
                canvas.drawRenderNode(node)
                true
            } catch (_: Throwable) {
                false
            } finally {
                isCapturingBackdrop = false
            }
        }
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
