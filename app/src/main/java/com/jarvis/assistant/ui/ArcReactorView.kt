package com.jarvis.assistant.ui

import android.content.Context
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.RadialGradient
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.SweepGradient
import android.util.AttributeSet
import android.view.View
import kotlin.math.max
import kotlin.math.min
import kotlin.math.sin

/**
 * A small animated glass-and-energy orb for the Jarvis task island.
 *
 * The sphere uses cached radial shaders, with two perspective orbit rings and a moving light arc.
 * It deliberately avoids blur filters and per-frame shader allocation so it stays smooth on phones.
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
            shaderMode = null
            invalidate()
        }

    /** Disable for screenshots/tests so a single static frame is drawn. */
    var animate = true

    private val spherePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    // Robolectric and a few low-end renderers can drop the OFF-state radial shader; keep the idle orb visible.
    private val offBodyPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = 0xFF242338.toInt() }
    private val auraPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val highlightPaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val rimPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val orbitPaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val pulsePaint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        style = Paint.Style.STROKE
        strokeCap = Paint.Cap.ROUND
    }
    private val particlePaint = Paint(Paint.ANTI_ALIAS_FLAG)
    private val orbit = RectF()
    private val uprightOrbit = RectF()
    private val innerLatitude = RectF()
    private val pulseBounds = RectF()
    private val startTime = System.currentTimeMillis()

    init {
        setWillNotDraw(false)
    }

    private var shaderMode: Mode? = null
    private var shaderWidth = -1
    private var shaderHeight = -1
    private var sphereShader: RadialGradient? = null
    private var auraShader: RadialGradient? = null
    private var orbitShader: SweepGradient? = null
    private var highlightShader: RadialGradient? = null
    private var cachedAccent = Color.TRANSPARENT

    override fun onDraw(canvas: Canvas) {
        super.onDraw(canvas)
        val t = if (animate) (System.currentTimeMillis() - startTime) / 1000f else 0.55f
        val cx = width / 2f
        val cy = height / 2f
        val edge = min(width, height) / 2f
        if (edge <= 0f) return

        val colors = palette()
        val light = colors.light
        val main = colors.main
        val deep = colors.deep
        val accent = colors.accent
        val core = edge * 0.48f
        ensureShaders(cx, cy, core, edge, light, main, deep, accent)

        val breathe = when (mode) {
            Mode.IDLE -> 1f + 0.035f * sin(t * 1.4f)
            Mode.LISTENING -> 1f + 0.045f * sin(t * 5.2f)
            Mode.WORKING -> 1f + 0.018f * sin(t * 3.2f)
            Mode.OFF -> 1f
        }
        val spin = when (mode) {
            Mode.IDLE -> t * 26f
            Mode.LISTENING -> t * 118f
            Mode.WORKING -> t * 164f
            Mode.OFF -> 18f
        }

        // Soft coloured atmosphere around the sphere.
        auraPaint.alpha = when (mode) {
            Mode.OFF -> 48
            Mode.IDLE -> 76
            Mode.LISTENING -> (92 + 35 * sin(t * 5f)).toInt().coerceIn(45, 135)
            Mode.WORKING -> 92
        }
        canvas.drawCircle(cx, cy, edge * 1.8f, auraPaint)

        // The rear half of the tilted orbital rings sits behind the glass sphere.
        drawOrbits(canvas, cx, cy, core, spin, front = false)

        // Expanding listening ripples.
        if (mode == Mode.LISTENING && animate) {
            pulsePaint.color = accent
            pulsePaint.strokeWidth = max(0.7f, edge * 0.035f)
            for (i in 0 until 2) {
                val phase = (t * 0.72f + i * 0.5f) % 1f
                val radius = core * (1.08f + phase * 0.78f)
                pulsePaint.alpha = ((1f - phase) * 112).toInt()
                canvas.drawCircle(cx, cy, radius, pulsePaint)
            }
        }

        // Glass body and its moving metallic rim.
        canvas.save()
        canvas.scale(breathe, breathe, cx, cy)
        // A solid underlay keeps the orb visible on software renderers that cannot rasterize gradients.
        // On normal hardware renderers the cached radial shader paints over it, preserving the glass depth.
        offBodyPaint.shader = null
        offBodyPaint.style = Paint.Style.FILL
        offBodyPaint.alpha = 255
        offBodyPaint.color = when (mode) {
            Mode.OFF -> 0x2434334F
            Mode.IDLE -> 0x3039345F
            Mode.LISTENING -> 0x30174B70
            Mode.WORKING -> 0x30533B78
        }
        offBodyPaint.alpha = 255
        canvas.drawCircle(cx, cy, core * 1.02f, offBodyPaint)
        canvas.drawCircle(cx, cy, core * 1.02f, spherePaint)

        // A transparent, volumetric particle shell replaces the opaque centre.
        drawParticleGlobe(canvas, cx, cy, core, t, spin, light, accent)

        // A crisp outer edge gives the orb a glass-lens silhouette.
        rimPaint.color = light
        rimPaint.alpha = if (mode == Mode.OFF) 95 else 150
        rimPaint.strokeWidth = max(0.65f, edge * 0.045f)
        canvas.drawCircle(cx, cy, core * 0.99f, rimPaint)

        // Soft specular reflection near the upper-left, plus a thin reflected latitude.
        highlightPaint.shader = highlightShader
        canvas.drawCircle(cx, cy, core * 0.96f, highlightPaint)

        rimPaint.color = light
        rimPaint.alpha = if (mode == Mode.OFF) 25 else 55
        rimPaint.strokeWidth = max(0.5f, edge * 0.025f)
        innerLatitude.set(cx - core * 0.76f, cy - core * 0.23f, cx + core * 0.76f, cy + core * 0.23f)
        canvas.drawOval(innerLatitude, rimPaint)

        // A small luminous nucleus makes the centre feel deeper than a flat disc.
        particlePaint.color = 0x66FFFFFF
        canvas.drawCircle(cx - core * 0.12f, cy - core * 0.13f, core * 0.18f, particlePaint)
        canvas.restore()

        // The near halves of the orbits cross in front of the sphere, making the 3D depth visible.
        drawOrbits(canvas, cx, cy, core, spin, front = true)

        // A moving glint travels around the outer ring while Jarvis is active.
        if (mode == Mode.WORKING || mode == Mode.LISTENING) {
            val radiusX = core * 1.58f
            val radiusY = core * 0.52f
            val angle = Math.toRadians((spin * 1.15f).toDouble())
            val px = cx + kotlin.math.cos(angle).toFloat() * radiusX
            val py = cy + kotlin.math.sin(angle).toFloat() * radiusY
            particlePaint.color = light
            particlePaint.alpha = 210
            canvas.drawCircle(px, py, max(0.8f, edge * 0.075f), particlePaint)
            particlePaint.alpha = 255
            canvas.drawCircle(px, py, max(0.45f, edge * 0.035f), particlePaint)
        }

        if (animate && mode != Mode.OFF && isAttachedToWindow && visibility == VISIBLE) {
            postInvalidateOnAnimation()
        }
    }

    /** Fine translucent points form a slowly rotating glass globe, like a suspended particle field. */
    private fun drawParticleGlobe(
        canvas: Canvas,
        cx: Float,
        cy: Float,
        core: Float,
        time: Float,
        spin: Float,
        light: Int,
        accent: Int,
    ) {
        val yaw = Math.toRadians((spin * 0.72f).toDouble())
        val pitch = 0.22f * sin(time * 0.55f)
        val cyaw = kotlin.math.cos(yaw).toFloat()
        val syaw = kotlin.math.sin(yaw).toFloat()
        val cp = kotlin.math.cos(pitch).toFloat()
        val sp = kotlin.math.sin(pitch).toFloat()
        val radius = core * 0.91f
        for (i in 0 until PARTICLE_COUNT) {
            val offset = i * 3
            val x = PARTICLE_POINTS[offset]
            val y = PARTICLE_POINTS[offset + 1]
            val z = PARTICLE_POINTS[offset + 2]
            val tiltedY = y * cp - z * sp
            val tiltedZ = y * sp + z * cp
            val rotatedX = x * cyaw + tiltedZ * syaw
            val depth = -x * syaw + tiltedZ * cyaw
            val perspective = 0.92f + depth * 0.08f
            val px = cx + rotatedX * radius * perspective
            val py = cy + tiltedY * radius * perspective
            val visibility = ((depth + 1f) * 0.5f).coerceIn(0f, 1f)
            val alpha = (30f + visibility * 135f).toInt()
            val dot = max(0.55f, core * (0.009f + visibility * 0.006f))
            particlePaint.color = if (i % 9 == 0) accent else light
            particlePaint.alpha = alpha
            canvas.drawCircle(px, py, dot, particlePaint)
        }
        highlightPaint.shader = highlightShader
        highlightPaint.alpha = 105
        canvas.drawCircle(cx - core * 0.2f, cy - core * 0.28f, core * 0.62f, highlightPaint)
        highlightPaint.alpha = 255
    }

    private fun drawOrbits(canvas: Canvas, cx: Float, cy: Float, core: Float, spin: Float, front: Boolean) {
        orbit.set(cx - core * 1.58f, cy - core * 0.48f, cx + core * 1.58f, cy + core * 0.48f)
        uprightOrbit.set(cx - core * 0.72f, cy - core * 1.46f, cx + core * 0.72f, cy + core * 1.46f)

        orbitPaint.shader = orbitShader
        orbitPaint.strokeWidth = max(0.55f, core * 0.075f)
        orbitPaint.alpha = if (front) 225 else 72
        canvas.save()
        canvas.rotate(spin, cx, cy)
        if (front) {
            canvas.drawArc(orbit, 0f, 180f, false, orbitPaint)
        } else {
            canvas.drawOval(orbit, orbitPaint)
        }
        canvas.restore()

        // A second, narrower orbit is tilted across the first one.
        orbitPaint.alpha = if (front) 118 else 34
        orbitPaint.strokeWidth = max(0.45f, core * 0.055f)
        canvas.save()
        canvas.rotate(58f - spin * 0.62f, cx, cy)
        if (front) {
            canvas.drawArc(uprightOrbit, 0f, 180f, false, orbitPaint)
        } else {
            canvas.drawOval(uprightOrbit, orbitPaint)
        }
        canvas.restore()
        orbitPaint.shader = null
    }

    private fun ensureShaders(
        cx: Float,
        cy: Float,
        core: Float,
        edge: Float,
        light: Int,
        main: Int,
        deep: Int,
        accent: Int,
    ) {
        if (shaderMode == mode && shaderWidth == width && shaderHeight == height && cachedAccent == accent) return
        shaderMode = mode
        shaderWidth = width
        shaderHeight = height
        cachedAccent = accent

        sphereShader = RadialGradient(
            cx - core * 0.34f,
            cy - core * 0.4f,
            core * 1.55f,
            intArrayOf(withAlpha(light, 48), withAlpha(main, 28), withAlpha(deep, 16), Color.TRANSPARENT),
            floatArrayOf(0f, 0.34f, 0.76f, 1f),
            Shader.TileMode.CLAMP,
        )
        auraShader = RadialGradient(
            cx, cy, edge * 1.8f,
            intArrayOf(withAlpha(accent, 125), withAlpha(accent, 42), Color.TRANSPARENT),
            floatArrayOf(0f, 0.55f, 1f),
            Shader.TileMode.CLAMP,
        )
        orbitShader = SweepGradient(
            cx, cy,
            intArrayOf(Color.TRANSPARENT, withAlpha(accent, 90), light, withAlpha(accent, 220), Color.TRANSPARENT),
            floatArrayOf(0f, 0.2f, 0.48f, 0.72f, 1f),
        )
        highlightShader = RadialGradient(
            cx - core * 0.34f, cy - core * 0.42f, core * 0.78f,
            intArrayOf(0x55FFFFFF, 0x22FFFFFF, Color.TRANSPARENT),
            floatArrayOf(0f, 0.42f, 1f),
            Shader.TileMode.CLAMP,
        )
        spherePaint.shader = sphereShader
        auraPaint.shader = auraShader
    }

    private fun palette(): Palette = when (mode) {
        Mode.OFF -> OFF_PALETTE
        Mode.IDLE -> IDLE_PALETTE
        Mode.LISTENING -> LISTENING_PALETTE
        Mode.WORKING -> WORKING_PALETTE
    }

    private data class Palette(val light: Int, val main: Int, val deep: Int, val accent: Int)

    private companion object {
        private const val PARTICLE_COUNT = 420
        private val PARTICLE_POINTS = buildParticlePoints()

        private fun buildParticlePoints(): FloatArray {
            val points = FloatArray(PARTICLE_COUNT * 3)
            val goldenAngle = Math.PI * (3.0 - kotlin.math.sqrt(5.0))
            for (i in 0 until PARTICLE_COUNT) {
                val y = 1.0 - (i.toDouble() / (PARTICLE_COUNT - 1)) * 2.0
                val ring = kotlin.math.sqrt(1.0 - y * y)
                val theta = goldenAngle * i
                points[i * 3] = (kotlin.math.cos(theta) * ring).toFloat()
                points[i * 3 + 1] = y.toFloat()
                points[i * 3 + 2] = (kotlin.math.sin(theta) * ring).toFloat()
            }
            return points
        }

        val OFF_PALETTE = Palette(0xFFC7C4DA.toInt(), 0xFF625F7D.toInt(), 0xFF242338.toInt(), 0xFF827EA8.toInt())
        val IDLE_PALETTE = Palette(0xFFF0EFFF.toInt(), 0xFFA9A3F4.toInt(), 0xFF39345F.toInt(), 0xFFAAA6FF.toInt())
        val LISTENING_PALETTE = Palette(0xFFEAFBFF.toInt(), 0xFF78CFF0.toInt(), 0xFF174B70.toInt(), 0xFF8BD8FF.toInt())
        val WORKING_PALETTE = Palette(0xFFF7EFFF.toInt(), 0xFFBE9DF5.toInt(), 0xFF533B78.toInt(), 0xFFD0B2FF.toInt())
    }

    private fun withAlpha(color: Int, alpha: Int) = Color.argb(
        alpha.coerceIn(0, 255),
        Color.red(color),
        Color.green(color),
        Color.blue(color),
    )
}
