package com.jarvis.assistant.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.Shader
import android.util.AttributeSet
import android.view.View
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin
import kotlin.math.sqrt

/**
 * A freestanding violet particle globe.
 *
 * The sphere is made only from points in 3D space. There is deliberately no filled disc,
 * central icon, nucleus, glass ball underneath, or orbit drawn over the particle field.
 * A quiet violet haze gives the particles the glass-like depth of the supplied reference.
 */
class ArcReactorView @JvmOverloads constructor(
    context: Context,
    attrs: AttributeSet? = null,
) : View(context, attrs) {

    enum class Mode { OFF, IDLE, LISTENING, WORKING }

    var mode: Mode = Mode.OFF
        set(value) {
            if (field == value) return
            field = value
            paletteMode = null
            invalidate()
        }

    /** Disable for screenshots/tests so a single static frame is drawn. */
    var animate = true

    private val particlePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        isDither = true
    }
    private val haloPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
        isDither = true
    }
    private val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.FILL
    }

    private val startTime = System.currentTimeMillis()
    private var auraShader: RadialGradient? = null
    private var shaderWidth = -1
    private var shaderHeight = -1
    private var shaderAccent = Color.TRANSPARENT
    private var paletteMode: Mode? = null

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val edge = min(width, height) / 2f
        if (edge <= 0f) return

        val t = if (animate) (System.currentTimeMillis() - startTime) / 1000f else 0.55f
        val cx = width / 2f
        val cy = height / 2f
        val colors = palette()
        ensureAura(cx, cy, edge, colors.deep, colors.accent)

        // Only a diffuse atmosphere behind the particles; it is not a filled sphere.
        auraPaint.alpha = when (mode) {
            Mode.OFF -> 78
            Mode.IDLE -> 100
            Mode.LISTENING -> (112f + 28f * sin(t * 4.2f)).toInt().coerceIn(72, 150)
            Mode.WORKING -> (116f + 18f * sin(t * 3.1f)).toInt().coerceIn(80, 145)
        }
        canvas.drawCircle(cx, cy, edge * 1.34f, auraPaint)

        val breathe = when (mode) {
            Mode.OFF -> 1f + 0.012f * sin(t * 0.8f)
            Mode.IDLE -> 1f + 0.022f * sin(t * 1.45f)
            Mode.LISTENING -> 1f + 0.034f * sin(t * 4.8f)
            Mode.WORKING -> 1f + 0.026f * sin(t * 3.2f)
        }
        val rotationSpeed = when (mode) {
            Mode.OFF -> 8f
            Mode.IDLE -> 17f
            Mode.LISTENING -> 48f
            Mode.WORKING -> 66f
        }
        val spin = t * rotationSpeed
        val pitch = 0.16f * sin(t * 0.48f) + when (mode) {
            Mode.LISTENING -> 0.035f * sin(t * 2.1f)
            Mode.WORKING -> 0.025f * sin(t * 1.7f)
            else -> 0f
        }

        canvas.save()
        canvas.scale(breathe, breathe, cx, cy)
        drawParticleGlobe(canvas, cx, cy, edge * 0.91f, spin, pitch, t, colors)
        canvas.restore()

        if (animate && isAttachedToWindow && visibility == VISIBLE) {
            postInvalidateOnAnimation()
        }
    }

    /**
     * Draws a true spherical point cloud. Back-side particles remain faintly visible through
     * the transparent globe; front-side particles are brighter. The extra points near each
     * pole form the luminous cap rings seen in the reference animation.
     */
    private fun drawParticleGlobe(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        radius: Float,
        spin: Float,
        pitch: Float,
        time: Float,
        colors: Palette,
    ) {
        val yaw = Math.toRadians(spin.toDouble())
        val cyaw = kotlin.math.cos(yaw).toFloat()
        val syaw = kotlin.math.sin(yaw).toFloat()
        val cp = kotlin.math.cos(pitch).toFloat()
        val sp = kotlin.math.sin(pitch).toFloat()
        val points = PARTICLE_POINTS
        val count = points.size / 3

        for (i in 0 until count) {
            val offset = i * 3
            val x = points[offset]
            val y = points[offset + 1]
            val z = points[offset + 2]

            val tiltedY = y * cp - z * sp
            val tiltedZ = y * sp + z * cp
            val rotatedX = x * cyaw + tiltedZ * syaw
            val depth = -x * syaw + tiltedZ * cyaw
            val front = ((depth + 1f) * 0.5f).coerceIn(0f, 1f)
            val perspective = 0.965f + depth * 0.035f
            val px = cx + rotatedX * radius * perspective
            val py = cy + tiltedY * radius * perspective

            val isPolar = i >= SPHERE_PARTICLES
            val pulse = 0.5f + 0.5f * sin(time * (if (isPolar) 1.9f else 1.15f) + i * 0.071f)
            val alpha = if (isPolar) {
                (128f + front * 88f + pulse * 34f).toInt().coerceIn(75, 245)
            } else {
                (16f + front * 142f + pulse * 18f).toInt().coerceIn(12, 190)
            }

            val bright = isPolar || i % 17 == 0
            val color = when {
                bright && i % 3 == 0 -> colors.spark
                bright -> colors.accent
                i % 5 == 0 -> colors.light
                else -> colors.main
            }
            val dotRadius = max(
                0.55f,
                radius * if (isPolar) 0.0125f else (0.0063f + front * 0.0031f),
            )

            // A small number of points get a faint halo; most remain crisp, glass-like specks.
            if (bright && alpha > 70) {
                haloPaint.color = color
                haloPaint.alpha = (alpha * if (isPolar) 0.23f else 0.15f).toInt()
                canvas.drawCircle(px, py, dotRadius * if (isPolar) 3.0f else 2.25f, haloPaint)
            }

            particlePaint.color = color
            particlePaint.alpha = alpha
            canvas.drawCircle(px, py, dotRadius, particlePaint)
        }
        particlePaint.alpha = 255
        haloPaint.alpha = 255
    }

    private fun ensureAura(cx: Float, cy: Float, edge: Float, deep: Int, accent: Int) {
        if (shaderWidth == width && shaderHeight == height && shaderAccent == accent) return
        shaderWidth = width
        shaderHeight = height
        shaderAccent = accent
        auraShader = RadialGradient(
            cx,
            cy,
            edge * 1.34f,
            intArrayOf(
                withAlpha(deep, 14),
                withAlpha(accent, 30),
                withAlpha(accent, 15),
                Color.TRANSPARENT,
            ),
            floatArrayOf(0f, 0.48f, 0.76f, 1f),
            Shader.TileMode.CLAMP,
        )
        auraPaint.shader = auraShader
    }

    private fun palette(): Palette = when (mode) {
        Mode.OFF -> OFF_PALETTE
        Mode.IDLE -> IDLE_PALETTE
        Mode.LISTENING -> LISTENING_PALETTE
        Mode.WORKING -> WORKING_PALETTE
    }

    private data class Palette(
        val light: Int,
        val main: Int,
        val deep: Int,
        val accent: Int,
        val spark: Int,
    )

    private companion object {
        private const val SPHERE_PARTICLES = 760
        private const val POLAR_RINGS = 4
        private const val POLAR_SEGMENTS = 40
        private val PARTICLE_POINTS = buildParticlePoints()

        /**
         * A Fibonacci distribution keeps the body evenly covered. Short latitude rings at
         * both poles create the denser luminous caps without adding a separate orbit object.
         */
        private fun buildParticlePoints(): FloatArray {
            val polarCount = POLAR_RINGS * POLAR_SEGMENTS * 2
            val points = FloatArray((SPHERE_PARTICLES + polarCount) * 3)
            val goldenAngle = Math.PI * (3.0 - kotlin.math.sqrt(5.0))

            for (i in 0 until SPHERE_PARTICLES) {
                val y = 1.0 - (i.toDouble() / (SPHERE_PARTICLES - 1)) * 2.0
                val ring = sqrt(1.0 - y * y)
                val theta = goldenAngle * i
                points[i * 3] = (kotlin.math.cos(theta) * ring).toFloat()
                points[i * 3 + 1] = y.toFloat()
                points[i * 3 + 2] = (kotlin.math.sin(theta) * ring).toFloat()
            }

            val latitudeLevels = doubleArrayOf(0.88, 0.925, 0.962, 0.985)
            var cursor = SPHERE_PARTICLES
            for (ringIndex in latitudeLevels.indices) {
                val yAbs = latitudeLevels[ringIndex]
                val radial = sqrt(1.0 - yAbs * yAbs)
                for (hemisphere in intArrayOf(1, -1)) {
                    for (i in 0 until POLAR_SEGMENTS) {
                        val theta = (2.0 * Math.PI * i / POLAR_SEGMENTS) + ringIndex * 0.11
                        points[cursor * 3] = (kotlin.math.cos(theta) * radial).toFloat()
                        points[cursor * 3 + 1] = (yAbs * hemisphere).toFloat()
                        points[cursor * 3 + 2] = (kotlin.math.sin(theta) * radial).toFloat()
                        cursor++
                    }
                }
            }
            return points
        }

        private val OFF_PALETTE = Palette(
            0xFFB8AAFF.toInt(), 0xFF8F80F2.toInt(), 0xFF30265C.toInt(),
            0xFFAA98FF.toInt(), 0xFFDCD2FF.toInt(),
        )
        private val IDLE_PALETTE = Palette(
            0xFFE1D9FF.toInt(), 0xFFAA98FF.toInt(), 0xFF4A3A91.toInt(),
            0xFFB9A8FF.toInt(), 0xFFF1EAFF.toInt(),
        )
        private val LISTENING_PALETTE = Palette(
            0xFFEDE7FF.toInt(), 0xFFB6A1FF.toInt(), 0xFF5944A9.toInt(),
            0xFFCFBDFF.toInt(), 0xFFFFFFFF.toInt(),
        )
        private val WORKING_PALETTE = Palette(
            0xFFF4E7FF.toInt(), 0xFFC09BFF.toInt(), 0xFF6545B5.toInt(),
            0xFFD8B6FF.toInt(), 0xFFFFFFFF.toInt(),
        )

        private fun withAlpha(color: Int, alpha: Int) = Color.argb(
            alpha.coerceIn(0, 255),
            Color.red(color),
            Color.green(color),
            Color.blue(color),
        )
    }
}
