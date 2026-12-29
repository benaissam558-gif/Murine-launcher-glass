package app.murinelauncher.graphics

import android.content.Context
import android.graphics.Color
import android.graphics.RenderEffect
import android.graphics.RuntimeShader
import android.graphics.Shader
import android.graphics.drawable.GradientDrawable
import android.os.Build
import android.view.View
import android.view.ViewGroup
import androidx.core.graphics.ColorUtils
import app.murinelauncher.widget.search.QsbCapsuleStyle
import com.android.launcher3.Utilities

/**
 * Applies GLASS (AGSL rounded-rect refraction adapted from Ever-Dialer),
 * FROSTED (uniform RenderEffect blur), or MATERIAL (solid opaque surface)
 * strictly to a background view while guaranteeing text/icon content views
 * have no RenderEffect applied.
 */
object CapsuleBackdropHelper {

    private const val ROUNDED_RECT_SDF = """
        float radiusAt(float2 coord, float4 radii) {
            if (coord.x >= 0.0) {
                if (coord.y <= 0.0) return radii.y;
                else return radii.z;
            } else {
                if (coord.y <= 0.0) return radii.x;
                else return radii.w;
            }
        }

        float sdRoundedRect(float2 coord, float2 halfSize, float radius) {
            float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
            float outside = length(max(cornerCoord, 0.0)) - radius;
            float inside = min(max(cornerCoord.x, cornerCoord.y), 0.0);
            return outside + inside;
        }

        float2 gradSdRoundedRect(float2 coord, float2 halfSize, float radius) {
            float2 cornerCoord = abs(coord) - (halfSize - float2(radius));
            if (cornerCoord.x >= 0.0 || cornerCoord.y >= 0.0) {
                return sign(coord) * normalize(max(cornerCoord, 0.0) + float2(0.0001));
            } else {
                float gradX = step(cornerCoord.y, cornerCoord.x);
                return sign(coord) * float2(gradX, 1.0 - gradX);
            }
        }
    """

    private const val GLASS_REFRACTION_SHADER = """
        uniform shader content;
        uniform float2 size;
        uniform float2 offset;
        uniform float4 cornerRadii;
        uniform float refractionHeight;
        uniform float refractionAmount;
        uniform float depthEffect;

        $ROUNDED_RECT_SDF

        float circleMap(float x) {
            return 1.0 - sqrt(max(0.0, 1.0 - x * x));
        }

        half4 main(float2 coord) {
            float2 halfSize = max(size * 0.5, float2(1.0));
            float2 centeredCoord = (coord + offset) - halfSize;
            float radius = radiusAt(coord, cornerRadii);

            float sd = sdRoundedRect(centeredCoord, halfSize, radius);
            if (-sd >= refractionHeight) {
                return content.eval(coord);
            }
            sd = min(sd, 0.0);

            float t = clamp(1.0 - (-sd / max(refractionHeight, 1.0)), 0.0, 1.0);
            float d = circleMap(t) * refractionAmount;
            float gradRadius = min(radius * 1.5, min(halfSize.x, halfSize.y));
            float2 centeredDir = length(centeredCoord) > 0.001 ? normalize(centeredCoord) : float2(0.0, 1.0);
            float2 grad = gradSdRoundedRect(centeredCoord, halfSize, gradRadius) + depthEffect * centeredDir;
            float gradLen = length(grad);
            if (gradLen > 0.001) {
                grad = grad / gradLen;
            }
            return content.eval(coord + d * grad);
        }
    """

    private var cachedRefractionShader: RuntimeShader? = null

    /**
     * Recursively clears any RenderEffect on the foreground content view tree
     * so text and icons always render crisply without blur or refraction.
     */
    @JvmStatic
    fun clearContentRenderEffect(view: View?) {
        if (view == null || Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return
        view.setRenderEffect(null)
        if (view is ViewGroup) {
            for (i in 0 until view.childCount) {
                clearContentRenderEffect(view.getChildAt(i))
            }
        }
    }

    /**
     * Builds the AGSL rounded-rect refraction RenderEffect adapted from Ever-Dialer
     * for use on a backdrop `RenderNode` (API 33+), falling back to a soft blur on API 31–32.
     */
    @JvmStatic
    fun buildGlassRefractionEffect(
        width: Float,
        height: Float,
        cornerRadiusPx: Float,
        density: Float
    ): RenderEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        if (width <= 1f || height <= 1f) return null
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            try {
                val shader = cachedRefractionShader ?: RuntimeShader(GLASS_REFRACTION_SHADER).also {
                    cachedRefractionShader = it
                }
                val maxR = minOf(width, height) * 0.5f
                val r = cornerRadiusPx.coerceIn(0f, maxR)
                val refractionHeight = (minOf(width, height) * 0.45f).coerceAtLeast(10f * density)
                val refractionAmount = -(16f * density)
                shader.setFloatUniform("size", width, height)
                shader.setFloatUniform("offset", 0f, 0f)
                shader.setFloatUniform("cornerRadii", r, r, r, r)
                shader.setFloatUniform("refractionHeight", refractionHeight)
                shader.setFloatUniform("refractionAmount", refractionAmount)
                shader.setFloatUniform("depthEffect", 0.42f)

                val refractionEffect = RenderEffect.createRuntimeShaderEffect(shader, "content")
                val subtleBlurPx = 3.5f * density
                val subtleBlur = RenderEffect.createBlurEffect(
                    subtleBlurPx, subtleBlurPx, Shader.TileMode.CLAMP
                )
                return RenderEffect.createChainEffect(refractionEffect, subtleBlur)
            } catch (_: Throwable) {
                // Fall back to RenderEffect blur if RuntimeShader fails on a vendor GPU.
            }
        }
        val blurPx = 12f * density
        return RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP)
    }

    /**
     * Builds a uniform soft frosted blur RenderEffect for a backdrop `RenderNode` (API 31+).
     */
    @JvmStatic
    fun buildFrostedBlurEffect(density: Float): RenderEffect? {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.S) return null
        val blurPx = 22f * density
        return RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP)
    }

    /**
     * Applies the selected [QsbCapsuleStyle] to [backdropView] only, leaving
     * [contentView] untouched with `setRenderEffect(null)`.
     */
    @JvmStatic
    @JvmOverloads
    fun applyStyle(
        context: Context,
        backdropView: View,
        contentView: View?,
        style: QsbCapsuleStyle,
        cornerRadiusPx: Float,
        alphaFraction: Float = 1f,
        materialColor: Int? = null
    ) {
        val isDark = Utilities.isDarkTheme(context)
        val density = context.resources.displayMetrics.density
        val clampedAlpha = alphaFraction.coerceIn(0f, 1f)

        val bg = GradientDrawable().apply {
            shape = GradientDrawable.RECTANGLE
            cornerRadius = cornerRadiusPx
        }

        when (style) {
            QsbCapsuleStyle.GLASS -> {
                val baseColor = if (isDark) Color.rgb(34, 38, 46) else Color.rgb(248, 250, 255)
                val fillAlpha = ((if (isDark) 0.42f else 0.48f) * clampedAlpha * 255f).toInt().coerceIn(0, 255)
                val strokeAlpha = (if (isDark) 0.42f else 0.72f)
                bg.setColor(ColorUtils.setAlphaComponent(baseColor, fillAlpha))
                bg.setStroke(
                    maxOf(1, (1.25f * density).toInt()),
                    ColorUtils.setAlphaComponent(
                        Color.WHITE,
                        (strokeAlpha * 255f).toInt().coerceIn(0, 255)
                    )
                )
                backdropView.background = bg
                backdropView.clipToOutline = true
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
                    applyGlassRefraction(backdropView, cornerRadiusPx, density)
                } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val blurPx = 14f * density
                    backdropView.setRenderEffect(
                        RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP)
                    )
                }
            }

            QsbCapsuleStyle.FROSTED -> {
                val baseColor = if (isDark) Color.rgb(28, 30, 36) else Color.rgb(244, 246, 250)
                val fillAlpha = ((if (isDark) 0.62f else 0.68f) * clampedAlpha * 255f).toInt().coerceIn(0, 255)
                bg.setColor(ColorUtils.setAlphaComponent(baseColor, fillAlpha))
                bg.setStroke(
                    maxOf(1, (1f * density).toInt()),
                    ColorUtils.setAlphaComponent(
                        if (isDark) Color.WHITE else Color.BLACK,
                        if (isDark) 46 else 22
                    )
                )
                backdropView.background = bg
                backdropView.clipToOutline = true
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    val blurPx = 22f * density
                    backdropView.setRenderEffect(
                        RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP)
                    )
                }
            }

            QsbCapsuleStyle.MATERIAL -> {
                val baseColor = materialColor ?: if (isDark) Color.rgb(38, 40, 46) else Color.rgb(241, 243, 248)
                bg.setColor(ColorUtils.setAlphaComponent(baseColor, 255))
                bg.setStroke(
                    maxOf(1, (1f * density).toInt()),
                    ColorUtils.setAlphaComponent(
                        if (isDark) Color.WHITE else Color.BLACK,
                        if (isDark) 28 else 18
                    )
                )
                backdropView.background = bg
                backdropView.clipToOutline = true
                if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                    backdropView.setRenderEffect(null)
                }
            }
        }

        // Always keep foreground text & icons crisp and unaffected by RenderEffect
        clearContentRenderEffect(contentView)
    }

    private fun applyGlassRefraction(backdropView: View, cornerRadiusPx: Float, density: Float) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.TIRAMISU) return
        val w = backdropView.width.toFloat()
        val h = backdropView.height.toFloat()
        if (w <= 1f || h <= 1f) {
            backdropView.post {
                if (backdropView.width > 1 && backdropView.height > 1) {
                    applyGlassRefraction(backdropView, cornerRadiusPx, density)
                }
            }
            return
        }
        try {
            val shader = cachedRefractionShader ?: RuntimeShader(GLASS_REFRACTION_SHADER).also {
                cachedRefractionShader = it
            }
            val maxR = minOf(w, h) * 0.5f
            val r = cornerRadiusPx.coerceIn(0f, maxR)
            val refractionHeight = (minOf(w, h) * 0.42f).coerceAtLeast(8f * density)
            val refractionAmount = -(12f * density)
            shader.setFloatUniform("size", w, h)
            shader.setFloatUniform("offset", 0f, 0f)
            shader.setFloatUniform("cornerRadii", r, r, r, r)
            shader.setFloatUniform("refractionHeight", refractionHeight)
            shader.setFloatUniform("refractionAmount", refractionAmount)
            shader.setFloatUniform("depthEffect", 0.35f)

            val refractionEffect = RenderEffect.createRuntimeShaderEffect(shader, "content")
            val blurPx = 10f * density
            val blurEffect = RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP)
            backdropView.setRenderEffect(
                RenderEffect.createChainEffect(refractionEffect, blurEffect)
            )
        } catch (_: Throwable) {
            val blurPx = 14f * density
            backdropView.setRenderEffect(
                RenderEffect.createBlurEffect(blurPx, blurPx, Shader.TileMode.CLAMP)
            )
        }
    }
}
