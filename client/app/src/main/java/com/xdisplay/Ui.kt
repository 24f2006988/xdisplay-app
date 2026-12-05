package com.xdisplay

import android.animation.ValueAnimator
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapShader
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.ColorFilter
import android.graphics.LinearGradient
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PixelFormat
import android.graphics.Rect
import android.graphics.RectF
import android.graphics.Shader
import android.graphics.Typeface
import android.graphics.drawable.Drawable
import androidx.core.content.res.ResourcesCompat
import kotlin.random.Random

/**
 * XDisplay's look: a cut-paper collage. Content sits on torn scraps of newsprint pasted onto a
 * warm black board, everything carries a little print grain, and the one thing that matters most
 * on a screen gets an ochre scrap instead. The connection itself is a dusk horizon: night while
 * waiting, lit once a PC is there. Keep the colours in step with the consts in host/src/gui.rs.
 */
object Ui {
    val BOARD = Color.rgb(27, 21, 18)          // the ground everything is pasted on
    val NEWSPRINT = Color.rgb(220, 207, 184)   // ordinary scraps: rows, inputs
    val NEWSPRINT_DEEP = Color.rgb(196, 181, 155) // a scrap being pressed
    val OCHRE = Color.rgb(239, 190, 44)        // the one recommended / selected thing
    val INK = Color.rgb(35, 25, 21)            // text on paper; overlay panels
    val INK_FADED = Color.rgb(94, 78, 64)      // secondary text on paper (5:1 on newsprint)
    val RUST = Color.rgb(142, 52, 18)          // errors only (5:1 on newsprint)
    val FIBRE = Color.rgb(246, 239, 224)       // the pale core a torn edge shows

    /** Text on the board or on ink panels. */
    val ON_BOARD = Color.rgb(234, 223, 202)
    val ON_BOARD_MUTED = Color.rgb(166, 152, 130)

    // Dusk horizon, top to bottom. Night: the sun is still under the edge. Both share the top
    // colour so the status bar above can match it.
    val SKY_TOP = Color.rgb(12, 17, 32)
    private val SKY_LIT = intArrayOf(
        SKY_TOP, Color.rgb(36, 72, 122), Color.rgb(84, 128, 184),
        Color.rgb(150, 146, 178), Color.rgb(222, 140, 92), Color.rgb(232, 96, 44), Color.rgb(40, 24, 20),
    )
    private val SKY_NIGHT = intArrayOf(
        SKY_TOP, Color.rgb(16, 28, 52), Color.rgb(28, 46, 80),
        Color.rgb(44, 54, 86), Color.rgb(70, 52, 60), Color.rgb(120, 52, 30), Color.rgb(30, 20, 17),
    )
    private val SKY_STOPS = floatArrayOf(0f, 0.22f, 0.46f, 0.64f, 0.80f, 0.88f, 1f)

    @Volatile private var display: Typeface? = null
    private val body = HashMap<Int, Typeface>()

    /** Young Serif: the name, headings, the things you read first. */
    fun display(context: Context): Typeface =
        display ?: (try { ResourcesCompat.getFont(context, R.font.young_serif) } catch (_: Exception) { null }
            ?: Typeface.SERIF).also { display = it }

    /** Libre Franklin at [weight] (400 regular, 500 medium, 600 semibold). */
    fun body(context: Context, weight: Int = 400): Typeface = synchronized(body) {
        body.getOrPut(weight) {
            try {
                Typeface.Builder(context.assets, "fonts/LibreFranklin.ttf")
                    .setFontVariationSettings("'wght' $weight")
                    .build()
            } catch (_: Exception) {
                null
            } ?: if (weight >= 600) Typeface.DEFAULT_BOLD else Typeface.DEFAULT
        }
    }

    /** Whether the user has system animations turned off. */
    fun motionOff(): Boolean = !ValueAnimator.areAnimatorsEnabled()

    /**
     * A torn-paper outline for [box]: every edge is bitten into by up to [tear] pixels, in a
     * pattern fixed by [seed] so a scrap keeps its shape across redraws.
     */
    fun scrapPath(path: Path, box: RectF, seed: Int, tear: Float) {
        val rnd = Random(seed)
        val step = (tear * 2.2f).coerceAtLeast(3f)
        fun bite() = tear * (0.15f + 0.85f * rnd.nextFloat()) * if (rnd.nextFloat() < 0.12f) 1.6f else 1f
        path.reset()
        path.moveTo(box.left + bite() * 0.5f, box.top + bite() * 0.5f)
        var x = box.left + step
        while (x < box.right - step * 0.5f) { path.lineTo(x, box.top + bite()); x += step }
        path.lineTo(box.right - bite() * 0.5f, box.top + bite() * 0.5f)
        var y = box.top + step
        while (y < box.bottom - step * 0.5f) { path.lineTo(box.right - bite(), y); y += step }
        path.lineTo(box.right - bite() * 0.5f, box.bottom - bite() * 0.5f)
        x = box.right - step
        while (x > box.left + step * 0.5f) { path.lineTo(x, box.bottom - bite()); x -= step }
        path.lineTo(box.left + bite() * 0.5f, box.bottom - bite() * 0.5f)
        y = box.bottom - step
        while (y > box.top + step * 0.5f) { path.lineTo(box.left + bite(), y); y -= step }
        path.close()
    }

    /** Print grain: a tile of faint dark and light specks, laid over paper and board. */
    val grain: BitmapShader by lazy {
        val size = 160
        val rnd = Random(1979)
        val px = IntArray(size * size) {
            val r = rnd.nextFloat()
            when {
                r < 0.16f -> Color.argb(10 + rnd.nextInt(26), 20, 12, 8)
                r < 0.24f -> Color.argb(8 + rnd.nextInt(20), 255, 248, 232)
                else -> Color.TRANSPARENT
            }
        }
        BitmapShader(Bitmap.createBitmap(px, size, size, Bitmap.Config.ARGB_8888), Shader.TileMode.REPEAT, Shader.TileMode.REPEAT)
    }

    /** The horizon as a vertical gradient between [top] and [bottom]; [lit] 0 = night, 1 = dusk. */
    fun horizon(top: Float, bottom: Float, lit: Float): LinearGradient {
        val t = lit.coerceIn(0f, 1f)
        val colors = IntArray(SKY_LIT.size) { mix(SKY_NIGHT[it], SKY_LIT[it], t) }
        return LinearGradient(0f, top, 0f, bottom, colors, SKY_STOPS, Shader.TileMode.CLAMP)
    }

    fun mix(a: Int, b: Int, t: Float): Int = Color.rgb(
        (Color.red(a) + (Color.red(b) - Color.red(a)) * t).toInt(),
        (Color.green(a) + (Color.green(b) - Color.green(a)) * t).toInt(),
        (Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t).toInt(),
    )
}

/**
 * A scrap of paper: [color] filled inside a torn outline, print grain over it, a pale torn edge
 * and a soft shadow on the board. [tearDp] is how deep the edge bites.
 */
class PaperDrawable(
    color: Int,
    private val seed: Int,
    private val tearPx: Float,
    private val shadow: Boolean = true,
) : Drawable() {
    private val fill = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = color; style = Paint.Style.FILL }
    private val grain = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = Ui.grain }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply {
        this.color = Ui.FIBRE; alpha = 150; style = Paint.Style.STROKE; strokeWidth = (tearPx * 0.28f).coerceAtLeast(1f)
    }
    private val shade = Paint(Paint.ANTI_ALIAS_FLAG).apply { this.color = Color.argb(110, 0, 0, 0); style = Paint.Style.FILL }
    private val path = Path()
    private val box = RectF()

    var color: Int
        get() = fill.color
        set(value) { fill.color = value; invalidateSelf() }

    override fun onBoundsChange(bounds: Rect) {
        // Leave room inside the bounds for the shadow so it is not clipped.
        val inset = if (shadow) tearPx * 0.6f else 0f
        box.set(bounds.left.toFloat(), bounds.top.toFloat(), bounds.right - inset, bounds.bottom - inset)
        Ui.scrapPath(path, box, seed, tearPx)
    }

    override fun draw(canvas: Canvas) {
        if (shadow) {
            canvas.save()
            canvas.translate(tearPx * 0.5f, tearPx * 0.6f)
            canvas.drawPath(path, shade)
            canvas.restore()
        }
        canvas.drawPath(path, fill)
        canvas.drawPath(path, grain)
        canvas.drawPath(path, edge)
    }

    override fun setAlpha(alpha: Int) { fill.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { fill.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}

/** The board: warm black with print grain. */
class BoardDrawable : Drawable() {
    private val grain = Paint().apply { shader = Ui.grain }

    override fun draw(canvas: Canvas) {
        canvas.drawColor(Ui.BOARD)
        canvas.drawRect(bounds, grain)
    }

    override fun setAlpha(alpha: Int) {}
    override fun setColorFilter(colorFilter: ColorFilter?) {}
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.OPAQUE
}

/**
 * The horizon band. [lit] says whether a PC is there; changes ease over 900 ms (instantly when
 * the user has animations off). The bottom edge is torn, like a strip cut from a photograph.
 */
class HorizonDrawable(private val tearPx: Float) : Drawable() {
    private val sky = Paint(Paint.ANTI_ALIAS_FLAG)
    private val grain = Paint(Paint.ANTI_ALIAS_FLAG).apply { shader = Ui.grain }
    private val edge = Paint(Paint.ANTI_ALIAS_FLAG).apply { color = Ui.FIBRE; alpha = 170; style = Paint.Style.STROKE; strokeWidth = 1.5f }
    private val path = Path()
    private var level = 0f
    private var animator: ValueAnimator? = null

    fun setLit(lit: Boolean) {
        val target = if (lit) 1f else 0f
        if (animator == null && level == target) return
        animator?.cancel()
        if (Ui.motionOff()) {
            level = target; updateShader(); invalidateSelf(); return
        }
        animator = ValueAnimator.ofFloat(level, target).apply {
            duration = 900
            addUpdateListener { level = it.animatedValue as Float; updateShader(); invalidateSelf() }
            addListener(object : android.animation.AnimatorListenerAdapter() {
                override fun onAnimationEnd(animation: android.animation.Animator) { animator = null }
            })
            start()
        }
    }

    override fun onBoundsChange(bounds: Rect) {
        val b = bounds
        // Straight top and sides; only the bottom edge is torn.
        val rnd = Random(41)
        path.reset()
        path.moveTo(b.left.toFloat(), b.top.toFloat())
        path.lineTo(b.right.toFloat(), b.top.toFloat())
        var x = b.right.toFloat()
        val step = tearPx * 2.2f
        while (x > b.left) {
            path.lineTo(x, b.bottom - tearPx * (0.1f + 0.9f * rnd.nextFloat()))
            x -= step
        }
        path.lineTo(b.left.toFloat(), b.bottom - tearPx * 0.5f)
        path.close()
        updateShader()
    }

    private fun updateShader() {
        sky.shader = Ui.horizon(bounds.top.toFloat(), bounds.bottom.toFloat(), level)
    }

    override fun draw(canvas: Canvas) {
        canvas.drawPath(path, sky)
        canvas.drawPath(path, grain)
        canvas.drawPath(path, edge)
    }

    override fun setAlpha(alpha: Int) { sky.alpha = alpha }
    override fun setColorFilter(colorFilter: ColorFilter?) { sky.colorFilter = colorFilter }
    @Deprecated("Deprecated in Java")
    override fun getOpacity(): Int = PixelFormat.TRANSLUCENT
}
